/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** The countdown over the photos: what it says, and when split screen wakes for it. */
class PhotoTimerLineTest {
  private val now = 1_893_499_200_000L
  private val none = TimerStore.State()

  private fun running(id: String, leftMs: Long, name: String = "Pasta") =
      SharedTimerOps.create(id, name, "Kitchen", "kitchen-id", leftMs, now, "kitchen-id")!!
  private fun paused(id: String, leftMs: Long, name: String = "Rice") = SharedTimerOps.pause(running(id, leftMs, name), now, "kitchen-id")!!
  private fun ringing(id: String) = SharedTimerOps.ring(running(id, 60_000L), now, "kitchen-id")!!
  private fun time(vararg shared: SharedTimer, timer: TimerStore.State = none, at: Long = now) =
      PhotoTimerLine.of(timer, shared.toList(), at)?.time

  // --- what it says ------------------------------------------------------------------------------

  @Test fun hoursAreWrittenFromOneHourOn() {
    assertEquals("0:00", PhotoTimerLine.clock(999L))
    assertEquals("8:12", PhotoTimerLine.clock(492_000L))
    assertEquals("59:59", PhotoTimerLine.clock(3_599_999L))
    assertEquals("1:00:00", PhotoTimerLine.clock(3_600_000L))
    assertEquals("1:30:00", PhotoTimerLine.clock(90 * 60_000L))
    assertEquals("24:59:59", PhotoTimerLine.clock(SharedTimer.MAX_DURATION_MS - 1L))
  }

  @Test fun theNextToEndShowsAndAPausedOneNever() {
    assertEquals("5:00", time(running("a", 600_000L), paused("b", 60_000L), running("c", 300_000L)))
    assertNull(time(paused("b", 60_000L)))
    assertNull(time(ringing("r")))
    assertNull(time(SharedTimerOps.cancel(running("a", 600_000L), now, "kitchen-id")!!))
    assertNull(time())
  }

  @Test fun oneThatIsDueDoesNotHideTheNext() {
    assertEquals("4:00", time(running("a", 60_000L), running("b", 300_000L), at = now + 60_000L))
    assertNull(time(running("a", 60_000L), at = now + 60_000L))
  }

  @Test fun theOldTimerGoesFirstAndHasItsOwnScreenWhileItRings() {
    val old = TimerStore.State(running = true, endsAt = now + 900_000L)
    assertEquals("15:00", time(running("a", 60_000L), timer = old))
    assertEquals("1:00", time(running("a", 60_000L), timer = old.copy(endsAt = now)))
    assertNull(time(running("a", 60_000L), timer = TimerStore.State(ringing = true)))
  }

  // --- names, switched on ------------------------------------------------------------------------

  private val fit = PhotoTimerFit()
  /** One pixel a character. */
  private fun named(vararg shared: SharedTimer, timer: TimerStore.State = none, guests: Boolean = false, width: Int = 100) =
      PhotoTimerLine.of(timer, shared.toList(), now, names = true, guests = guests)
          ?.let { line -> fit.text(line, "Timer ", width.toFloat(), 1f) { it.length.toFloat() } }

  @Test fun switchedOffThereIsNoNameAndNoCount() {
    val line = PhotoTimerLine.of(none, listOf(running("a", 492_000L), paused("b", 60_000L)), now)!!
    assertNull(line.name)
    assertEquals("8:12", line.rest)
    TimerPortal(now).use {
      assertFalse(PhotoTimerNames.load(context))
      PhotoTimerNames.setEnabled(context, true)
      assertTrue(PhotoTimerNames.load(context))
      TimerStore.stopRinging(context)
      assertTrue("the old timer's own writes leave it", PhotoTimerNames.load(context))
    }
  }

  @Test fun theNameComesFirstThenHowManyOthers() {
    val pasta = running("a", 492_000L)
    assertEquals("Pasta 8:12", named(pasta))
    assertEquals("Pasta 8:12 · 1 more", named(pasta, paused("b", 60_000L)))
    assertEquals("Pasta 8:12 · 2 more", named(running("c", 900_000L, "Tea"), pasta, paused("b", 60_000L)))
    assertEquals("one that rings has its own card", "Pasta 8:12", named(pasta, ringing("r")))
    assertNull("a paused one alone still doesn't show", named(paused("b", 60_000L)))
  }

  @Test fun oneThatNobodyNamedIsJustATimer() {
    assertEquals("Timer 8:12", named(running("a", 492_000L, SharedTimer.DEFAULT_NAME)))
    val old = TimerStore.State(running = true, endsAt = now + 60_000L)
    assertEquals("Timer 1:00 · 1 more", named(running("a", 492_000L), timer = old))
  }

  @Test fun guestsSeeNoName() =
      assertEquals("Timer 8:12 · 1 more", named(running("a", 492_000L), paused("b", 60_000L), guests = true))

  @Test fun aLongNameIsCutAndTheTimeNever() {
    val long = running("a", 492_000L, "Grandma’s apple pie")
    val more = paused("b", 60_000L)
    assertEquals("Grandma’s apple pie 8:12", named(long, width = 24))
    assertEquals("Grandma’s apple p… 8:12", named(long, width = 23))
    assertEquals("Grandma’s… 8:12 · 1 more", named(long, more, width = 24))
    assertEquals("8:12 · 1 more", named(long, more, width = 14))
    val house = "\uD83C\uDFE0"
    assertEquals("half an emoji is never left", "x… 8:12", named(running("c", 492_000L, "x${house}y"), width = 8))
  }

  @Test fun theNameIsMeasuredOnceAndNotEachSecond() {
    var asked = 0
    val measure = { text: String -> asked++; text.length.toFloat() }
    val line = PhotoTimerLine.of(none, listOf(running("a", 700_000L)), now, names = true)!!
    fit.text(line, "", 10f, 1f, measure)
    val once = asked
    repeat(60) { fit.text(line.copy(time = PhotoTimerLine.clock(700_000L - it * 1_000L)), "", 10f, 1f, measure) }
    assertEquals(once, asked)
    fit.text(line.copy(time = "9:59"), "", 10f, 1f, measure)
    assertTrue("a digit less leaves more room", asked > once)
  }

  @Test fun theNameGoesAsGuestsArriveAndComesBackAfterThem() {
    val rig = Rig().apply { shared = listOf(running("a", 600_000L)) }
    var here = false
    val seen = mutableListOf<String?>()
    val watch = rig.watchInto(names = { true }, guests = { here }) { seen += it?.name }
    watch.setActive(true)
    here = true
    rig.pass(1_000L)
    here = false
    rig.pass(1_000L)
    assertEquals(listOf<String?>("Pasta", null, "Pasta"), seen)
  }

  // --- when it wakes -----------------------------------------------------------------------------

  /** The main-thread queue and the clock of one Portal, with its timers. */
  private inner class Rig {
    var at = now
    var stored = none
    var shared = emptyList<SharedTimer>()
    val shown = mutableListOf<String?>()
    var wakes = 0
    var listeners = 0
    var changed: () -> Unit = {}
    private val queue = LinkedHashMap<Runnable, Long>()
    val waiting get() = queue.size
    val watch = watchInto { shown += it?.time }

    fun watchInto(
        names: () -> Boolean = { false }, guests: (Long) -> Boolean = { false }, show: (PhotoTimerLine?) -> Unit,
    ) = PhotoTimerWatch(storedNames = names, guests = guests,
        post = { task, delay -> queue[task] = at + delay }, remove = { queue.remove(it) }, stored = { stored },
        show = show, shared = { shared }, nowMs = { at }, listen = { told ->
          listeners++
          changed = told
          told() // As the household's timers do.
          val end: () -> Unit = { listeners-- }
          end
        })

    fun change(vararg timers: SharedTimer) { shared = timers.toList(); changed() }

    fun pass(ms: Long) {
      val end = at + ms
      while (true) {
        val (task, due) = queue.entries.minByOrNull { it.value }?.toPair() ?: break
        if (due > end) break
        queue.remove(task)
        at = maxOf(at, due)
        wakes++
        task.run()
      }
      at = end
    }
  }

  @Test fun withoutARunningTimerNothingEverWakes() {
    for (timers in listOf(emptyList(), listOf(paused("p", 60_000L)), listOf(ringing("r")))) {
      val rig = Rig().apply { shared = timers }
      rig.watch.setActive(true)
      rig.pass(3_600_000L)
      assertEquals(0, rig.wakes)
      assertEquals(listOf<String?>(null), rig.shown)
    }
  }

  @Test fun aRunningTimerCountsEachSecondAndThenRests() {
    val rig = Rig().apply { shared = listOf(running("a", 3_500L)) }
    rig.watch.setActive(true)
    rig.pass(60_000L)
    assertEquals(listOf("0:03", "0:02", "0:01", "0:00", null), rig.shown)
    assertEquals(0, rig.waiting)
  }

  @Test fun aStartAPauseAndAnEndShowAtOnce() {
    val rig = Rig()
    rig.watch.setActive(true)
    rig.pass(10_500L)
    rig.change(running("a", 600_000L))
    rig.pass(0L)
    assertEquals("9:49", rig.shown.last())
    rig.change(paused("a", 600_000L))
    rig.pass(0L)
    assertNull(rig.shown.last())
    assertEquals(0, rig.waiting)
    rig.stored = TimerStore.State(running = true, endsAt = rig.at + 90_000L)
    rig.changed()
    rig.pass(0L)
    assertEquals("1:30", rig.shown.last())
  }

  @Test fun outOfSightItNeitherWaitsNorListensAndComesBackRight() {
    val rig = Rig().apply { shared = listOf(running("a", 600_000L)) }
    rig.watch.setActive(true)
    rig.watch.setActive(true)
    assertEquals(1, rig.listeners)
    rig.watch.setActive(false)
    assertEquals(0, rig.listeners)
    assertEquals(0, rig.waiting)
    rig.changed() // One that was under way.
    val before = rig.shown.size
    rig.pass(60_000L)
    assertEquals(before, rig.shown.size)
    assertEquals(0, rig.waiting)
    rig.watch.setActive(true)
    assertEquals("9:00", rig.shown.last())
  }

  @Test fun bothKindsOfTimersAreHeardUntilItEnds() = TimerPortal(now).use {
    var told = 0
    val end = PhotoTimerWatch.changes(Dispatchers.Unconfined) { told++ }
    try {
      val before = told
      running("photo-line-1", "Pasta", now + 600_000L)
      assertTrue(told > before)
      val shared = told
      said()
      assertEquals(shared + 1, told)
    } finally { end() }
    val after = told
    said()
    running("photo-line-2", "Rice", now + 600_000L)
    assertEquals(after, told)
  }

  private fun said() {
    TimerStore::class.java.getDeclaredMethod("notifyListeners").apply { isAccessible = true }.invoke(TimerStore)
  }

  // --- split screen ------------------------------------------------------------------------------

  @Test fun splitScreenCountsOnlyWhileItIsStartedInFrontAndVisible() = panel { panel, rig, text ->
    panel.setHostActive(true)
    onScreen(panel, true)
    assertEquals("not started", 0, rig.listeners)
    panel.start()
    assertEquals("Timer 1:30:00", text())
    rig.pass(1_000L)
    assertEquals("Timer 1:29:59", text())
    for (hide in listOf<(Boolean) -> Unit>({ onScreen(panel, !it) }, { panel.setHostActive(!it) })) {
      hide(true)
      assertEquals(0, rig.waiting + rig.listeners)
      hide(false)
      assertEquals(1, rig.listeners)
    }
    rig.change()
    rig.pass(0L)
    assertNull(text())
    panel.stop()
    assertEquals(0, rig.waiting + rig.listeners)
  }

  private fun onScreen(panel: SplitGlancePanel, visible: Boolean) {
    SplitGlancePanel::class.java.getDeclaredMethod("setOnScreen", Boolean::class.javaPrimitiveType)
        .apply { isAccessible = true }.invoke(panel, visible)
  }

  /** The real panel's handling over mocked views, with an hour and a half to go. The text is null while its line is gone. */
  private fun panel(test: (SplitGlancePanel, Rig, () -> String?) -> Unit) {
    val panel = Mockito.mock(SplitGlancePanel::class.java, Mockito.CALLS_REAL_METHODS)
    fun set(name: String, value: Any) =
        SplitGlancePanel::class.java.getDeclaredField(name).apply { isAccessible = true }.set(panel, value)
    var text: CharSequence = ""
    var visibility = View.GONE
    val label = Mockito.mock(TextView::class.java)
    Mockito.`when`(label.text).thenAnswer { text }
    Mockito.`when`(label.visibility).thenAnswer { visibility }
    Mockito.doAnswer { text = it.getArgument(0); null }.`when`(label).setText(Mockito.any(CharSequence::class.java))
    Mockito.doAnswer { visibility = it.getArgument(0); null }.`when`(label).setVisibility(Mockito.anyInt())
    val rig = Rig().apply { shared = listOf(running("a", 90 * 60_000L)) }
    val show = SplitGlancePanel::class.java.getDeclaredMethod("showTimer", PhotoTimerLine::class.java).apply { isAccessible = true }
    set("view", Mockito.mock(LinearLayout::class.java))
    set("covered", { false })
    set("ui", Mockito.mock(android.os.Handler::class.java))
    set("tick", Mockito.mock(SplitGlancePanel::class.java.getDeclaredField("tick").type))
    set("timerLine", label)
    set("timerFit", PhotoTimerFit())
    set("timers", rig.watchInto { show.invoke(panel, it) })
    Mockito.mockStatic(android.os.SystemClock::class.java).use {
      try { test(panel, rig) { if (visibility == View.VISIBLE) text.toString() else null } } finally {
        panel.stop()
        // The app-wide record: leave it as a fresh start for the other suites.
        FeatureEvidence.shared.open { null }
      }
    }
  }
}
