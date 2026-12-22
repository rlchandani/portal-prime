/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.zone.ZoneRules
import java.time.zone.ZoneRulesProvider
import java.util.Date
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The shipped time zone rules against an independent answer for EVERY id: `tz/zone-offsets.txt`, computed by a JDK whose
 * own tz data is the same release (tools/tz/ZoneOffsetsFixture.java; the JDK compiles the IANA sources itself, the asset
 * comes from IANA's zic). The JDK running this test may be older, so it is compared separately and never skipped.
 */
class ZoneTimesTest {
  private fun file(path: String) = listOf(File(path), File("app/$path")).first { it.exists() }
  private val bundle = TzdataBundle(file("src/main/assets/tz/tzdata").readBytes())

  private class FakeDevice(override val version: String?, private val zones: Map<String, ZoneRules> = emptyMap()) : DeviceZones {
    override val ids get() = zones.keys
    override fun rules(id: String) = zones[id]
  }

  /** One id's expected offsets: the first from [FROM], then each change. */
  private class Expected(val first: Int, val changes: List<Pair<Long, Int>>) {
    fun at(second: Long): Int = changes.lastOrNull { it.first <= second }?.second ?: first
  }

  private val fixture = file("src/test/resources/tz/zone-offsets.txt").readLines()
  private val fixtureVersion = fixture.first().substringAfter("# tz ").substringBefore(',')
  private val expected: Map<String, Expected> = fixture.drop(1).flatMap { line ->
    val (schedule, ids) = line.split(" | ")
    val parts = schedule.split(' ')
    val zone = Expected(parts.first().toInt(), parts.drop(1).map { it.substringBefore('=').toLong() to it.substringAfter('=').toInt() })
    ids.split(' ').map { it to zone }
  }.toMap()

  /** Ids the JDK leaves out of its data, with the zone the IANA `backward` file links each one to. */
  private val notInJdk = mapOf("EST" to "America/Panama", "MST" to "America/Phoenix", "HST" to "Pacific/Honolulu",
      "ROC" to "Asia/Taipei", "GMT+0" to "Etc/GMT", "GMT-0" to "Etc/GMT")

  /** Every 31 hours (so every hour of the day and day of the week comes up), and both sides of every change. */
  private fun instants(zone: Expected): Sequence<Long> =
      generateSequence(FROM) { it + STEP }.takeWhile { it < UNTIL } +
          zone.changes.asSequence().flatMap { (at, _) -> sequenceOf(at - 1, at, at + 1) }

  private fun mismatches(id: String, zone: Expected, rules: ZoneRules): List<String> = instants(zone).mapNotNull { second ->
    val got = rules.getOffset(Instant.ofEpochSecond(second)).totalSeconds
    if (got == zone.at(second)) null else "$id at ${Instant.ofEpochSecond(second)}: $got, expected ${zone.at(second)}"
  }.toList()

  @Test fun theExpectedOffsetsAreForTheShippedRelease() = assertEquals(bundle.version, fixtureVersion)

  @Test fun everyShippedZoneMatchesFrom2024Through2030() {
    assertTrue("${bundle.ids.size} ids", bundle.ids.size > 590)
    assertEquals(notInJdk.keys, bundle.ids - expected.keys)
    assertEquals(emptySet<String>(), expected.keys - bundle.ids)
    val wrong = bundle.ids.flatMap { id -> mismatches(id, expected.getValue(notInJdk[id] ?: id), bundle.rules(id)!!) }
    assertEquals(emptyList<String>(), wrong.take(20))
  }

  @Test fun whereThisJdkDisagreesItIsOlderAndTheExpectedAnswerIsTheShippedOne() {
    val jdk = ZoneRulesProvider.getVersions("UTC").lastKey()
    val differing = expected.filter { (id, zone) ->
      id in ZoneRulesProvider.getAvailableZoneIds() && mismatches(id, zone, ZoneId.of(id).rules).isNotEmpty()
    }.keys
    if (jdk == bundle.version) assertEquals("JDK tz $jdk", emptySet<String>(), differing)
    else {
      assertTrue("This JDK's tz $jdk is newer than the shipped ${bundle.version}: rebuild the asset", ZoneTimes.isNewer(bundle.version, jdk))
      // An older JDK may differ only where rules changed since; most of the world must still agree.
      assertTrue("JDK tz $jdk differs in ${differing.size}: $differing", differing.size < 60)
    }
  }

  @Test fun countriesThatChangedTheirClocksSince2020AreCurrent() {
    val times = ZoneTimes(FakeDevice("2020d"), bundle)
    fun offset(id: String, at: String) = times.at(id, Date.from(Instant.parse(at)))!!.rawOffset / 60_000
    val winter = "2026-12-22T12:00:00Z"
    val summer = "2026-07-15T12:00:00Z"
    assertEquals(180, offset("Asia/Amman", winter))
    assertEquals(180, offset("Asia/Damascus", winter))
    assertEquals(-360, offset("America/Mexico_City", summer))
    assertEquals(300, offset("Asia/Almaty", winter))
    assertEquals(210, offset("Asia/Tehran", summer))
    assertEquals(180, offset("Europe/Volgograd", winter))
    assertEquals(120, offset("Africa/Juba", winter))
    assertEquals(780, offset("Pacific/Apia", winter))
    assertEquals(720, offset("Pacific/Fiji", winter))
    assertEquals(-120, offset("America/Nuuk", winter))
    assertEquals(180, offset("Africa/Cairo", summer))
    assertEquals(-180, offset("America/Asuncion", summer))
  }

  @Test fun oldSpellingsFollowTheirZone() {
    listOf("Asia/Calcutta" to "Asia/Kolkata", "Europe/Kiev" to "Europe/Kyiv", "US/Pacific" to "America/Los_Angeles",
        "America/Godthab" to "America/Nuuk", "Asia/Saigon" to "Asia/Ho_Chi_Minh").forEach { (old, new) ->
      assertEquals(old, bundle.rules(new), bundle.rules(old))
    }
  }

  @Test fun anUnknownZoneHasNoRulesInsteadOfGmt() {
    val times = ZoneTimes(FakeDevice("2020d"), bundle)
    listOf("Mars/Base", "", "asia/tokyo", "../tzdata").forEach {
      assertNull(it, times.rules(it))
      assertNull(it, times.at(it, Date()))
    }
  }

  @Test fun theShippedRulesAreUsedOnlyWhileTheyAreNewer() {
    val own = mapOf("Asia/Amman" to ZoneOffset.ofHours(9).rules, "Only/Here" to ZoneOffset.ofHours(1).rules)
    val old = ZoneTimes(FakeDevice("2020d", own), bundle)
    assertEquals(bundle.version, old.version)
    assertEquals(bundle.rules("Asia/Amman"), old.rules("Asia/Amman"))
    assertEquals(own["Only/Here"], old.rules("Only/Here"))
    assertTrue("Only/Here" in old.ids && "Europe/Kyiv" in old.ids)
    listOf(bundle.version, "2099a").forEach { release ->
      val current = ZoneTimes(FakeDevice(release, own), bundle)
      assertEquals(release, current.version)
      assertEquals(own["Asia/Amman"], current.rules("Asia/Amman"))
      assertNull(current.rules("Europe/Kyiv"))
    }
    // A missing or damaged asset leaves the device's own rules.
    assertEquals(own["Asia/Amman"], ZoneTimes(FakeDevice("2020d", own), null).rules("Asia/Amman"))
  }

  @Test fun releasesAreComparedByYearThenLetter() {
    assertTrue(ZoneTimes.isNewer("2026f", "2020d"))
    assertTrue(ZoneTimes.isNewer("2026f", "2026e"))
    assertTrue(ZoneTimes.isNewer("2026za", "2026z"))
    assertFalse(ZoneTimes.isNewer("2026f", "2026f"))
    assertFalse(ZoneTimes.isNewer("2026f", "2027a"))
    assertTrue(ZoneTimes.isNewer("2026f", null))
    assertTrue(ZoneTimes.isNewer("2026f", "unknown"))
  }

  @Test fun rulesGoOnAfterTheListedChanges() {
    val london = bundle.rules("Europe/London")!!
    assertEquals(3600, london.getOffset(Instant.parse("2055-07-01T00:00:00Z")).totalSeconds)
    assertEquals(0, london.getOffset(Instant.parse("2055-12-01T00:00:00Z")).totalSeconds)
    assertEquals(ZonedDateTime.parse("2055-03-28T01:00:00Z").toInstant(), london.nextTransition(Instant.parse("2055-01-01T00:00:00Z")).instant)
  }

  @Test fun pastDatesKeepTheirOwnRules() =
      assertEquals(10_800, bundle.rules("Europe/Istanbul")!!.getOffset(Instant.parse("2016-12-01T00:00:00Z")).totalSeconds)

  @Test fun damagedDataIsRefusedNotGuessedAt() {
    val bytes = file("src/main/assets/tz/tzdata").readBytes()
    assertThrows(Exception::class.java) { TzdataBundle(bytes.copyOf(5_000)) }
    assertThrows(Exception::class.java) { TzdataBundle("nonsense".toByteArray()) }
    assertThrows(Exception::class.java) { TzifRules.parse("TZif2".toByteArray()) }
  }

  @Test fun newZonesHaveACountry() {
    assertEquals("MX", bundle.country("America/Ciudad_Juarez"))
    assertEquals("CL", bundle.country("America/Coyhaique"))
  }

  private companion object {
    val FROM = Instant.parse("2024-01-01T00:00:00Z").epochSecond
    val UNTIL = Instant.parse("2031-01-01T00:00:00Z").epochSecond
    val STEP = Duration.ofHours(31).seconds
  }
}
