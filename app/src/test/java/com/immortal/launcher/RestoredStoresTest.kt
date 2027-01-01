/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import java.io.File
import java.io.IOException
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito

/** A backup put back into the stores that keep their file in memory. */
class RestoredStoresTest {
  @get:Rule val folder = TemporaryFolder()
  private val context: Context = Mockito.mock(Context::class.java)
  private var fullDisk = false

  /** One store: [saved] is in the backup, [old] is here now (some of it deleted), [change] is made after the restore. */
  private inner class Kind<S : Any>(
      private val name: String,
      val old: S,
      val saved: S,
      val change: (S) -> S,
      val encode: (S) -> JSONObject,
      val decode: (ByteArray) -> S,
      val restore: (S) -> S,
      val undo: (S) -> S,
      val newer: (S, S) -> Int,
      val now: () -> S,
      val update: ((S) -> S) -> Unit,
      val merge: (S, S) -> S,
  ) {
    private val file get() = File(folder.root, name)

    fun bytes(s: S): ByteArray = encode(s).toString().toByteArray()
    fun onDisk(): S = StoresOnDisk.saved().let { decode(file.readBytes()) }
    fun load() {
      file.writeBytes(bytes(old))
      assertEquals(old, now())
    }

    fun staysThroughTheNextChange() {
      load()
      assertEquals("What was here", old, restore(decode(bytes(saved))))
      assertEquals(saved, now())
      assertEquals("Saved when it returns", saved, decode(file.readBytes()))
      update(change)
      assertNotEquals(saved, change(saved))
      assertEquals(change(saved), now())
      assertEquals(change(saved), onDisk())
    }

    fun isRestoredBeforeAnythingWasRead() {
      file.writeBytes(bytes(old))
      restore(saved)
      assertEquals(saved, now())
      assertEquals(change(saved), run { update(change); onDisk() })
    }

    fun refusesDamage() {
      load()
      for (bad in listOf("", "junk", "{}", "[]")) assertThrows(bad, Exception::class.java) { decode(bad.toByteArray()) }
      assertEquals(old, now())
      assertEquals(old, onDisk())
    }

    fun keepsTheOldOnAFullDisk() {
      load()
      fullDisk = true
      assertThrows(IOException::class.java) { restore(saved) }
      fullDisk = false
      assertEquals(old, now())
      assertEquals(old, onDisk())
      assertEquals(change(old), run { update(change); onDisk() })
    }

    fun canBeUndone() {
      load()
      undo(restore(saved))
      assertEquals(old, now())
      assertEquals(old, onDisk())
    }

    fun yieldsToAnotherPortalsNewerDeletion() {
      load()
      restore(saved)
      assertEquals(old, merge(now(), old))
      assertEquals("The other Portal gets nothing deleted back", old, merge(old, now()))
    }
  }

  private val chores = Kind("household_chores.json",
      old = listOf("chbed", "chtoys").fold(ChoreFixtures.state) { s, id -> ChoreFixtures.ok(ChoreOps.deleteChore(s, id, ChoreFixtures.KITCHEN)) },
      saved = ChoreFixtures.state,
      change = { s -> ChoreFixtures.ok(ChoreOps.saveKid(s, ChoreFixtures.mia.copy(goal = 9), ChoreFixtures.LIVING)) },
      encode = ChoreCodec::encodeState,
      decode = ChoreStore::fromBackup,
      restore = { ChoreStore.restore(context, it) },
      undo = { ChoreStore.restore(context, it) },
      newer = RestoredEntries::chores,
      now = { ChoreStore.current(context) },
      update = { f -> ChoreStore.update(context, ChoreStore.Source.LOCAL) { f(it) to Unit } },
      merge = ChoreMerge::merge)

  private val reminders = Kind("household_reminders.json",
      old = reminder(ReminderOps.delete(ReminderFixtures.state, "rbins0001", "kitchen", ReminderFixtures.NOW)),
      saved = ReminderFixtures.state,
      change = { s -> reminder(ReminderOps.setDone(s, "rmilk0001", true, "kitchen", ReminderFixtures.NOW)) },
      encode = ReminderCodec::encodeState,
      decode = ReminderStore::fromBackup,
      restore = { ReminderStore.restore(context, it) },
      undo = { ReminderStore.putBack(context, it) },
      newer = { before, saved -> RestoredEntries.reminders(before, saved, ReminderFixtures.NOW) },
      now = { ReminderStore.current(context) },
      update = { f -> ReminderStore.update(context, ReminderStore.Source.LOCAL) { f(it) to Unit } },
      merge = ReminderMerge::merge)

  private val list = Kind("household_list.json",
      old = HouseholdListOps.remove(twoItems(), HouseholdListText.idFor("Eggs"), "Kitchen", ReminderFixtures.NOW).state,
      saved = twoItems(),
      change = { s -> HouseholdListOps.add(s, "Bread", "Kitchen", ReminderFixtures.NOW).state },
      encode = HouseholdListCodec::encodeState,
      decode = { HouseholdListStore.fromBackup(it, ReminderFixtures.NOW) },
      restore = { HouseholdListStore.restore(context, it) },
      undo = { HouseholdListStore.restore(context, it) },
      newer = RestoredEntries::list,
      now = { HouseholdListStore.current(context) },
      update = { f -> HouseholdListStore.update(context, HouseholdListStore.Source.LOCAL) { f(it) to Unit } },
      merge = HouseholdListMerge::merge)

  private fun reminder(r: ReminderResult): ReminderState = (r as ReminderResult.Ok).state

  private fun twoItems(): HouseholdListState = listOf("Eggs", "Bananas").fold(HouseholdListState()) { s, text ->
    HouseholdListOps.add(s, text, "Kitchen", ReminderFixtures.NOW - 60_000L).state
  }

  private fun each(check: Kind<*>.() -> Unit) {
    for (kind in listOf(chores, reminders, list)) StoresOnDisk.use(refused = { fullDisk }) { kind.check() }
  }

  @Before fun start() {
    Mockito.`when`(context.applicationContext).thenReturn(context)
    Mockito.`when`(context.filesDir).thenReturn(folder.root)
    StoresOnDisk.restart()
    ChoreStore.clock = { ChoreFixtures.MONDAY * DAY_MS + DAY_MS / 2 }
    ChoreStore.zone = { TimeZone.getTimeZone("UTC") }
    ReminderStore.clock = { ReminderFixtures.NOW }
    HouseholdListStore.clock = { ReminderFixtures.NOW }
  }

  @After fun stop() {
    StoresOnDisk.restart()
    ChoreStore.clock = System::currentTimeMillis
    ChoreStore.zone = TimeZone::getDefault
    ReminderStore.clock = System::currentTimeMillis
    HouseholdListStore.clock = System::currentTimeMillis
  }

  @Test fun `what is restored shows at once and stays through the next change`() = each { staysThroughTheNextChange() }

  @Test fun `it is restored too before the store has read its file`() = each { isRestoredBeforeAnythingWasRead() }

  @Test fun `bytes that are no saved entries are refused and change nothing`() = each { refusesDamage() }

  @Test fun `a restore the disk refuses leaves everything as it was`() = each { keepsTheOldOnAFullDisk() }

  @Test fun `what a restore returns undoes it`() = each { canBeUndone() }

  @Test fun `a restore brings nothing back that another Portal has deleted since`() = each { yieldsToAnotherPortalsNewerDeletion() }

  @Test fun `what this Portal held newer than the backup is counted`() {
    assertEquals("Two chores deleted since", 2, chores.newer(chores.old, chores.saved))
    assertEquals("One deleted since", 1, reminders.newer(reminders.old, reminders.saved))
    assertEquals("One removed since", 1, list.newer(list.old, list.saved))
    assertEquals("One changed since", 1, reminders.newer(reminders.change(reminders.saved), reminders.saved))
    assertEquals("One added since", 1, list.newer(list.change(list.saved), list.saved))
    assertEquals("Older or missing here", 0, chores.newer(ChoreState(), chores.saved) + reminders.newer(reminders.saved, reminders.old))
    val ticked = ChoreFixtures.tick(chores.saved, "chbed", "kidmia", ChoreFixtures.MONDAY, "tick1")
    assertEquals("Only ticked since", 0, chores.newer(ticked, chores.saved))
    val done = ReminderState(listOf(ReminderFixtures.milk.copy(done = true,
        doneMs = ReminderFixtures.NOW - ReminderLimits.DONE_KEEP_MS - 1)).associateBy { it.id })
    assertEquals("Left by its age", 0, reminders.newer(ReminderOps.prune(done, ReminderFixtures.NOW), done))
    val gone = HouseholdListOps.remove(list.change(list.saved), HouseholdListText.idFor("Bread"), "Kitchen", ReminderFixtures.NOW + 1).state
    assertEquals("Added and removed since: nobody would notice", 0, list.newer(gone, list.saved))
  }

  @Test fun `a reminder made private since the backup stays private and its owner's`() = StoresOnDisk.use {
    val dentist = ReminderFixtures.reminder("rdent0001", "Dentist")
    val milk = ReminderFixtures.milk
    val now = listOf(dentist.copy(private = true, person = ReminderFixtures.maya.id, personName = "Maya", seq = 2), milk)
    File(folder.root, "household_reminders.json").writeBytes(reminders.bytes(ReminderState(now.associateBy { it.id })))
    val before = ReminderStore.restore(context, ReminderState(listOf(dentist, milk).associateBy { it.id }))
    val restored = ReminderStore.current(context)
    val back = restored.reminders.getValue("rdent0001")
    assertTrue(back.private)
    assertEquals(ReminderFixtures.maya.id, back.person)
    val done = ReminderOps.setDone(ReminderState(mapOf(dentist.id to dentist)), dentist.id, true, "bedroom", ReminderFixtures.NOW)
    assertTrue("nor does Done on a copy still public win", back.seq >= (done as ReminderResult.Ok).reminder.seq && back.seq == 3L)
    assertEquals("Only that one", milk, restored.reminders.getValue(milk.id))
    assertEquals("It can be read again", restored, reminders.onDisk())
    ReminderStore.putBack(context, before)
    assertEquals(now.associateBy { it.id }, ReminderStore.current(context).reminders)
  }

  @Test fun `one damaged entry costs only itself`() = StoresOnDisk.use {
    val json = ReminderCodec.encodeState(ReminderFixtures.state)
    json.getJSONArray("r").put(JSONObject().put("i", "half"))
    assertEquals(ReminderFixtures.state, ReminderStore.fromBackup(json.toString().toByteArray()))
  }

  @Test fun `a list made before this clock was set is not from the future`() = StoresOnDisk.use {
    HouseholdListStore.clock = { 0L }
    val bytes = HouseholdListCodec.encodeState(twoItems()).toString().toByteArray()
    assertEquals(twoItems(), HouseholdListStore.fromBackup(bytes, madeMs = ReminderFixtures.NOW))
  }

  @Test fun `a save still waiting lands before the restore`() = StoresOnDisk.use {
    chores.load()
    val writer = ChoreStore.javaClass.getDeclaredField("writer").apply { isAccessible = true }.get(ChoreStore) as ExecutorService
    val disk = CountDownLatch(1)
    writer.execute { disk.await() }
    chores.update(chores.change) // its save waits for the disk
    val restoring = Thread { Thread.sleep(50); disk.countDown() }.apply { start() }
    chores.restore(chores.saved)
    restoring.join()
    assertEquals(chores.saved, chores.now())
    assertEquals(chores.saved, chores.onDisk())
  }

  @Test fun `stars restored cheer nobody`() = StoresOnDisk.use {
    val goal = ChoreFixtures.state.let { it.copy(kids = it.kids + ("kidmia" to ChoreFixtures.mia.copy(goal = 2))) }
    val reached = ChoreFixtures.tick(goal, "chbed", "kidmia", ChoreFixtures.MONDAY, "tick1")
    assertTrue("Ticked here it would", ChoreBoard.goalsReached(goal, reached, ChoreFixtures.MONDAY).isNotEmpty())
    File(folder.root, "household_chores.json").writeBytes(chores.bytes(goal))
    var told = 0
    ChoreStore.setListener { _, before, after, source ->
      told++
      assertEquals(reached, after)
      assertEquals(emptyList<String>(), ChoreBoard.goalsReached(before, after, ChoreFixtures.MONDAY))
      heard = source
    }
    ChoreStore.restore(context, reached)
    assertEquals("The other Portals still hear of it", 1, told)
    assertEquals(false, ChoresCelebration.chimes(heard!!, quietHours = false))
  }

  @Test fun `restored reminders have their times looked at again`() = StoresOnDisk.use {
    reminders.load()
    val told = mutableListOf<Pair<ReminderState, ReminderStore.Source>>()
    ReminderStore.setListener { _, _, now, source -> told += now to source }
    val before = reminders.restore(reminders.saved)
    reminders.restore(reminders.saved) // the same again: what was saved about past announcements was replaced all the same
    reminders.undo(before)
    assertEquals(listOf(reminders.saved to ReminderStore.Source.RESTORE, reminders.saved to ReminderStore.Source.RESTORE,
        reminders.old to ReminderStore.Source.PEER), told)
  }

  private var heard: ChoreStore.Source? = null

  private companion object {
    const val DAY_MS = 86_400_000L
  }
}
