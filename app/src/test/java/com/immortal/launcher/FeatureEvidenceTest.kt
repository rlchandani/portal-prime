/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Resources
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** `/screensaver/drawn`: what is on the photo screen, not what is switched on, and never what it says. */
class FeatureEvidenceTest {
  private var now = 0L
  private val evidence = FeatureEvidence { now }
  private fun read() = evidence.read { it() }
  private fun state(o: JSONObject) = o.getString("state")
  private fun keys(o: JSONObject): Set<String> = o.keys().asSequence().toSet()

  private val everything = DrawnFace("immortal-classic", largeWeatherSp = 36, highLow = true, photoDate = true)

  @Test fun unknownUntilAPhotoScreenIsSeen() {
    var asked = false
    val o = evidence.read { asked = true; it() }
    assertEquals(setOf("state"), keys(o))
    assertEquals("unknown", state(o))
    assertFalse("the main thread is left alone", asked)
  }

  @Test fun theAnswerHasOnlyTheAllowedKeys() {
    evidence.open { everything }.resume()
    val o = read()
    assertEquals(setOf("state", "ageSeconds", "face", "largeWeather", "largeWeatherSp", "highLow", "photoDate",
        "photosWithDate"), keys(o))
    assertEquals("now", state(o))
    assertEquals(0L, o.getLong("ageSeconds"))
    assertEquals("immortal-classic", o.getString("face"))
    assertTrue(o.getBoolean("largeWeather"))
    assertEquals(36, o.getInt("largeWeatherSp"))
    assertTrue(o.getBoolean("highLow"))
    assertTrue(o.getBoolean("photoDate"))
  }

  @Test fun eachReadLooksAgain() {
    var drawn = DrawnFace("immortal-classic")
    evidence.open { drawn }.resume()
    val off = read()
    assertFalse(off.getBoolean("largeWeather"))
    assertTrue(off.isNull("largeWeatherSp"))
    drawn = everything
    assertTrue(read().getBoolean("largeWeather"))
    drawn = DrawnFace("immortal-classic")
    assertFalse(read().getBoolean("largeWeather"))
  }

  @Test fun aCoveredScreenKeepsItsLastLookAndAges() {
    val looks = ArrayList<Boolean>()
    val screen = evidence.open { leaving -> looks += leaving; everything }
    screen.resume()
    now = 5_000L
    screen.leave()
    screen.leave()
    now = 65_900L
    val o = read()
    assertEquals("earlier", state(o))
    assertEquals(60L, o.getLong("ageSeconds"))
    assertEquals("one look as it went, none after", listOf(true), looks)
  }

  @Test fun aLastLookThatFailsStaysHereAndIsLogged() {
    val failures = ArrayList<Exception>()
    val careful = FeatureEvidence({ failures += it }) { now }
    var broken = false
    val screen = careful.open { if (broken) error("view gone") else everything }
    screen.resume()
    careful.read { it() }
    broken = true
    now = 2_000L
    screen.leave()
    assertEquals(listOf("view gone"), failures.map { it.message })
    val o = careful.read { it() }
    assertEquals("earlier", state(o))
    assertEquals("the look before it stands", 2L, o.getLong("ageSeconds"))
  }

  @Test fun aBusyMainThreadOrAWindowThatIsNotUpNeverReadsAsNow() {
    var up = true
    evidence.open { if (up) everything else null }.resume()
    read()
    now = 3_000L
    val busy = evidence.read { false }
    assertEquals("earlier", state(busy))
    assertEquals(3L, busy.getLong("ageSeconds"))
    up = false
    assertEquals("earlier", state(read()))
  }

  @Test fun anotherFaceStartsAfresh() {
    val first = evidence.open { everything }
    first.resume()
    first.photo(true)
    assertEquals(1, read().getInt("photosWithDate"))
    val second = evidence.open { DrawnFace("flip") }
    assertEquals("the first face still stands until the second is up", "immortal-classic", read().getString("face"))
    second.resume()
    // The old host goes after the new one came: it must not write over it.
    first.leave()
    val o = read()
    assertEquals("flip", o.getString("face"))
    assertFalse(o.getBoolean("largeWeather"))
    assertEquals(0, o.getInt("photosWithDate"))
  }

  @Test fun aFaceThatWasNeverUpIsUnknown() {
    val first = evidence.open { everything }
    first.resume()
    first.leave()
    evidence.open { DrawnFace("flip") }
    assertEquals("unknown", state(read()))
  }

  @Test fun photosWithADateAreCountedOncePerPhoto() {
    var drawn = everything
    val screen = evidence.open { drawn }
    screen.resume()
    screen.photo(true)
    screen.photo(null)
    screen.photo(true)
    assertEquals(2, read().getInt("photosWithDate"))
    assertEquals("reading doesn't count", 2, read().getInt("photosWithDate"))
    // Set while covered: it counts when it is seen, and not at all when the next photo came first.
    drawn = everything.copy(photoDate = false)
    screen.photo(false)
    assertEquals(2, read().getInt("photosWithDate"))
    drawn = everything
    assertEquals(3, read().getInt("photosWithDate"))
    assertEquals(3, read().getInt("photosWithDate"))
    screen.photo(false)
    screen.photo(null)
    assertEquals(3, read().getInt("photosWithDate"))
  }

  @Test fun onlyBuiltInFacesAreNamed() {
    FaceCatalog.entries.forEach { assertEquals(it.id, FeatureEvidence.kind(it.id)) }
    assertEquals("other", FeatureEvidence.kind("preview"))
    assertEquals("other", FeatureEvidence.kind("Our holiday"))
    assertTrue(FeatureEvidence.KINDS.containsAll(listOf("none", "flip-night", "split-glance", "hidden", "other")))
  }

  // --- the real renderer's look at its own views ------------------------------------------------

  @Test fun switchedOnIsNotDrawn() = overlay { f ->
    f.set("largeWeather", true)
    // Nothing fetched yet: the lines are there, hidden or empty.
    f.set("weatherView", label("", shown = false))
    f.set("weatherRangeView", label("", shown = false))
    f.set("captionDate", label("", shown = false))
    assertEquals(DrawnFace("immortal-classic"), f.look())
  }

  @Test fun whatIsDrawnIsReported() = overlay { f ->
    f.set("largeWeather", true)
    f.set("weatherView", label("SECRET 72", px = 54f))
    f.set("weatherRangeView", label("SECRET 78 60"))
    f.set("captionDate", label("SECRET day"))
    assertEquals(DrawnFace("immortal-classic", 36, highLow = true, photoDate = true), f.look())
    assertFalse("SECRET" in f.look().toString())
  }

  @Test fun theSmallWeatherIsNotLarge() = overlay { f ->
    f.set("weatherView", label("72"))
    assertEquals(DrawnFace("immortal-classic"), f.look())
  }

  @Test fun aLineThatIsEmptyFadedOrNotLaidOutIsNotDrawn() {
    assertTrue(DrawnViews.text(label("72")))
    assertFalse(DrawnViews.text(label(" ")))
    assertFalse(DrawnViews.text(label("72", shown = false)))
    assertFalse(DrawnViews.text(label("72", alpha = 0f)))
    assertFalse(DrawnViews.text(label("72", width = 0)))
    assertFalse(DrawnViews.text(null))
  }

  @Test fun aHiddenOverlayDrawsNothing() = overlay { f ->
    f.set("weatherRangeView", label("H"))
    Mockito.`when`(f.root.isShown).thenReturn(false)
    assertEquals(DrawnFace("hidden"), f.look())
  }

  @Test fun aFaceBehindAWebPageOrTheDashboardIsHiddenAndItsPhotosWait() = overlay { f ->
    var covered = true
    f.renderer.covered = { covered }
    f.set("captionPanel", Mockito.mock(LinearLayout::class.java))
    f.set("captionDate", label("day"))
    assertEquals(DrawnFace("hidden"), f.look())
    val screen = evidence.open { f.look(it) }
    f.set("drawn", screen)
    f.work.start()
    screen.resume()
    f.renderer.setPhotoDate("day")
    assertEquals(0, read().getInt("photosWithDate"))
    covered = false
    assertEquals(1, read().getInt("photosWithDate"))
    assertEquals(DrawnFace("immortal-classic", photoDate = true), f.look())
  }

  @Test fun theFrameKnowsWhenAWebPageOrTheDashboardIsInFront() {
    val rig = PhotoFrameGoldenRig(mapOf("mode" to ScreensaverConfig.MODE_CLASSIC, "interval_sec" to 30,
        "ambient_dashboard" to true))
    try {
      val frame = rig.create()
      rig.buildQuietly()
      rig.start()
      fun field(name: String) = PhotoFrameController::class.java.getDeclaredField(name).apply { isAccessible = true }
      fun covered() = PhotoFrameController::class.java.getDeclaredMethod("faceCovered")
          .apply { isAccessible = true }.invoke(frame) as Boolean
      assertFalse(covered())
      field("webPageActive").setBoolean(frame, true)
      assertTrue(covered())
      field("webPageActive").setBoolean(frame, false)
      val dashboard = field("dashboard").get(frame) as PhotoFrameDashboard
      dashboard.cycle.run()
      assertTrue(covered())
      rig.advance(PhotoFrameDashboard.SHOW_MS)
      assertFalse(covered())
    } finally { rig.close() }
  }

  @Test fun anOverlayWithoutAVisibleWindowSaysNothingUnlessItIsLeaving() = overlay { f ->
    Mockito.`when`(f.root.windowVisibility).thenReturn(View.GONE)
    assertEquals(null, f.look())
    assertEquals(DrawnFace("immortal-classic"), f.look(leaving = true))
    Mockito.`when`(f.root.isAttachedToWindow).thenReturn(false)
    assertEquals(null, f.look(leaving = true))
  }

  @Test fun aPhotosDateCountsOnceThoughItsPlaceFollows() = overlay { f ->
    val screen = evidence.open { f.look(it) }
    f.set("drawn", screen)
    f.set("captionPanel", Mockito.mock(LinearLayout::class.java))
    f.set("captionDate", label("day"))
    f.work.start()
    // The real way there: covered, then uncovered.
    f.renderer.setHostActive(false)
    assertEquals("unknown", state(read()))
    f.renderer.setHostActive(true)
    assertEquals("now", state(read()))
    f.renderer.setPhotoDate("day")
    f.renderer.setPhotoDate("day", place = "place")
    assertEquals(1, read().getInt("photosWithDate"))
    f.renderer.setPhotoDate("day")
    assertEquals(2, read().getInt("photosWithDate"))
    now = 9_000L
    f.renderer.setHostActive(false)
    now = 10_000L
    val o = read()
    assertEquals("earlier", state(o))
    assertEquals(1L, o.getLong("ageSeconds"))
    f.renderer.setHostActive(true)
    assertEquals("now", state(read()))
  }

  // --- split glance ------------------------------------------------------------------------------

  @Test fun aSplitPanelUnderADreamIsNotOnScreenAndComesBackAfterIt() = splitPanel { panel ->
    panel.setHostActive(true)
    panel.start()
    assertEquals("now", state(readShared()))
    assertEquals("split-glance", readShared().getString("face"))
    // Its window stays visible all along: only the host's word tells.
    panel.setHostActive(false)
    assertEquals("earlier", state(readShared()))
    panel.setHostActive(true)
    assertEquals("now", state(readShared()))
    panel.stop()
    assertEquals("earlier", state(readShared()))
    panel.setHostActive(true)
    assertEquals("a stopped panel stays gone", "earlier", state(readShared()))
  }

  @Test fun aSplitPanelStartedWhileCoveredWaits() = splitPanel { panel ->
    panel.setHostActive(false)
    panel.start()
    assertEquals("unknown", state(readShared()))
    panel.setHostActive(true)
    assertEquals("now", state(readShared()))
  }

  @Test fun theFrameTellsTheSplitPanelWhenItIsCovered() {
    val rig = PhotoFrameGoldenRig(mapOf("mode" to ScreensaverConfig.MODE_SPLIT_GLANCE, "interval_sec" to 17))
    try {
      rig.create(); rig.buildQuietly(); rig.start()
      rig.hostActive(false)
      rig.hostActive(true)
      val told = rig.out.filter { it.startsWith("SplitGlancePanel1.setHostActive") || it == "SplitGlancePanel1.start()" }
      assertEquals(listOf("SplitGlancePanel1.setHostActive(true)", "SplitGlancePanel1.start()",
          "SplitGlancePanel1.setHostActive(false)", "SplitGlancePanel1.setHostActive(true)"), told)
    } finally { rig.close() }
  }

  @Test fun aSplitPanelBehindAWebPageIsHidden() = splitPanel { panel ->
    splitCovered = true
    panel.setHostActive(true)
    panel.start()
    assertEquals("hidden", readShared().getString("face"))
    assertFalse(readShared().getBoolean("highLow"))
    splitCovered = false
    assertEquals("split-glance", readShared().getString("face"))
    assertTrue(readShared().getBoolean("highLow"))
  }

  private var splitCovered = false
  private fun readShared() = FeatureEvidence.shared.read { it() }

  /** The real panel's start, stop and cover handling over mocked views: its constructor needs real ones. */
  private fun splitPanel(test: (SplitGlancePanel) -> Unit) {
    val panel = Mockito.mock(SplitGlancePanel::class.java, Mockito.CALLS_REAL_METHODS)
    fun set(name: String, make: (Class<*>) -> Any) = SplitGlancePanel::class.java.getDeclaredField(name)
        .apply { isAccessible = true }.let { it.set(panel, make(it.type)) }
    set("view") {
      Mockito.mock(LinearLayout::class.java).also { v ->
        Mockito.`when`(v.isAttachedToWindow).thenReturn(true)
        Mockito.`when`(v.isShown).thenReturn(true)
        Mockito.`when`(v.alpha).thenReturn(1f)
        Mockito.`when`(v.windowVisibility).thenReturn(View.VISIBLE)
      }
    }
    set("covered") { { splitCovered } }
    set("weatherRange") { label("range") }
    set("ui") { Mockito.mock(Handler::class.java) }
    set("tick") { Mockito.mock(it) }
    set("timers") { Mockito.mock(it) }
    Mockito.mockStatic(SystemClock::class.java).use {
      try { test(panel) } finally {
        panel.stop()
        // The app-wide record: leave it as a fresh start for the other suites.
        FeatureEvidence.shared.open { null }
      }
    }
  }

  // --- the wait for the main thread --------------------------------------------------------------

  @Test fun aMainThreadThatIsGoneBusyOrFailingAnswersNo() {
    val context = Mockito.mock(Context::class.java)
    var post: (Runnable) -> Boolean = { it.run(); true }
    Mockito.mockStatic(Log::class.java).use {
      Mockito.mockStatic(Looper::class.java).use {
        Mockito.mockConstruction(Handler::class.java) { h, _ ->
          Mockito.`when`(h.post(Mockito.any(Runnable::class.java))).thenAnswer { call -> post(call.getArgument(0)) }
        }.use { handlers ->
          val host = FleetAndroidHost(context)
          val wait = FleetAndroidHost::class.java.getDeclaredMethod("onMainSoon", Function0::class.java)
              .apply { isAccessible = true }
          fun ask(look: () -> Boolean) = wait.invoke(host, look) as Boolean
          assertTrue(ask { true })
          assertFalse(ask { false })
          assertFalse("a look that throws", ask { error("view gone") })
          post = { false }
          assertFalse("no main thread", ask { true })
          post = { true }
          assertFalse("never ran", ask { true })
          Mockito.verify(handlers.constructed().single()).removeCallbacks(Mockito.any(Runnable::class.java))
        }
      }
    }
  }

  /** The look runs from the fleet's read and as a screen leaves: never from a tick, a frame or a layout. */
  @Test fun nothingLooksWhileDrawing() {
    for ((file, look) in listOf("FaceRenderer.kt" to "lookAtOverlay", "SplitGlancePanel.kt" to "lookAtPanel")) {
      val source = source(file)
      assertEquals("$file: its definition and the one it is opened with", 2, Regex("\\b$look\\b").findAll(source).count())
      val tick = source.substringAfter("private val tick").substringBefore("postDelayed")
      assertFalse(file, "drawn" in tick || "DrawnViews" in tick)
    }
  }

  private fun source(name: String): String =
      (java.io.File("src/main/java/com/immortal/launcher/$name").takeIf { it.exists() }
          ?: java.io.File("app/src/main/java/com/immortal/launcher/$name")).readText()

  private fun label(text: String, shown: Boolean = true, alpha: Float = 1f, width: Int = 100, px: Float = 33f): TextView =
      Mockito.mock(TextView::class.java).also {
        Mockito.`when`(it.text).thenReturn(text)
        Mockito.`when`(it.isShown).thenReturn(shown)
        Mockito.`when`(it.alpha).thenReturn(alpha)
        Mockito.`when`(it.width).thenReturn(width)
        Mockito.`when`(it.height).thenReturn(40)
        Mockito.`when`(it.textSize).thenReturn(px)
      }

  private class Overlay(val renderer: FaceRenderer) {
    val root: FrameLayout = renderer.view
    val work = field("work").get(renderer) as FaceRendererWorkState
    private fun field(name: String) = FaceRenderer::class.java.getDeclaredField(name).apply { isAccessible = true }
    fun set(name: String, value: Any?) = field(name).set(renderer, value)
    fun look(leaving: Boolean = false): DrawnFace? =
        FaceRenderer::class.java.getDeclaredMethod("lookAtOverlay", Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(renderer, leaving) as DrawnFace?
  }

  /** A real renderer over a mocked window that is up. */
  private fun overlay(test: (Overlay) -> Unit) {
    val context = Mockito.mock(Context::class.java)
    val resources = Mockito.mock(Resources::class.java)
    val metrics = Mockito.mock(DisplayMetrics::class.java).apply { density = 1.5f; scaledDensity = 1.5f }
    Mockito.`when`(context.resources).thenReturn(resources)
    Mockito.`when`(resources.displayMetrics).thenReturn(metrics)
    // The renderer's tick reads the kitchen timer.
    val prefs = Mockito.mock(SharedPreferences::class.java)
    Mockito.`when`(context.getSharedPreferences(Mockito.anyString(), Mockito.anyInt())).thenReturn(prefs)
    Mockito.mockStatic(Looper::class.java).use { loops ->
      loops.`when`<Looper> { Looper.getMainLooper() }.thenReturn(Mockito.mock(Looper::class.java))
      Mockito.mockConstruction(Handler::class.java).use {
        Mockito.mockConstruction(FrameLayout.LayoutParams::class.java).use {
          Mockito.mockConstruction(FrameLayout::class.java) { root, _ ->
            Mockito.`when`(root.isAttachedToWindow).thenReturn(true)
            Mockito.`when`(root.isShown).thenReturn(true)
            Mockito.`when`(root.alpha).thenReturn(1f)
            Mockito.`when`(root.windowVisibility).thenReturn(View.VISIBLE)
          }.use {
            val renderer = FaceRenderer(context)
            try { test(Overlay(renderer)) } finally { renderer.stop() }
          }
        }
      }
    }
  }
}
