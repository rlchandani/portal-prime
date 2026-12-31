/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import com.immortal.launcher.youtube.YtKeystoreSecureStore
import com.immortal.launcher.youtube.YtSecureStore
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The last calendar after a restart without internet, and that nothing of it stays or shows where it shouldn't. */
class CalendarFeedDiskTest {
  private val root: File = Files.createTempDirectory("calendar-feed-test").toFile()
  private val dir = File(root, CalendarFeedKeep.FOLDER)
  private val url = "https://calendar.example/private-token-1/basic.ics"
  private val other = "https://calendar.example/private-token-2/basic.ics"
  private val warnings = mutableListOf<String>()
  /** The wall clock. The events below are within the next day. */
  private var nowMs = 1_700_000_000_000L
  private var used = CalendarAddresses(listOf(url, other), complete = true)
  private val feed = """
    BEGIN:VCALENDAR
    BEGIN:VEVENT
    SUMMARY:Dentist
    DTSTART:20231115T140000Z
    DTEND:20231115T150000Z
    END:VEVENT
    END:VCALENDAR
  """.trimIndent()

  @After fun clean() {
    root.deleteRecursively()
  }

  private val keystore = FakeKeySource()

  private fun storeOf(file: File, sharing: () -> List<File>): YtSecureStore =
      YtKeystoreSecureStore(file, "fixture", sharing, keystore.sealingKeys())

  /** A new instance is a new process: nothing is remembered but the disk and the Keystore. */
  private fun start(maxBytes: Int = CalendarFeedDisk.MAX_BYTES): CalendarFeedDisk =
      CalendarFeedDisk({ dir }, { used }, { warnings += it }, { nowMs }, maxBytes, ::storeOf)

  /** Reads as always, but nothing can be written. */
  private fun startWithFullDisk(message: String = "no space"): CalendarFeedDisk =
      CalendarFeedDisk({ dir }, { used }, { warnings += it }, { nowMs }, storeOf = { file, sharing ->
        object : YtSecureStore by storeOf(file, sharing) {
          override fun save(text: String): Unit = throw IOException(message)
        }
      })

  /** A restarted app's reader; [answer] null is no internet. */
  private fun reader(answer: String?): CalendarFeedReader {
    val disk = start()
    return CalendarFeedReader({ answer ?: throw IOException("no network") }, disk = { disk })
  }

  private fun read(answer: String?, address: String = url): CalendarFeed.Result = reader(answer).read(address, nowMs, 45)

  private fun titles(result: CalendarFeed.Result): List<String> = result.events.map { it.title }

  private fun saved(): List<File> = dir.listFiles().orEmpty().toList()

  /** [feed] with [bytes] bytes. */
  private fun large(bytes: Int): String =
      feed.replace("END:VCALENDAR", "X-PADDING:" + "x".repeat(bytes - feed.length - 11) + "\nEND:VCALENDAR")

  // --- a restart ---

  @Test fun afterARestartWithoutInternetTheLastCalendarIsThereAndSaysItIsNotFresh() {
    assertFalse(read(feed).unavailable)
    val restarted = read(null)
    assertEquals(listOf("Dentist"), titles(restarted))
    assertTrue(restarted.unavailable)
    assertEquals(emptyList<String>(), warnings)
  }

  @Test fun thePhotoFrameHasTheLastCalendarAfterARestartWithoutInternetForADay() {
    val frame = PhotoFrameAgenda(url)
    read(feed)
    val restarted = frame.after(read(null))
    assertEquals(listOf("Dentist"), restarted.events.map { it.title })
    assertTrue(restarted.unavailable)
    nowMs += CalendarFeedDisk.MAX_AGE_MS
    // Asked for the days from before, so that only the file's age decides.
    val dayLater = reader(null).read(url, nowMs - CalendarFeedDisk.MAX_AGE_MS, 45)
    assertTrue(restarted.after(dayLater).events.isEmpty())
  }

  @Test fun aCalendarOfOneMegabyteIsKeptAndOneOfThreeEndsTheOlderOne() {
    val megabyte = large(1024 * 1024)
    assertEquals(1024 * 1024, megabyte.length)
    assertFalse(read(megabyte).unavailable)
    assertEquals(listOf("Dentist"), titles(read(null)))
    assertEquals(listOf("Dentist"), titles(read(large(3 * 1024 * 1024))))
    assertTrue("the older one may hold what was deleted since", read(null).events.isEmpty())
    assertEquals(emptyList<File>(), saved())
  }

  @Test fun aLargeCalendarIsStillThereWhenTheInternetFailsWithoutARestart() {
    var answer: String? = large(1024 * 1024)
    val disk = start()
    val reader = CalendarFeedReader({ answer }, disk = { disk })
    reader.read(url, nowMs, 45)
    answer = null
    val failed = reader.read(url, nowMs, 45, forceRefresh = true)
    assertTrue(failed.unavailable)
    assertEquals(listOf("Dentist"), titles(failed))
  }

  @Test fun theSizeLimitCountsBytes() {
    val disk = start(maxBytes = 6)
    disk.put(url, "\u754C\u754C")
    assertEquals("\u754C\u754C", disk.get(url))
    disk.put(url, "\u754C\u754Cx")
    assertNull(disk.get(url))
  }

  @Test fun aSignInPageOrAFailureLeavesTheSavedCalendar() {
    read(feed)
    read("<html>Sign in</html>")
    read(null)
    assertEquals(listOf("Dentist"), titles(read(null)))
  }

  // --- its age ---

  @Test fun aSavedCalendarIsUsedForADayButNotFromTheFuture() {
    val savedAt = nowMs
    val disk = start()
    disk.put(url, feed)
    for ((ms, there) in listOf(0L to true, CalendarFeedDisk.MAX_AGE_MS - 1 to true, CalendarFeedDisk.MAX_AGE_MS to false,
        -1L to false, -savedAt to false)) {
      nowMs = savedAt + ms
      assertEquals("after $ms ms", if (there) feed else null, disk.get(url))
    }
  }

  @Test fun aClockThatIsWrongAfterTheStartDoesNotCostTheCalendar() {
    start().put(url, feed)
    val right = nowMs
    nowMs = 0L
    val disk = start()
    disk.tidy()
    assertNull(disk.get(url))
    nowMs = right + 60_000L
    assertEquals(feed, disk.get(url))
  }

  @Test fun tidyingRemovesWhatIsADayOld() {
    start().put(url, feed)
    nowMs += CalendarFeedDisk.MAX_AGE_MS
    start().tidy()
    assertEquals(emptyList<File>(), saved())
  }

  // --- how often it is written ---

  /** Counts what reaches the disk. */
  private fun counting(writes: MutableList<Long>): CalendarFeedDisk =
      CalendarFeedDisk({ dir }, { used }, { warnings += it }, { nowMs }, storeOf = { file, sharing ->
        object : YtSecureStore by storeOf(file, sharing) {
          override fun save(text: String) {
            writes += nowMs
            storeOf(file, sharing).save(text)
          }
        }
      })

  @Test fun theSameCalendarIsWrittenEverySixHoursAndAChangedOneAtOnce() {
    val beginMs = nowMs
    val hour = 60 * 60_000L
    val writes = mutableListOf<Long>()
    val disk = counting(writes)
    for (half in 0..24) { nowMs = beginMs + half * hour / 2; disk.put(url, feed) }
    assertEquals(listOf(0L, 6L, 12L), writes.map { (it - beginMs) / hour })
    disk.put(url, feed.replace("T14", "T13"))
    assertEquals("as long as before, but another", 4, writes.size)
    disk.put(other, feed)
    assertEquals("another calendar", 5, writes.size)
    nowMs -= 1L
    disk.put(other, feed)
    assertEquals("the clock was set back", 6, writes.size)
  }

  @Test fun aDownloadThatDiffersOnlyInItsDownloadTimesIsNotWritten() {
    fun stamped(stamp: String, title: String = "Dentist"): String = feed.replace("Dentist", title)
        .replace("SUMMARY:", "DTSTAMP:$stamp\nSUMMARY:").replace("\n", "\r\n")
    val writes = mutableListOf<Long>()
    val disk = counting(writes)
    disk.put(url, stamped("20231114T221320Z"))
    disk.put(url, stamped("20231114T224320Z"))
    disk.put(url, stamped("20231114T2313\n 20Z"))
    assertEquals(1, writes.size)
    disk.put(url, stamped("20231114T231320Z", title = "Doctor!"))
    assertEquals("but an event that changed is", 2, writes.size)
  }

  @Test fun onlyTheLinesOfTheDownloadTimeAreLeftOutOfTheFingerprint() {
    fun print(vararg lines: String, end: String = "\r\n"): CalendarFingerprint =
        CalendarFingerprint.of(lines.joinToString("") { it + end }.toByteArray())
    val plain = print("A:1", "B:2")
    assertEquals(plain, print("A:1", "DTSTAMP:3", "B:2"))
    assertEquals("folded", plain, print("A:1", "DTSTAMP;X=4", " 5:6", "\t7", "B:2"))
    assertEquals("the last line", plain, CalendarFingerprint.of("A:1\r\nB:2\r\nDTSTAMP:3".toByteArray()))
    for (end in listOf("\n", "\r")) assertEquals(print("A:1", "B:2", end = end), print("A:1", "DTSTAMP:3", " 4", "B:2", end = end))
    for (other in listOf(print("A:1", " 3", "B:2"), print("A:1", "DTSTAMPS:3", "B:2"), print("A:1", " DTSTAMP:3", "B:2"),
        print("A:1", "DTSTART:3", "B:2"), print("A:1", "DTSTAMP", "B:2"), print("A:1", "B:3"), print("A:1"))) {
      assertFalse(plain == other)
    }
    assertEquals(CalendarFingerprint(0, 0L), CalendarFingerprint.of(ByteArray(0)))
  }

  @Test fun aCalendarThatWasNotWrittenAgainIsStillGivenUpAfterADay() {
    val beginMs = nowMs
    val disk = start()
    disk.put(url, feed)
    nowMs = beginMs + CalendarFeedDisk.REWRITE_MS - 1
    disk.put(url, feed)
    nowMs = beginMs + CalendarFeedDisk.MAX_AGE_MS - 1
    assertEquals(feed, disk.get(url))
    nowMs = beginMs + CalendarFeedDisk.MAX_AGE_MS
    assertNull(disk.get(url))
  }

  @Test fun aFileThatIsGoneIsWrittenAgainAtOnce() {
    val disk = start()
    disk.put(url, feed)
    saved().single().delete() // Android may empty the cache folder
    disk.put(url, feed)
    assertEquals(feed, disk.get(url))
    saved().single().writeText("damaged")
    assertNull(disk.get(url))
    disk.put(url, feed)
    assertEquals(feed, disk.get(url))
  }

  // --- several calendars ---

  @Test fun twoCalendarsNeverShowEachOther() {
    read(feed)
    assertTrue(read(null, other).events.isEmpty())
    read(feed.replace("Dentist", "Swim"), other)
    assertEquals(listOf("Dentist"), titles(read(null)))
    assertEquals(listOf("Swim"), titles(read(null, other)))
  }

  @Test fun theFifthCalendarPushesOutTheOldest() {
    val five = (1..5).map { "https://calendar.example/$it.ics" }
    used = CalendarAddresses(five, complete = true)
    val disk = start()
    listOf(2, 1, 3, 4).forEach { disk.put(five[it - 1], "calendar $it"); nowMs += 1_000L }
    disk.put(five[1], "calendar 2, newer")
    nowMs += 1_000L
    disk.put(five[4], "calendar 5")
    assertEquals(CalendarFeedDisk.MAX_FILES, saved().size)
    assertEquals(listOf(null, "calendar 2, newer", "calendar 3", "calendar 4", "calendar 5"), five.map(disk::get))
  }

  // --- removed or replaced ---

  @Test fun aRemovedCalendarLosesItsFileAndTheOthersKeepTheirs() {
    val disk = start()
    disk.put(url, feed)
    disk.put(other, feed)
    used = CalendarAddresses(listOf(other), complete = true)
    disk.tidy()
    assertNull(disk.get(url))
    assertEquals(feed, disk.get(other))
    assertEquals(1, saved().size)
  }

  @Test fun aDownloadThatEndsAfterItsCalendarWasRemovedLeavesNoFile() {
    val disk = start()
    val reader = CalendarFeedReader({ used = CalendarAddresses(listOf(other), complete = true); disk.tidy(); feed }, disk = { disk })
    assertFalse(reader.read(url, nowMs, 45).unavailable)
    assertEquals(emptyList<File>(), saved())
  }

  @Test fun nobodysCalendarIsRemovedBeforeThePeopleHereAreRead() {
    val disk = start()
    disk.put(url, feed)
    disk.put(other, feed)
    used = CalendarAddresses(listOf(url), complete = false)
    disk.tidy()
    assertEquals(feed, disk.get(other))
  }

  @Test fun webcalAndHttpsAreOneCalendar() {
    used = CalendarAddresses(listOf(" webcal://" + url.removePrefix("https://"), ""), complete = true)
    val disk = start()
    disk.put(url, feed)
    disk.tidy()
    assertEquals(feed, disk.get(url))
    assertEquals(setOf(url), used.addresses)
  }

  @Test fun aChangedAddressAndTheReadPeopleAreNoticedButNotARenamedPerson() = runBlocking {
    val maya = WhosTherePerson("mayaaaaa", "Maya", WhosThereRole.ADULT, 0, 0L, calendarUrl = url)
    val shared = MutableStateFlow(0)
    val loaded = MutableStateFlow(false)
    val household = MutableStateFlow(WhosThereHousehold())
    var changes = 0
    val watching = launch(start = CoroutineStart.UNDISPATCHED) { onAddressChange(shared, loaded, household) { changes++ } }
    suspend fun changesNow(): Int { repeat(20) { yield() }; return changes }
    assertEquals("at the start", 1, changesNow())
    household.value = WhosThereHousehold(people = listOf(maya))
    assertEquals(2, changesNow())
    loaded.value = true
    assertEquals(3, changesNow())
    household.value = WhosThereHousehold(people = listOf(maya.copy(name = "May")))
    assertEquals(3, changesNow())
    household.value = WhosThereHousehold(people = listOf(maya.copy(calendarUrl = other)))
    assertEquals(4, changesNow())
    household.value = WhosThereHousehold()
    assertEquals(5, changesNow())
    shared.value++
    assertEquals(6, changesNow())
    watching.cancel()
  }

  @Test fun theWatchedSettingIsTheSharedCalendars() =
      assertEquals(url, ScreensaverConfig.load(ScreensaverTestPrefs(mapOf(CalendarFeedKeep.SHARED_KEY to url)).context).calendarUrl)

  // --- damage ---

  @Test fun halfAFileOrAChangedOneCountsAsNoneAndGoes() {
    val disk = start()
    disk.put(url, feed)
    val whole = saved().single().readBytes()
    val changed = whole.copyOf().also { it[whole.size - 5] = (it[whole.size - 5] + 1).toByte() }
    for (bytes in listOf(whole.copyOf(whole.size / 2), whole.copyOf(3), ByteArray(0), whole + 1, changed)) {
      disk.put(url, feed)
      saved().single().writeBytes(bytes)
      assertNull(disk.get(url))
      assertEquals(emptyList<File>(), saved())
    }
    assertEquals(5, warnings.size)
    disk.put(url, feed)
    assertEquals(feed, disk.get(url))
  }

  @Test fun aFileThatIsFarTooLongIsNotReadButGoes() {
    start().put(url, feed)
    val file = saved().single()
    java.io.RandomAccessFile(file, "rw").use { it.setLength(CalendarFeedDisk.MAX_BYTES * 2L) }
    var loads = 0
    val disk = CalendarFeedDisk({ dir }, { used }, { warnings += it }, { nowMs }, storeOf = { target, sharing ->
      object : YtSecureStore by storeOf(target, sharing) {
        override fun load(): String? {
          loads++
          return null
        }
      }
    })
    assertNull(disk.get(url))
    assertEquals(0, loads)
    assertEquals(emptyList<File>(), saved())
  }

  @Test fun aCalendarOfTheFullSizeThatDoesNotCompressIsStillRead() {
    val random = java.util.Random(1)
    val noise = String(CharArray(CalendarFeedDisk.MAX_BYTES) { (random.nextInt(95) + 32).toChar() })
    val disk = start()
    disk.put(url, noise)
    assertTrue(noise == disk.get(url))
  }

  @Test fun aSealedTextOfAnotherKindCountsAsNone() {
    start().put(url, feed)
    for (text in listOf("", "calendar", "$nowMs\n5\nnot base64!", "$nowMs\n9\n", "$nowMs\n-1\n", "\n\n")) {
      start().put(url, feed)
      val file = saved().single()
      storeOf(file) { listOf(file) }.save(text)
      assertNull(text, start().get(url))
      assertEquals(emptyList<File>(), saved())
    }
  }

  @Test fun aHalfWrittenFileAndTheUnsealedOnesOfTheFirstVersionGo() {
    val disk = start()
    disk.put(url, feed)
    val good = saved().single()
    File(dir, good.name + ".tmp").writeText("half")
    File(dir, good.name.substringBefore('.')).writeText(feed)
    used = CalendarAddresses(listOf(url), complete = false)
    disk.tidy()
    assertEquals("also while the people here aren't read", listOf(good), saved())
    assertEquals(feed, disk.get(url))
  }

  @Test fun aFullDiskStillShowsTheCalendarThatWasRead() {
    val disk = startWithFullDisk()
    val result = CalendarFeedReader({ feed }, disk = { disk }).read(url, nowMs, 45)
    assertFalse(result.unavailable)
    assertEquals(listOf("Dentist"), titles(result))
    assertEquals(emptyList<File>(), saved())
    assertEquals(listOf("a calendar was not saved (IOException)"), warnings)
  }

  // --- sealed ---

  @Test fun nothingOfTheCalendarCanBeReadInItsFile() {
    start().put(url, feed)
    val text = String(saved().single().readBytes(), Charsets.ISO_8859_1)
    val packed = java.util.Base64.getEncoder().encodeToString(byteArrayOf(0x1f, 0x8b.toByte(), 8)) // how a compressed text begins
    for (plain in listOf("Dentist", "VCALENDAR", nowMs.toString(), packed)) assertFalse(plain, plain in text)
  }

  @Test fun aLostKeyIsNoSavedCalendarAndTheNextDownloadIsKeptAgain() {
    start().put(url, feed)
    keystore.keys.clear()
    val lost = read(null)
    assertTrue(lost.unavailable)
    assertTrue(lost.events.isEmpty())
    assertEquals(emptyList<File>(), saved())
    read(feed)
    assertEquals(listOf("Dentist"), titles(read(null)))
  }

  @Test fun aKeystoreThatDoesNotAnswerKeepsTheCalendarForTheNextRead() {
    start().put(url, feed)
    val troubles = listOf<(Boolean) -> Unit>({ keystore.unreachable = it }, { keystore.failing = it })
    for (trouble in troubles) {
      val disk = start()
      trouble(true)
      assertNull(disk.get(url))
      assertEquals("a good download is shown all the same", listOf("Swim"), titles(read(feed.replace("Dentist", "Swim"))))
      assertEquals(1, saved().size)
      trouble(false)
      assertEquals("without a restart", feed, disk.get(url))
    }
    assertTrue("$warnings", warnings.none { "secret detail" in it })
  }

  @Test fun aCalendarKeptForAKeystoreThatNeverAnswersGoesAfterADay() {
    start().put(url, feed)
    keystore.unreachable = true
    val disk = start()
    nowMs += CalendarFeedDisk.MAX_AGE_MS - 1
    assertNull(disk.get(url))
    disk.tidy()
    assertEquals(1, saved().size)
    nowMs += 1
    disk.tidy()
    assertEquals(emptyList<File>(), saved())
  }

  @Test fun aFileSealedWithAnotherKeyGoes() {
    start().put(url, feed)
    keystore.create("fixture")
    assertNull(start().get(url))
    assertEquals(emptyList<File>(), saved())
  }

  @Test fun aReaderThatIsStoppedWhileItWaitsForTheKeyDeletesNothing() {
    start().put(url, feed)
    val stopped = CalendarFeedDisk({ dir }, { used }, { warnings += it }, { nowMs }, storeOf = { file, sharing ->
      object : YtSecureStore by storeOf(file, sharing) {
        override fun load(): String? = throw InterruptedException()
      }
    })
    assertNull(stopped.get(url))
    assertTrue("the thread still knows", Thread.interrupted())
    assertEquals(feed, start().get(url))
    assertEquals(emptyList<String>(), warnings)
  }

  // --- the address is a secret ---

  @Test fun theAddressIsInNoFileNoFileNameAndNoLogLine() {
    val disk = start()
    disk.put(url, feed)
    val file = saved().single()
    val whole = file.readBytes()
    val texts = mutableListOf(file.name, String(whole, Charsets.ISO_8859_1))
    file.writeBytes(whole.copyOf(10))
    disk.get(url)
    CalendarFeedDisk({ dir }, { throw IllegalStateException(url) }, { warnings += it }, { nowMs }).run { put(url, feed); tidy() }
    startWithFullDisk(message = url).put(url, feed)
    assertEquals("each of the four says something", 4, warnings.size)
    texts += warnings
    for (secret in listOf(url, "private-token", "calendar.example", "basic.ics")) {
      assertTrue(secret, texts.none { secret in it })
    }
    assertTrue("nor is an event in the log", warnings.none { "Dentist" in it })
  }

  @Test fun theFleetBackupCarriesNoSavedCalendar() {
    assertTrue(FleetBackupArchive.DATA_FILES.none { it.startsWith("cache") || CalendarFeedKeep.FOLDER in it })
  }
}
