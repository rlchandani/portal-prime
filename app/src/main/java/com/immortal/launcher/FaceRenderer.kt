/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.abs

/**
 * Builds and drives the screensaver **overlay** from a [Face] — clock, date, weather,
 * battery, and the now-playing card — laid out on the 9-point grid. The photo/video layer
 * and all source/power logic stay in [PhotoFrameController]; this owns only what's drawn on
 * top, plus the per-second tick, the weather fetch, and the now-playing subscription.
 *
 * This is the new render path that replaces the original hardcoded overlay. [Face.immortalClassic]
 * reproduces that original face through it; richer modes (flip / analog / word / gradient /
 * neon) extend the widget builders here.
 */
class FaceRenderer(
    private val context: Context,
    private val weatherRefreshMs: Long = 30 * 60_000L,
    private val weatherFetch: (Context) -> String = { Weather.fetch(it) },
    /** Monotonic clock shared with [NowPlayingState.positionUpdatedElapsedMs]. */
    private val elapsedRealtime: () -> Long = SystemClock::elapsedRealtime,
    /** In place of [weatherFetch] while "Larger weather" is on. */
    private val todayFetch: (Context) -> Weather.Today? = { Weather.fetchToday(it) },
) {
  private val io = Executors.newSingleThreadExecutor()
  private val ui = Handler(Looper.getMainLooper())
  private val assets = AssetResolver(context)
  private val work = FaceRendererWorkState()
  private var weatherRequest: Future<*>? = null
  /** The [Weather.placeRevision] the weather shown (or being fetched) belongs to. */
  private var weatherPlace = Weather.placeRevision
  private var stopPlaceWatch: (() -> Unit)? = null
  private var artRequest: Future<*>? = null
  private var artRequestId = 0L

  private var face: Face = Face("immortal-classic")

  // Anti-burn-in drift radius (px). The always-on overlay is nudged within ±this by
  // [tick] so no pixel stays lit in one spot for long; the overlay is oversized by the
  // same amount (negative margins below) so the drift never bares a strip of the layer
  // beneath at a screen edge — matters most for the full-bleed flip clock.
  // Small radius: a few px is enough to spread the bright content over time, and keeps the slow
  // drift well below what the eye catches. (dp(6) earlier was large enough to read as motion.)
  private val burnInMaxPx: Int by lazy { dp(3) }
  // Whether the pixel-shift runs at all (user setting); read once per [start].
  private var antiBurnInOn: Boolean = true

  /** The overlay container, added above the photo layer by the host. */
  val view: FrameLayout by lazy {
    FrameLayout(context).apply {
      // MATCH_PARENT plus a negative margin on every edge makes the overlay slightly
      // larger than the screen, so the burn-in drift (±[burnInMaxPx]) always keeps it
      // fully covering the display.
      layoutParams =
          FrameLayout.LayoutParams(MATCH, MATCH).apply {
            setMargins(-burnInMaxPx, -burnInMaxPx, -burnInMaxPx, -burnInMaxPx)
          }
      // Let text shadows overflow their tight boxes instead of being clipped into hard rectangles.
      clipChildren = false
      clipToPadding = false
      // A turn of the Mini changes the compact grid (upright top stack vs turned corners).
      addOnLayoutChangeListener { _, l, t, r, b, ol, ot, orr, ob ->
        if (r - l != orr - ol || b - t != ob - ot) post { if (!work.isStopped) applyGrid() }
      }
    }
  }

  /** The window class the overlay grid was last laid out for (null before the first build). */
  private var gridClass: LayoutClass? = null
  /** The compact Bold date's wanted size in px (null = the shipped meta text size). */
  private var centreDatePx: Float? = null
  /**
   * Upright Mini: the bottom (px) of a card reserved across the top (the calendar), so a centred
   * face (Big, Bold, Flip) is centred in the space below it instead of running into it. 0 = none.
   */
  var reservedTop: () -> Int = { 0 }

  /** Re-place the centred face after [reservedTop] changed. No-op outside the upright grid. */
  fun refreshReservedTop() {
    val cls = gridClass ?: return
    if (!cls.compactPortrait) return
    buckets[GridPosition.MIDDLE_CENTER]?.let { placeBucket(GridPosition.MIDDLE_CENTER, it, cls) }
  }

  /** The timer, now playing and calendar stack under the top margin upright; see [topStackBottom]. */
  var onTopStackChanged: (() -> Unit)? = null

  // Position buckets (a vertical stack per used grid cell), created on demand.
  private val buckets = HashMap<GridPosition, LinearLayout>()
  private var paperPhotoSurface = false
  private var photoScrim: View? = null
  private val paperBackedBuckets = HashSet<LinearLayout>()
  private val paperForegrounds = HashMap<View, Int>()

  /** Keep configured native clock colors readable on the Paper photo margin in every position. */
  fun setPaperPhotoSurface(enabled: Boolean) {
    if (paperPhotoSurface == enabled) return
    paperPhotoSurface = enabled
    buckets.values.forEach(::applyPhotoBucketBacking)
    val dividerColor = if (enabled &&
        PaperWidgetContrast.backing(FaceStyle.colorWithOpacity(face.clock.color, face.clock.opacity)) ==
            PaperWidgetContrast.LIGHT) 0x88343A30.toInt() else 0x88FFFFFF.toInt()
    batteryDivider?.setTextColor(dividerColor)
    weatherDivider?.setTextColor(dividerColor)
    if (enabled) {
      detachFramedScrimListener()
      photoScrim?.visibility = View.INVISIBLE
    } else {
      photoScrim?.visibility = View.VISIBLE
      if (ScreensaverConfig.load(context).mode == "framed") photoScrim?.let(::watchFramedScrim)
    }
  }

  private fun applyPhotoBucketBacking(bucket: LinearLayout) {
    val visible = (0 until bucket.childCount).map { bucket.getChildAt(it) }
        .filter(::hasVisiblePaperContent)
    val backed = paperPhotoSurface && visible.isNotEmpty()
    // Visibility can change on a retained timer/music/caption bucket. Change padding only
    // when its state changes, so the layout observer settles instead of causing a loop.
    if (backed != paperBackedBuckets.contains(bucket)) {
      if (backed) paperBackedBuckets.add(bucket) else paperBackedBuckets.remove(bucket)
      val inset = if (backed) dp(12) else 0
      bucket.setPadding(inset, inset, inset, inset)
      bucket.background = if (backed) PaperWidgetBackground(dp(12).toFloat()) else null
    }
    if (backed) (bucket.background as? PaperWidgetBackground)?.update(visible.map { child ->
      child to (paperForegrounds[child] ?: (child as? TextView)?.currentTextColor ?: Color.WHITE)
    })
  }

  fun refreshPaperPhotoSurface() {
    if (paperPhotoSurface) buckets.values.forEach(::applyPhotoBucketBacking)
  }

  /** A visible metadata wrapper can still be empty after battery/weather hide their children. */
  private fun hasVisiblePaperContent(child: View): Boolean =
      child.visibility == View.VISIBLE && (child !is ViewGroup ||
          (0 until child.childCount).any { hasVisiblePaperContent(child.getChildAt(it)) })
  private var framedScrimListener: ViewTreeObserver.OnGlobalLayoutListener? = null

  private fun detachFramedScrimListener() {
    framedScrimListener?.let { listener ->
      if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnGlobalLayoutListener(listener)
    }
    framedScrimListener = null
  }

  private fun watchFramedScrim(scrim: View) {
    val display = context.resources.displayMetrics
    val listener = ViewTreeObserver.OnGlobalLayoutListener {
      // A visible but unmeasured bucket is unknown, not an empty reservation. INVISIBLE keeps
      // the scrim's own geometry stable; only a changed decision requests another layout.
      val unknown = view.width <= 0 || view.height <= 0 || buckets.values.any { bucket ->
        bucket.visibility == View.VISIBLE &&
            (0 until bucket.childCount).any { bucket.getChildAt(it).visibility == View.VISIBLE } &&
            (bucket.width <= 0 || bucket.height <= 0)
      }
      val occupied = if (unknown) null else photoOcclusions().map { area ->
        SlideshowPresentationPolicy.Bounds(area.left, area.top, area.right, area.bottom)
      }
      val shade = SlideshowPresentationPolicy.framedOverlaysNeedScrim(
          display.widthPixels, display.heightPixels, display.density, occupied)
      val visibility = if (shade) View.VISIBLE else View.INVISIBLE
      if (scrim.visibility != visibility) scrim.visibility = visibility
    }
    framedScrimListener = listener
    view.viewTreeObserver.addOnGlobalLayoutListener(listener)
  }

  /** Measured widget areas in window pixels, padded for the small burn-in drift. */
  fun photoOcclusions(): List<android.graphics.Rect> =
      if (view.visibility != View.VISIBLE) emptyList()
      else if (!captureDates) buckets.values.mapNotNull(::photoOcclusion)
      else buckets.values.mapNotNull { bucket ->
        val area = photoOcclusion(bucket)
        if (bucket !== captionPanel?.parent) area
        else captionArea.hold(
            listOf(view.width, view.height, nowPlayingCard?.takeIf { it.parent === bucket }?.visibility),
            area?.let { StickyArea.Area(it.left, it.top, it.right, it.bottom) })
            ?.let { android.graphics.Rect(it.left, it.top, it.right, it.bottom) }
      }

  private fun photoOcclusion(bucket: LinearLayout): android.graphics.Rect? =
    if (bucket.visibility != View.VISIBLE || bucket.width <= 0 || bucket.height <= 0 ||
        bucket.childCount == 0 || (paperPhotoSurface && (0 until bucket.childCount).none {
          hasVisiblePaperContent(bucket.getChildAt(it))
        })) null
    else {
      val position = IntArray(2)
      bucket.getLocationInWindow(position)
      val padding = dp(12)
      android.graphics.Rect(position[0] - padding, position[1] - padding,
          position[0] + bucket.width + padding, position[1] + bucket.height + padding)
    }

  // Time-bearing views the tick refreshes; null when the face omits them.
  private var clockFace: ClockFaceView? = null
  private var dateView: TextView? = null
  private var batteryView: TextView? = null
  private var batteryDivider: TextView? = null
  private var batteryReceiver: BroadcastReceiver? = null
  private var batteryStatus: Pair<Int, Boolean> = -1 to false
  private var weatherView: TextView? = null
  private var weatherDivider: TextView? = null
  private var weatherText: String = ""
  /** "Larger weather" is on: [weatherView] is its own line under the clock, with today's high and low beside it. */
  private var largeWeather = false
  private var weatherRangeView: TextView? = null
  /** The texts of the line under the clock with their sizes in px; null when it wraps at the clock's width instead. */
  private var metaRow: List<Pair<TextView, Float>>? = null
  /** What [metaRow] was last fitted for. */
  private var metaRowFitted: Any? = null
  private var weatherToday: Weather.Today? = null
  private var blinkOn = true

  // A running countdown timer (started from the home-screen Timers widget), shown top-center so it
  // stays visible on every face; hidden whenever no timer is active.
  private var timerView: TextView? = null
  // Fullscreen "time's up" alarm overlay (swipe to stop), shown while the timer is ringing.
  private var timerAlarmOverlay: View? = null
  private var timerThumb: View? = null
  private var timerSlideText: View? = null
  private var alarmMaxX = 0f
  private var alarmTouchDownX = 0f
  private var alarmThumbStart = 0f

  // Now-playing card.
  private var nowPlayingCard: LinearLayout? = null
  private var npArt: ImageView? = null
  // null means unbound/retry; an empty URL means the current track has no artwork.
  private var lastArtUrl: String? = null
  private var lastArtBitmap: Bitmap? = null
  private var npListener: NowPlayingHub.Listener? = null
  // Ambient presentation + walk-up controls; null when the face has no now-playing card.
  private var musicCard: AmbientMusicCardController? = null

  // Photo caption (place / date + "on this day" badge). Grid element, fed via [setCaption].
  private var captionPanel: LinearLayout? = null
  /** False when the face turned photo captions off; only the fresh-photo badge shows then. */
  private var captionMetadata = true
  /** "Photo date" is on: the date line is sized for the screen and its place is kept ([StickyArea]). */
  private var captureDates = false
  private val captionArea = StickyArea()
  private var captionMemory: TextView? = null
  private var captionPlace: TextView? = null
  private var captionDate: TextView? = null

  /** What this overlay really draws, for the fleet; null until [start]. */
  private var drawn: FeatureEvidence.Screen? = null
  /** Something of the host's own is in front of the whole overlay. Only [drawn] asks. */
  var covered: () -> Boolean = { false }

  fun start(face: Face) {
    if (!work.start()) return
    this.face = face
    antiBurnInOn = ScreensaverConfig.load(context).antiBurnIn
    buildOverlay()
    drawn = FeatureEvidence.shared.open(::lookAtOverlay)
    if (work.isActive) resumeHostWork()
  }

  /**
   * Suspend owned work while the host is hidden, retaining every overlay view. Main thread only;
   * independent of the user's playback pause. May be set before [start]; [stop] remains terminal.
   */
  fun setHostActive(active: Boolean) {
    if (!work.setHostActive(active)) return
    if (work.isActive) resumeHostWork() else suspendHostWork()
  }

  /** Refresh visible time/date for a returning cover; media, listeners and timers stay paused. */
  fun refreshRetainedTime(now: Date) {
    if (work.isStopped) return
    clockFace?.refreshForReveal(now, blinkOn)
    if (face.clock.showDate) dateView?.setMetadataText(face.clock.dateFormat.format(now))
    fitMetaRow()
  }

  private fun resumeHostWork() {
    val token = work.token() ?: return
    drawn?.resume()
    clockFace?.setHostActive(true)
    TimerStore.addListener(timerChanged)
    timerStale = true
    shownMeta = null
    tick.run()
    refreshWeather.run()
    if (stopPlaceWatch == null) stopPlaceWatch = Weather.observePlace {
      ui.post {
        ui.removeCallbacks(refreshWeather)
        refreshWeather.run()
      }
    }
    if (nowPlayingCard != null && npListener == null) {
      npListener = NowPlayingHub.Listener {
        if (work.isCurrent(token)) ui.post {
          // A detached listener may still be in a publisher's snapshot. Read the latest track
          // here so a queued replay cannot overwrite newer state.
          if (work.isCurrent(token)) updateNowPlaying(NowPlayingHub.current)
        }
      }
      NowPlayingHub.addListener(npListener!!)
      updateNowPlaying(NowPlayingHub.current)
    }
  }

  /** Reads the overlay's views when the fleet asks, and once as the overlay goes away. */
  private fun lookAtOverlay(leaving: Boolean): DrawnFace? {
    if (!DrawnViews.windowUp(view, leaving)) return null
    if (covered() || !DrawnViews.shown(view)) return DrawnFace(FeatureEvidence.HIDDEN)
    val large = weatherView?.takeIf { largeWeather && DrawnViews.text(it) }
    return DrawnFace(
        face = FeatureEvidence.kind(face.id),
        largeWeatherSp = large?.let { DrawnViews.sp(it, context.resources.displayMetrics.scaledDensity) },
        highLow = DrawnViews.text(weatherRangeView),
        photoDate = DrawnViews.text(captionDate))
  }

  /** The caption now stands for another photo: count it when its date is on screen. */
  private fun notePhotoDate() {
    val screen = drawn ?: return
    val date = captionDate
    val hasDate = date != null && date.visibility == View.VISIBLE && captionPanel?.visibility == View.VISIBLE
    screen.photo(if (hasDate) work.isActive && !covered() && DrawnViews.shown(date) else null)
  }

  private fun suspendHostWork() {
    drawn?.leave()
    val oldBatteryReceiver = batteryReceiver
    batteryReceiver = null
    batteryStatus = -1 to false
    if (oldBatteryReceiver != null) runCatching { context.unregisterReceiver(oldBatteryReceiver) }
    TimerStore.removeListener(timerChanged)
    stopPlaceWatch?.invoke()
    stopPlaceWatch = null
    frameWeather.end()
    ui.removeCallbacksAndMessages(null)
    npListener?.let { NowPlayingHub.removeListener(it) }
    npListener = null
    musicCard?.suspend()
    weatherRequest?.cancel(true)
    weatherRequest = null
    // Retain the overlay views, but release hidden pixels and invalidate pending completions.
    clearNowPlayingArtwork()
    clockFace?.setHostActive(false)
    timerThumb?.animate()?.cancel()
  }

  /** Permanently release this renderer; neither [start] nor [setHostActive] can restart it. */
  fun stop() {
    if (!work.stop()) return
    detachFramedScrimListener()
    photoScrim = null
    suspendHostWork()
    clockFace?.dispose()
    io.shutdownNow()
    paperForegrounds.clear()
  }

  // --- overlay assembly -------------------------------------------------------
  private fun buildOverlay() {
    detachFramedScrimListener()
    photoScrim = null
    view.removeAllViews()
    buckets.clear()
    paperBackedBuckets.clear()
    paperForegrounds.clear()
    // Caption views are rebuilt below (or not, on a full-bleed face) — drop stale refs so a
    // late setCaption() can't poke a detached view from the previous face.
    captionPanel = null
    captionMetadata = true
    captionPlace = null
    captionDate = null
    weatherRangeView = null
    metaRow = null
    val screensaver = ScreensaverConfig.load(context)
    largeWeather = screensaver.largeWeather

    buildClockCluster(face.clock)
    val fullBleed = clockFace?.fullBleed == true

    // Now-playing shows on EVERY face — including the full-bleed flip clock — whenever the user has
    // the setting on (it's high-value enough to be its own switch, not tied to face selection). It's
    // built BEFORE the caption so that when they share a cell (both default bottom-right) the
    // now-playing card sits on top and the smaller photo caption tucks beneath it. Self-hides until
    // music is playing.
    if (screensaver.showNowPlaying) buildNowPlaying(face.nowPlaying)

    // A full-bleed clock (e.g. the Fliqlo flip clock) owns the whole frame on its own near-black
    // background, so skip the scrim and the date/battery/weather widgets — none should overlay it.
    if (!fullBleed) {
      // Gallery places metadata in reserved matte space. Shading the whole lower screen would
      // needlessly alter its photo colors; other styles still need readability over photos.
      if (SlideshowPresentationPolicy.needsPhotoScrim(screensaver.mode)) {
        val scrimHeight = (context.resources.displayMetrics.heightPixels * 0.45f).toInt()
        val premiumScrim = View(context)
        premiumScrim.background =
            GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.TRANSPARENT,
                    Color.argb(80, 0, 0, 0),
                    Color.argb(160, 0, 0, 0),
                    Color.argb(200, 0, 0, 0),
                ),
            )
        view.addView(premiumScrim, 0, FrameLayout.LayoutParams(MATCH, scrimHeight, Gravity.BOTTOM))
        photoScrim = premiumScrim
        if (paperPhotoSurface) premiumScrim.visibility = View.INVISIBLE
        else if (screensaver.mode == "framed") watchFramedScrim(premiumScrim)
      }
      buildStandaloneWidgets(face)
      // Photo caption is photo metadata, so (like the widgets) it's skipped on a full-bleed clock.
      // It is always built on photo faces: with captions off it carries only the fresh-photo badge.
      captionMetadata = face.caption.enabled
      captureDates = screensaver.photoDate
      buildCaption(face.caption)
    }
    // A running countdown timer is face-independent: it surfaces top-center on every face and
    // self-hides when no timer is active (see [tick]).
    buildTimer()
    gridClass = null
    applyGrid()
  }

  /**
   * Lay the buckets out for the window's [LayoutClass]. LARGE keeps the shipped buckets (40 dp,
   * 80 dp under the bottom row) and is a no-op after the first pass. Compact windows get the Mini
   * grid: its margins, the clock and caption width caps, and upright the timer and now playing
   * move into one top stack above the calendar card.
   */
  private fun applyGrid() {
    val cls = ScreensaverLayout.of(context)
    if (cls == gridClass) return
    gridClass = cls
    val grid = ScreensaverLayout.grid(cls)
    // Now playing joins the upright top stack, after the timer; turned it returns to its corner.
    val card = nowPlayingCard
    if (card != null) {
      val target = bucket(nowPlayingPosition(cls))
      if (card.parent !== target) {
        (card.parent as? ViewGroup)?.removeView(card)
        val index = if (target === timerView?.parent) target.indexOfChild(timerView) + 1 else 0
        target.addView(card, index.coerceIn(0, target.childCount), LinearLayout.LayoutParams(
            if (grid?.topStack == true) MATCH else WRAP, WRAP).apply {
          if (grid?.topStack == true && index > 0) topMargin = dp(grid.stackGapDp)
        })
      }
    }
    buckets.forEach { (pos, col) -> placeBucket(pos, col, cls) }
    val compactMeta = grid != null
    listOfNotNull(dateView, batteryView, weatherView).forEach {
      it.maxLines = if (compactMeta) 1 else Int.MAX_VALUE
      it.ellipsize = if (compactMeta) TextUtils.TruncateAt.END else null
    }
    applyCentreDate(cls)
    metaRowFitted = null
    fitMetaRow()
    timerView?.let { t ->
      if (grid?.topStack == true) {
        t.background = GradientDrawable().apply { cornerRadius = dp(99).toFloat(); setColor(0x8C141210.toInt()) }
        t.setPadding(dp(16), dp(8), dp(16), dp(8))
      } else if (t.background != null) {
        t.background = null
        t.setPadding(0, 0, 0, 0)
      }
    }
    photoScrim?.let { scrim ->
      val h = when {
        grid == null -> (context.resources.displayMetrics.heightPixels * 0.45f).toInt()
        grid.topStack -> dp(COMPACT_SCRIM_DP)
        else -> (context.resources.displayMetrics.heightPixels * 0.42f).toInt()
      }
      val lp = scrim.layoutParams
      if (lp != null && lp.height != h) { lp.height = h; scrim.layoutParams = lp }
    }
    onTopStackChanged?.invoke()
  }

  /**
   * Bold on the Mini: its date is one line at the mock size (58 dp upright, 64 dp turned, scaled
   * with the size setting) that shrinks to the grid's width instead of wrapping or ellipsizing.
   * LARGE (and every other face) keeps the shipped `22 sp x scale` meta text.
   */
  private fun applyCentreDate(cls: LayoutClass) {
    val type = ScreensaverFaceLayout.centreType(cls, ScreensaverFaceLayout.centreKind(face.clock), face.clock.sizeScale)
    val wanted = type?.dateDp?.takeIf { it > 0f }?.let { it * context.resources.displayMetrics.density }
    val date = dateView
    if (wanted == null && centreDatePx != null && date != null) {
      date.textSize = 22f * face.clock.sizeScale / 100f
    }
    centreDatePx = wanted
    if (wanted != null) date?.ellipsize = null
    fitCentreDate()
  }

  /** Re-fit the Bold date to one line; a no-op unless [applyCentreDate] set a compact size. */
  private fun fitCentreDate() {
    val date = dateView ?: return
    val wanted = centreDatePx ?: return
    val grid = ScreensaverLayout.grid(gridClass ?: return) ?: return
    // A 2 dp slack keeps sub-pixel rounding from wrapping the single line.
    val available = context.resources.displayMetrics.widthPixels - 2f * dp(grid.sideDp) - dp(2)
    val measured = TextPaint(date.paint).apply { textSize = wanted }.measureText(date.text?.toString() ?: "")
    date.setTextSize(TypedValue.COMPLEX_UNIT_PX, ScreensaverFaceLayout.fitTextSize(wanted, measured, available))
  }

  /** Where the now-playing card lives: the upright top stack, else its configured corner. */
  private fun nowPlayingPosition(cls: LayoutClass): GridPosition =
      if (ScreensaverLayout.grid(cls)?.topStack == true) GridPosition.TOP_CENTER else face.nowPlaying.position

  private fun placeBucket(pos: GridPosition, col: LinearLayout, cls: LayoutClass) {
    val grid = ScreensaverLayout.grid(cls)
    val column = when (horizontalGravity(pos)) {
      Gravity.END -> ScreensaverLayout.Column.END
      Gravity.CENTER_HORIZONTAL -> ScreensaverLayout.Column.CENTER
      else -> ScreensaverLayout.Column.START
    }
    val bottomRow = pos == GridPosition.BOTTOM_LEFT || pos == GridPosition.BOTTOM_CENTER ||
        pos == GridPosition.BOTTOM_RIGHT
    val topStack = grid?.topStack == true && pos == GridPosition.TOP_CENTER
    val cap = when {
      grid == null || topStack -> null
      // A centred clock (Big / Bold) sizes itself from the mock, not the corner clock's cap.
      pos == face.clock.position && pos != GridPosition.MIDDLE_CENTER -> grid.clockMaxFraction
      pos == face.caption.position -> grid.captionMaxFraction
      else -> null
    }
    val width = context.resources.displayMetrics.widthPixels
    val m = ScreensaverLayout.bucketMargins(cls, column, bottomRow, width, context.resources.displayMetrics.density, cap)
    val lp = (col.layoutParams as? FrameLayout.LayoutParams) ?: return
    if (cls.compactPortrait && pos == GridPosition.MIDDLE_CENTER) m[1] = maxOf(m[1], reservedTop())
    lp.width = if (topStack) MATCH else WRAP
    lp.gravity = if (topStack) Gravity.TOP or Gravity.START else gravityFor(pos)
    lp.setMargins(m[0], m[1], m[2], m[3])
    col.layoutParams = lp
    col.gravity = if (topStack) Gravity.START else horizontalGravity(pos)
  }

  /**
   * The bottom edge (px, in this overlay's parent) of the upright top stack while it shows
   * something, else 0: the calendar card sits under it. Always 0 outside the upright grid.
   */
  fun topStackBottom(): Int {
    if (ScreensaverLayout.grid(gridClass ?: return 0)?.topStack != true) return 0
    val top = buckets[GridPosition.TOP_CENTER] ?: return 0
    val visible = (0 until top.childCount).any { top.getChildAt(it).visibility == View.VISIBLE }
    // The overlay is offset by its (negative) burn-in margin inside the shared root.
    val offset = (view.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin ?: 0
    return if (!visible || top.height <= 0) 0 else top.bottom + offset
  }

  /** Top-center countdown readout, hidden until a timer is running (driven by [tick]). */
  private fun buildTimer() {
    val t = textView(baseSp = 30f, spec = face.clock, light = false)
    t.maxLines = 1
    t.visibility = View.GONE
    bucket(GridPosition.TOP_CENTER).addView(t)
    timerView = t

    // Fullscreen "time's up" alarm with an iOS-style slide-to-stop, shown while ringing.
    // It's intentionally NOT touch-consuming: on a DreamService the host owns the touch stream, so
    // the slide is driven by [handleAlarmTouch] (called from PhotoFrameController.onTouch) instead
    // of child touch listeners, which the dream's root listener would otherwise pre-empt.
    val overlay =
        FrameLayout(context).apply {
          setBackgroundColor(0xF2000000.toInt())
          visibility = View.GONE
        }
    val col =
        LinearLayout(context).apply {
          orientation = LinearLayout.VERTICAL
          gravity = Gravity.CENTER_HORIZONTAL
        }
    col.addView(
        TextView(context).apply {
          text = "⏰  Timer"
          setTextColor(0xFFDDDDDD.toInt())
          textSize = 20f
          gravity = Gravity.CENTER
        })
    col.addView(
        TextView(context).apply {
          text = "Time's up"
          setTextColor(Color.WHITE)
          textSize = 48f
          typeface = Typeface.DEFAULT_BOLD
          gravity = Gravity.CENTER
          setPadding(0, dp(10), 0, 0)
        })
    overlay.addView(
        col,
        FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(120) })

    // Slide-to-stop pill: a draggable thumb you slide to the right end to silence (iOS-style).
    val trackW = dp(520)
    val trackH = dp(72)
    val thumbSize = dp(64)
    val inset = dp(4)
    val maxX = (trackW - thumbSize - inset * 2).toFloat()
    val track =
        FrameLayout(context).apply {
          background =
              GradientDrawable().apply {
                cornerRadius = trackH / 2f
                setColor(0x33FFFFFF)
              }
        }
    val slideText =
        TextView(context).apply {
          text = "slide to stop"
          setTextColor(0xFFCFCFCF.toInt())
          textSize = 18f
          gravity = Gravity.CENTER
        }
    track.addView(slideText, FrameLayout.LayoutParams(MATCH, MATCH))
    val thumb =
        TextView(context).apply {
          text = "■"
          setTextColor(0xFF111111.toInt())
          textSize = 18f
          gravity = Gravity.CENTER
          background =
              GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.WHITE)
              }
        }
    track.addView(
        thumb,
        FrameLayout.LayoutParams(thumbSize, thumbSize, Gravity.START or Gravity.CENTER_VERTICAL).apply {
          marginStart = inset
        })
    overlay.addView(
        track,
        FrameLayout.LayoutParams(trackW, trackH, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
          bottomMargin = dp(80)
        })
    view.addView(overlay, FrameLayout.LayoutParams(MATCH, MATCH))
    timerAlarmOverlay = overlay
    timerThumb = thumb
    timerSlideText = slideText
    alarmMaxX = maxX
  }

  /**
   * Drives the screensaver slide-to-stop from the host's touch stream (the dream/preview forwards
   * every event to [PhotoFrameController.onTouch], which calls this first). Returns true while the
   * alarm is showing so the host doesn't also treat the gesture as a tap-to-exit / swipe-photo.
   * Forgiving by design: a horizontal drag anywhere moves the thumb, and sliding ~80% silences it.
   */
  fun handleAlarmTouch(ev: MotionEvent): Boolean {
    if (!work.isActive) return false
    val overlay = timerAlarmOverlay ?: return false
    if (overlay.visibility != View.VISIBLE) return false
    val thumb = timerThumb ?: return true
    when (ev.actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        alarmTouchDownX = ev.rawX
        alarmThumbStart = thumb.translationX
      }
      MotionEvent.ACTION_MOVE -> {
        val x = (alarmThumbStart + (ev.rawX - alarmTouchDownX)).coerceIn(0f, alarmMaxX)
        thumb.translationX = x
        timerSlideText?.alpha = 1f - (if (alarmMaxX > 0f) x / alarmMaxX else 0f)
      }
      MotionEvent.ACTION_UP,
      MotionEvent.ACTION_CANCEL -> {
        if (alarmMaxX > 0f && thumb.translationX >= alarmMaxX * 0.8f) {
          TimerAlarm.stop(context)
          overlay.visibility = View.GONE
          thumb.translationX = 0f
          timerSlideText?.alpha = 1f
        } else {
          thumb.animate().translationX(0f).setDuration(160).start()
          timerSlideText?.alpha = 1f
        }
      }
    }
    return true
  }

  /**
   * The clock and any small meta fields (date / battery / weather) that share its grid
   * position: the time on top, then a single horizontal "date • battery • weather" row,
   * reproducing the original overlay. Each optional field owns the divider that precedes it,
   * so a dot never orphans when its field is hidden (e.g. a battery-less Portal).
   */
  private fun buildClockCluster(clock: ClockSpec) {
    val made = makeClockFace(context, clock, assets)
    clockFace = made
    made.setHostActive(work.hostActive)
    made.update(Date(), blinkOn)

    // A full-bleed clock (WebView) is its own full-screen layer that positions itself; it sits
    // below the native widgets and owns no grid bucket. The meta row is skipped for it (the
    // HTML clock owns the clock area; date/battery/weather handling moves into the face later).
    if (made.fullBleed) {
      view.addView(made.view, FrameLayout.LayoutParams(MATCH, MATCH))
      return
    }

    val col = bucket(clock.position)
    paperForegrounds[made.view] = FaceStyle.colorWithOpacity(clock.color, clock.opacity)
    // Canvas clocks measure their chosen size within this grid bucket's available space.
    col.addView(
        made.view,
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))

    // Inner row: date + divider + weather grouped together, centered under the clock
    val row = LinearLayout(context)
    row.gravity = Gravity.CENTER_VERTICAL
    row.clipChildren = false

    if (clock.showDate) {
      dateView = textView(baseSp = 22f, spec = clock, light = false).also { row.addView(it) }
    }
    if (face.battery.enabled && face.battery.position == clock.position) {
      batteryDivider = divider().also { row.addView(it) }
      batteryView = textView(baseSp = 22f, spec = clock, light = false).also { row.addView(it) }
    }
    if (!largeWeather && face.weather.enabled && face.weather.position == clock.position) {
      weatherDivider = divider().also { row.addView(it) }
      weatherView = textView(baseSp = 22f, spec = clock, light = false).also { row.addView(it) }
    }
    val largeWeatherHere = largeWeather && face.weather.enabled && face.weather.position == clock.position
    // The large weather can be wider than the clock: the lines then share the clock's edge, not a centre it isn't on.
    val side = horizontalGravity(clock.position)
    if (row.childCount > 0) {
      val wrapper = LinearLayout(context)
      wrapper.gravity = if (largeWeatherHere) side else Gravity.CENTER_HORIZONTAL
      paperForegrounds[wrapper] = FaceStyle.colorWithOpacity(clock.color, clock.opacity)
      wrapper.addView(row, LinearLayout.LayoutParams(WRAP, LinearLayout.LayoutParams.WRAP_CONTENT))
      val texts = (0 until row.childCount).mapNotNull { row.getChildAt(it) as? TextView }
      val wraps = !largeWeatherHere && ClockMetaRow.wrapsUnderClock(ScreensaverLayout.of(context), clock, texts.size)
      if (!wraps) {
        metaRow = texts.map { it to it.textSize }
        // The line may be as wide as the clock, which is known once it is laid out.
        made.view.addOnLayoutChangeListener { _, l, _, r, _, ol, _, orr, _ ->
          if (r - l != orr - ol) ui.post { if (!work.isStopped) fitMetaRow() }
        }
      }
      // A line narrower than the clock is centred under it; a wider one makes the column wider.
      col.addView(wrapper, clusterLine(ownWidth = !wraps, centred = !largeWeatherHere))
    }
    if (largeWeatherHere) {
      col.addView(buildLargeWeather(side or Gravity.CENTER_VERTICAL), clusterLine(ownWidth = true, centred = false))
    }
  }

  /**
   * A line under the clock. A MATCH_PARENT line in this wrapping column gets the clock's width and is cut off there, so
   * one that may be wider than the clock ([ownWidth]) has to bring its own. [centred]: in the column, not on its edge.
   */
  private fun clusterLine(ownWidth: Boolean, centred: Boolean): LinearLayout.LayoutParams =
      LinearLayout.LayoutParams(if (ownWidth) WRAP else MATCH, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        if (centred) gravity = Gravity.CENTER_HORIZONTAL
      }

  /** The line under the clock keeps its size while the screen has room for it, else its texts shrink together. */
  private fun fitMetaRow() {
    val row = metaRow ?: return
    val screen = context.resources.displayMetrics
    val cls = gridClass ?: return
    val shown = row.filter { it.first.visibility == View.VISIBLE }
    val clockPx = clockFace?.view?.measuredWidth ?: 0
    val key = listOf(shown.map { it.first.text?.toString() }, screen.widthPixels, cls, clockPx)
    if (key == metaRowFitted) return
    metaRowFitted = key
    val sizes = shown.map { (view, px) -> view to (if (view === dateView) centreDatePx ?: px else px) }
    val widths = sizes.map { (view, px) ->
      TextPaint(view.paint).apply { textSize = px }.measureText(view.text?.toString().orEmpty())
    }
    val share = ClockMetaRow.share(widths,
        ClockMetaRow.availablePx(cls, face.clock.position, screen.widthPixels, screen.density, clockPx))
    sizes.forEach { (view, px) -> view.setTextSize(TypedValue.COMPLEX_UNIT_PX, px * share) }
  }

  /** [weatherView]'s wanted size in px, and the texts and screen it was last fitted for. */
  private var largeWeatherPx = 0f
  private var largeWeatherFitted: Any? = null

  /** Unusually long texts shrink together until the line fits beside its neighbours. No work while nothing changed. */
  private fun fitLargeWeather() {
    val now = weatherView ?: return
    val range = weatherRangeView ?: return
    val screen = context.resources.displayMetrics
    val key = listOf(now.text?.toString(), range.text?.toString(), screen.widthPixels, gridClass)
    if (key == largeWeatherFitted) return
    largeWeatherFitted = key
    fun width(view: TextView, px: Float) =
        TextPaint(view.paint).apply { textSize = px }.measureText(view.text?.toString().orEmpty())
    val rangePx = largeWeatherPx * LargeWeather.RANGE_SHARE
    val share = LargeWeather.fit(width(now, largeWeatherPx), width(range, rangePx), dp(LargeWeather.GAP_DP).toFloat(),
        LargeWeather.availablePx(ScreensaverLayout.of(context), screen.widthPixels, screen.density))
    now.setTextSize(TypedValue.COMPLEX_UNIT_PX, largeWeatherPx * share)
    range.setTextSize(TypedValue.COMPLEX_UNIT_PX, rangePx * share)
  }

  /** The temperature now, larger, and today's high and low on the same line. Both follow the clock's own style. */
  private fun buildLargeWeather(gravity: Int): LinearLayout {
    val screen = context.resources.displayMetrics
    // [textView] applies the face's own scale; the size below already has it.
    val size = LargeWeather.textSp(minOf(screen.widthPixels, screen.heightPixels) / screen.density,
        face.clock.sizeScale) * 100f / maxOf(1, face.clock.sizeScale)
    val line = LinearLayout(context)
    line.gravity = gravity
    line.clipChildren = false
    paperForegrounds[line] = FaceStyle.colorWithOpacity(face.clock.color, face.clock.opacity)
    weatherView = textView(baseSp = size, spec = face.clock).also { it.maxLines = 1; line.addView(it) }
    weatherRangeView = textView(baseSp = size * LargeWeather.RANGE_SHARE, spec = face.clock, light = false).also {
      it.maxLines = 1
      it.visibility = View.GONE
      line.addView(it, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(LargeWeather.GAP_DP) })
    }
    largeWeatherPx = weatherView?.textSize ?: 0f
    largeWeatherFitted = null
    return line
  }

  /** Weather / battery that aren't co-located with the clock get their own line in their bucket. */
  private fun buildStandaloneWidgets(face: Face) {
    if (face.battery.enabled && face.battery.position != face.clock.position) {
      batteryView =
          textView(baseSp = 22f, spec = face.clock, light = false).also {
            bucket(face.battery.position).addView(it)
          }
    }
    if (largeWeather && face.weather.enabled && face.weather.position != face.clock.position) {
      bucket(face.weather.position).addView(buildLargeWeather(Gravity.CENTER_VERTICAL))
    } else if (face.weather.enabled && face.weather.position != face.clock.position) {
      weatherView =
          textView(baseSp = 22f, spec = face.clock, light = false).also {
            bucket(face.weather.position).addView(it)
          }
    }
  }

  /**
   * Now-playing card (art, title, artist, progress line), hidden until something is playing.
   * Walk-up transport controls are part of the same card; see [handleMusicCardTouch].
   */
  private fun buildNowPlaying(spec: NowPlayingSpec) {
    val card = AmbientMusicCardView(context, spec.sizeScale, spec.showArt)
    // Explicit WRAP width: a vertical LinearLayout (the bucket) otherwise hands children
    // MATCH_PARENT by default, which would squeeze the card to a narrower cell-mate's width
    // (e.g. the photo caption now sharing this cell) and truncate the track title.
    // Built in its corner; [applyGrid] moves it into the upright Mini's top stack.
    bucket(spec.position).addView(card.root, LinearLayout.LayoutParams(WRAP, WRAP))
    musicCard = AmbientMusicCardController(card, ui, elapsedRealtime, { work.isActive },
        ::clearNowPlayingArtwork)
    nowPlayingCard = card.root
    npArt = card.art
  }

  /** Reflect the latest now-playing state (main thread). */
  private fun updateNowPlaying(s: NowPlayingState?) {
    val token = work.token() ?: return
    val card = nowPlayingCard ?: return
    // The controller decides presentation (and releases artwork when it hides the card).
    val shown = musicCard?.update(s) ?: (s?.active == true).also { active ->
      card.visibility = if (active) View.VISIBLE else View.GONE
      if (!active) clearNowPlayingArtwork()
    }
    if (shown && s != null) loadNowPlayingArtwork(s, token)
  }

  /**
   * Walk-up music controls from the host's touch stream (called by [PhotoFrameController.onTouch]
   * after the timer alarm). True when the tap belonged to the card.
   */
  fun handleMusicCardTouch(ev: MotionEvent): Boolean = musicCard?.handleTouch(ev) ?: false

  private fun loadNowPlayingArtwork(s: NowPlayingState, token: Long) {
    val art = npArt ?: return
    val bitmap = s.artBitmap
    if (bitmap != null) {
      if (bitmap !== lastArtBitmap) {
        cancelArtRequest()
        lastArtBitmap = bitmap
        lastArtUrl = null
        art.visibility = View.VISIBLE
        art.setImageBitmap(bitmap)
      }
    } else if (s.artUrl != lastArtUrl || lastArtBitmap != null) {
      cancelArtRequest()
      lastArtBitmap = null
      lastArtUrl = s.artUrl
      art.setImageBitmap(null)
      val want = s.artUrl
      art.visibility = if (want.isNotBlank()) View.VISIBLE else View.GONE
      if (want.isNotBlank()) {
        val requestId = artRequestId
        artRequest = io.submit {
          if (!work.isCurrent(token) || Thread.currentThread().isInterrupted) return@submit
          val bmp = MediaArt.resolveUri(context, want)
          if (!work.isCurrent(token) || Thread.currentThread().isInterrupted) return@submit
          ui.post {
            if (work.isCurrent(token) && artRequestId == requestId && lastArtUrl == want) {
              artRequest = null
              art.setImageBitmap(bmp)
            }
          }
        }
      }
    }
  }

  private fun cancelArtRequest() {
    artRequestId++
    artRequest?.cancel(true)
    artRequest = null
  }

  /** ImageView holds its drawable even when hidden. Shared session/cache bitmaps are borrowed. */
  private fun clearNowPlayingArtwork() {
    cancelArtRequest()
    npArt?.setImageDrawable(null)
    npArt?.visibility = View.GONE
    lastArtUrl = null
    lastArtBitmap = null
  }

  /**
   * The photo caption ("place" bold over a lighter "date") as a grid element, so it stacks with
   * whatever else lands in the same cell (notably the now-playing card — both default to
   * bottom-right) instead of overlapping it. Hidden until [setCaption] gets real metadata.
   */
  private fun buildCaption(spec: CaptionSpec) {
    val align = horizontalGravity(spec.position)
    val col = LinearLayout(context)
    col.orientation = LinearLayout.VERTICAL
    col.gravity = align
    col.visibility = View.GONE
    // "On this day" memory badge — warm amber, above the place/date lines. Only shows for a
    // photo taken on today's month+day in a prior year (PhotoCaption.memoryYears).
    val screen = context.resources.displayMetrics
    val dateSp = if (!captureDates) 14f
        else PhotoCaptureDate.textSp(minOf(screen.widthPixels, screen.heightPixels) / screen.density)
    // The badge keeps its step above the date (15 to 14) when "Photo date" sizes both for the screen.
    val memory = text(if (captureDates) dateSp * 15f / 14f else 15f, 0xFFFFD66E.toInt(), false)
    memory.typeface = Typeface.DEFAULT_BOLD
    memory.letterSpacing = 0.04f
    memory.maxLines = 1
    memory.gravity = align
    memory.visibility = View.GONE
    val place = text(19f, Color.WHITE, false)
    place.typeface = Typeface.DEFAULT_BOLD
    place.maxLines = 1
    place.ellipsize = TextUtils.TruncateAt.END
    place.gravity = align
    val date = text(dateSp, if (captureDates) CAPTURE_DATE_COLOR else 0xCCFFFFFF.toInt(), true)
    date.maxLines = 1
    date.gravity = align
    col.addView(memory, LinearLayout.LayoutParams(WRAP, WRAP))
    col.addView(place, LinearLayout.LayoutParams(WRAP, WRAP))
    col.addView(date, LinearLayout.LayoutParams(WRAP, WRAP))
    // Top margin gives breathing room from whatever sits above in the same cell (the now-playing
    // card). A GONE sibling contributes no space, so a lone caption isn't pushed off the bottom.
    bucket(spec.position)
        .addView(col, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(18) })
    captionPanel = col
    captionMemory = memory
    captionPlace = place
    captionDate = date
  }

  /**
   * Push the latest photo caption (main thread). A blank/absent place AND date hides it; otherwise
   * each line shows only when it has content. [memory] is the "N years ago today" badge — shown
   * above the place when non-null. No-op when the caption isn't built (disabled, or a full-bleed
   * face).
   */
  fun setCaption(place: String?, date: String?, memory: String? = null, fresh: String? = null) {
    showCaption(CaptionLines.resolve(captionMetadata, place, date, memory, fresh))
    notePhotoDate()
  }

  /**
   * "Photo date": the capture [day], whatever the face's caption setting; null shows none. The [place] keeps following
   * that setting, and so does the "years ago today" [memory] above it. Main thread.
   */
  fun setPhotoDate(day: String?, fresh: String? = null, place: String? = null, memory: String? = null) {
    val lines = CaptionLines.resolve(captionMetadata, place, null, memory, fresh, capture = day)
    val date = captionDate
    showCaption(if (lines?.badge == null || date == null) lines
        else CaptionLines.fitted(lines, date.paint.measureText(lines.date.orEmpty()), captionWidthPx()))
    // The place follows in a second call for the same photo.
    if (place == null) notePhotoDate()
  }

  /** The width the caption's corner leaves for a line. */
  private fun captionWidthPx(): Float {
    val screen = context.resources.displayMetrics
    val grid = ScreensaverLayout.grid(ScreensaverLayout.of(context))
    return if (grid == null) screen.widthPixels - 2f * dp(40) else screen.widthPixels * grid.captionMaxFraction
  }

  private fun showCaption(lines: CaptionLines.Lines?) {
    if (work.isStopped) return
    val col = captionPanel ?: return
    if (lines == null) {
      col.visibility = View.GONE
      return
    }
    val p = lines.place
    val d = lines.date
    val m = lines.badge
    captionMemory?.apply {
      visibility = if (m == null) View.GONE else View.VISIBLE
      text = m ?: ""
    }
    captionPlace?.apply {
      visibility = if (p == null) View.GONE else View.VISIBLE
      text = p ?: ""
    }
    captionDate?.apply {
      visibility = if (d == null) View.GONE else View.VISIBLE
      text = d ?: ""
    }
    col.visibility = View.VISIBLE
  }

  /** Takes the place off the caption on screen; the caption goes with it when nothing else is in it. Main thread. */
  fun hideCaptionPlace() {
    captionPlace?.apply { visibility = View.GONE; text = "" }
    if (listOf(captionMemory, captionDate).none { it?.visibility == View.VISIBLE }) captionPanel?.visibility = View.GONE
  }

  /** Metadata has plain text; unchanged content does not need another layout/invalidation. */
  private fun TextView.setMetadataText(value: String) {
    if (text?.toString() == value) return
    text = value
    if (this === dateView) fitCentreDate()
  }

  // --- periodic loops ---------------------------------------------------------
  /** All that the date, battery and weather lines are made of. While it is the same they need no look. */
  private data class MetaInputs(
      val minute: Long, val zone: TimeZone, val locale: Locale, val face: Face, val battery: Pair<Int, Boolean>?,
      val weather: String, val today: Weather.Today?, val grid: LayoutClass?, val widthPx: Int,
  )
  private var shownMeta: MetaInputs? = null

  private var timer = TimerStore.State()
  /** [PhotoTimerNames], read with [timer]. */
  private var timerNames = false
  private val timerFit = PhotoTimerFit()
  private var timerMinute = Long.MIN_VALUE
  /** The kitchen timer was changed since [timer] was read; set from any thread. */
  @Volatile private var timerStale = true
  private val timerChanged: () -> Unit = { timerStale = true }

  private val tick =
      object : Runnable {
        override fun run() {
          if (!work.isActive) return
          val now = Date()
          blinkOn = !blinkOn
          clockFace?.update(now, blinkOn)
          val minute = Math.floorDiv(now.time, 60_000L)
          val inputs = MetaInputs(minute, TimeZone.getDefault(), Locale.getDefault(), face,
              if (batteryView != null) batteryInfo() else null, weatherText, weatherToday, gridClass,
              if (weatherRangeView != null || metaRow != null) context.resources.displayMetrics.widthPixels else 0)
          if (inputs != shownMeta) {
            shownMeta = inputs
            showMeta(inputs, now)
          }
          showTimer(now, minute)
          // Burn-in: drift the whole overlay a few px so no pixel stays lit in place. Skipped
          // (overlay held still) when the user turns the pixel-shift off.
          AntiBurnIn.overlayShift(view.visibility == View.VISIBLE, antiBurnInOn, now.time,
              burnInMaxPx.toFloat())?.let { drift ->
            view.translationX = drift.x
            view.translationY = drift.y
          }
          ui.postDelayed(this, 1_000L)
        }
      }

  private fun showMeta(inputs: MetaInputs, now: Date) {
    if (face.clock.showDate)
        dateView?.setMetadataText(face.clock.dateFormat.format(now))
    inputs.battery?.let { (pct, charging) ->
      val hasBattery = pct >= 0
      batteryView?.setMetadataText(if (hasBattery) (if (charging) "$pct% ⚡" else "$pct%") else "")
      batteryView?.visibility = if (hasBattery) View.VISIBLE else View.GONE
      batteryDivider?.visibility = if (hasBattery) View.VISIBLE else View.GONE
    }
    val hasWeather = weatherText.isNotBlank()
    weatherView?.setMetadataText(weatherText)
    weatherView?.visibility = if (hasWeather) View.VISIBLE else View.GONE
    weatherDivider?.visibility = if (hasWeather) View.VISIBLE else View.GONE
    fitMetaRow()
    weatherRangeView?.let { view ->
      val range = LargeWeather.range(weatherToday, now.time)
      view.setMetadataText(range.orEmpty())
      view.visibility = if (hasWeather && range != null) View.VISIBLE else View.GONE
      fitLargeWeather()
    }
  }

  /**
   * Shared countdown timer ([PhotoTimerLine]): show "M:SS" or "H:MM:SS" while running, the alarm banner while
   * ringing. A household timer ([SharedTimers]) counts down here too; its "Timer done" card is an overlay. The stored
   * timer is read when it was changed, and once a minute in case that went unheard.
   */
  private fun showTimer(now: Date, minute: Long) {
    if (timerStale || minute != timerMinute) {
      timerStale = false // First: a change during the read is read again.
      timerMinute = minute
      timer = TimerStore.load(context)
      timerNames = PhotoTimerNames.load(context)
    }
    val line = PhotoTimerLine.of(timer, SharedTimers.timers.value, now.time, timerNames,
        guests = timerNames && GuestMode.isOn(now.time))
    if (line != null) {
      timerView?.let { it.setMetadataText(timerText(it, line)) }
      timerView?.visibility = View.VISIBLE
    } else {
      timerView?.visibility = View.GONE
    }
    if (timer.ringing) {
      if (timerAlarmOverlay?.visibility != View.VISIBLE) {
        timerThumb?.translationX = 0f
        timerSlideText?.alpha = 1f
      }
      timerAlarmOverlay?.visibility = View.VISIBLE
    } else {
      timerAlarmOverlay?.visibility = View.GONE
    }
  }

  /**
   * "⏱ 8:12", or "⏱ Pasta 8:12 · 1 more" in the upright stack's width or the middle of the top edge. No name beside a
   * clock in a top corner: that may reach into the middle.
   */
  private fun timerText(view: TextView, line: PhotoTimerLine): String {
    val clockAt = face.clock.position
    if (line.name == null || clockAt == GridPosition.TOP_LEFT || clockAt == GridPosition.TOP_RIGHT) return TIMER_MARK + line.rest
    val screen = context.resources.displayMetrics.widthPixels
    val grid = gridClass?.let(ScreensaverLayout::grid)
    val width = if (grid?.topStack == true) screen - 2 * dp(grid.sideDp) - view.paddingLeft - view.paddingRight
        else (screen * TIMER_MAX_FRACTION).toInt()
    val room = width - view.paint.measureText(TIMER_MARK)
    return TIMER_MARK + timerFit.text(line, unnamed = "", widthPx = room, textPx = view.textSize) { view.paint.measureText(it) }
  }

  private val refreshWeather: Runnable = Runnable { askWeather() }

  private val frameWeather: FrameWeather = FrameWeather(weatherRefreshMs, elapsedRealtime, refreshWeather,
      post = { task, delay -> ui.postDelayed(task, delay) }, remove = { ui.removeCallbacks(it) },
      read = ::readWeather, show = ::showWeather)

  private fun askWeather() {
    // Omitted weather has no consumer; do not admit IO or its periodic callback.
    if (!work.isActive || weatherView == null) return
    val place = Weather.placeRevision
    if (place != weatherPlace) {
      // Another city's weather, shown or on its way: drop it rather than show it until the next answer.
      weatherPlace = place
      weatherRequest?.cancel(true)
      weatherRequest = null
      frameWeather.forget()
    }
    frameWeather.ask()
  }

  /** The next tick writes it. */
  private fun showWeather(reading: FrameWeather.Reading?) {
    weatherText = reading?.text.orEmpty()
    weatherToday = reading?.today
  }

  private fun readWeather(answered: (FrameWeather.Answer) -> Unit) {
    val token = work.token() ?: return
    val place = weatherPlace
    weatherRequest = io.submit {
      if (!work.isCurrent(token) || Thread.currentThread().isInterrupted) return@submit
      val answer = FrameWeather.answer(context, elapsedRealtime) {
        if (largeWeather) FrameWeather.Reading.of(todayFetch(context)) else FrameWeather.Reading.of(weatherFetch(context))
      }
      if (!work.isCurrent(token) || Thread.currentThread().isInterrupted) return@submit
      ui.post {
        if (work.isCurrent(token) && place == Weather.placeRevision) {
          weatherRequest = null
          answered(answer)
        }
      }
    }
  }

  // --- styling ----------------------------------------------------------------
  /** A styled text view (meta row) honouring the clock spec's font / colour / shadow / size. */
  private fun textView(baseSp: Float, spec: ClockSpec, light: Boolean = true): TextView {
    val t = TextView(context)
    t.textSize = baseSp * spec.sizeScale / 100f
    t.setTextColor(FaceStyle.colorWithOpacity(spec.color, spec.opacity))
    t.typeface = FaceStyle.typeface(assets, spec, light)
    FaceStyle.applyShadow(t, spec.shadow, spec.color)
    return t
  }

  /** Plain styled text (now-playing), matching the original helper. */
  private fun text(sizeSp: Float, color: Int, lightFont: Boolean): TextView {
    val t = TextView(context)
    t.textSize = sizeSp
    t.setTextColor(color)
    if (lightFont) t.typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
    t.setShadowLayer(8f, 0f, 2f, 0x99000000.toInt())
    return t
  }

  private fun divider(): TextView {
    val v = TextView(context)
    v.text = "   •   "
    v.textSize = 22f
    val light = paperPhotoSurface &&
        PaperWidgetContrast.backing(FaceStyle.colorWithOpacity(face.clock.color, face.clock.opacity)) ==
            PaperWidgetContrast.LIGHT
    v.setTextColor(if (light) 0x88343A30.toInt() else 0x88FFFFFF.toInt())
    return v
  }

  // --- grid -------------------------------------------------------------------
  /** Get (or create) the vertical stack for a grid position, placed with the right gravity. */
  private fun bucket(pos: GridPosition): LinearLayout =
      buckets.getOrPut(pos) {
        val col = LinearLayout(context)
        col.orientation = LinearLayout.VERTICAL
        col.gravity = horizontalGravity(pos)
        col.clipChildren = false // shadows on the clock / meta text may overflow this column
        col.clipToPadding = false
        applyPhotoBucketBacking(col)
        val lp = FrameLayout.LayoutParams(WRAP, WRAP, gravityFor(pos))
        val bottomInset = when (pos) {
            GridPosition.BOTTOM_LEFT, GridPosition.BOTTOM_CENTER, GridPosition.BOTTOM_RIGHT -> dp(80)
            else -> dp(40)
        }
        lp.setMargins(dp(40), dp(40), dp(40), bottomInset)
        view.addView(col, lp)
        if (pos == GridPosition.TOP_CENTER) {
          col.addOnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob ->
            if (t != ot || b != ob) onTopStackChanged?.invoke()
          }
        }
        // Buckets made after the first grid pass (rare) still get the compact grid.
        gridClass?.let { if (it != LayoutClass.LARGE) placeBucket(pos, col, it) }
        col
      }

  private fun gravityFor(pos: GridPosition): Int =
      when (pos) {
        GridPosition.TOP_LEFT -> Gravity.TOP or Gravity.START
        GridPosition.TOP_CENTER -> Gravity.TOP or Gravity.CENTER_HORIZONTAL
        GridPosition.TOP_RIGHT -> Gravity.TOP or Gravity.END
        GridPosition.MIDDLE_LEFT -> Gravity.CENTER_VERTICAL or Gravity.START
        GridPosition.MIDDLE_CENTER -> Gravity.CENTER
        GridPosition.MIDDLE_RIGHT -> Gravity.CENTER_VERTICAL or Gravity.END
        GridPosition.BOTTOM_LEFT -> Gravity.BOTTOM or Gravity.START
        GridPosition.BOTTOM_CENTER -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        GridPosition.BOTTOM_RIGHT -> Gravity.BOTTOM or Gravity.END
      }

  private fun horizontalGravity(pos: GridPosition): Int =
      when (pos) {
        GridPosition.TOP_RIGHT,
        GridPosition.MIDDLE_RIGHT,
        GridPosition.BOTTOM_RIGHT -> Gravity.END
        GridPosition.TOP_CENTER,
        GridPosition.MIDDLE_CENTER,
        GridPosition.BOTTOM_CENTER -> Gravity.CENTER_HORIZONTAL
        else -> Gravity.START
      }

  // --- data -------------------------------------------------------------------
  /** Battery percent (-1 = no battery / mains-only Portal) and whether it's charging. */
  private fun batteryInfo(): Pair<Int, Boolean> {
    if (!work.isActive) return -1 to false
    if (batteryReceiver == null) {
      // The tick and receiver callbacks run on Main. A retained hidden renderer owns no listener.
      val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
          if (batteryReceiver === this && work.isActive &&
              intent?.action == Intent.ACTION_BATTERY_CHANGED) {
            batteryStatus = readBatteryStatus(intent)
          }
        }
      }
      batteryReceiver = receiver
      try {
        batteryStatus = readBatteryStatus(
            context.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED)))
      } catch (error: RuntimeException) {
        batteryReceiver = null
        batteryStatus = -1 to false
        throw error
      }
    }
    return batteryStatus
  }

  private fun readBatteryStatus(i: Intent?): Pair<Int, Boolean> {
    if (i == null || !i.getBooleanExtra(BatteryManager.EXTRA_PRESENT, false)) return -1 to false
    val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
    val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
    val charging =
        status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
    val pct = if (level >= 0 && scale > 0) level * 100 / scale else -1
    return pct to charging
  }

  private val MATCH = FrameLayout.LayoutParams.MATCH_PARENT
  private val WRAP = FrameLayout.LayoutParams.WRAP_CONTENT
  /** Quieter than the clock, and still clear over a light photo with the caption's shadow and the scrim. */
  private val CAPTURE_DATE_COLOR = 0xE6FFFFFF.toInt()
  private val TIMER_MARK = "⏱ "
  /** The widest a named timer gets between the top corners. */
  private val TIMER_MAX_FRACTION = .4f
  /** The upright Mini's bottom scrim height (mock 420 dp). */
  private val COMPACT_SCRIM_DP = 420
  private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()
}
