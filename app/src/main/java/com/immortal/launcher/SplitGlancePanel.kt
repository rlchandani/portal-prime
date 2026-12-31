/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Split glance (StandBy-style) information panel: the Hearthpane wordmark in the photo's accent,
 * large light numerals, a serif date, then weather and the next event. It sits beside the photo
 * card (below it in portrait) and redraws only at the minute, when the weather or agenda
 * changes, or when the accent cross-fades with a new photo. While a timer counts down, its line
 * under the date changes each second ([PhotoTimerWatch]).
 */
internal class SplitGlancePanel(
    private val context: Context,
    /** Something of the host's own is in front of the whole panel. Only [drawn] asks. */
    private val covered: () -> Boolean = { false },
) {
  private val density = context.resources.displayMetrics.density
  /**
   * Type scale from the panel's short side (0.72 on a Portal Mini), times the mock unit on a
   * Portal+ ([HearthMockUnit]: 1.33, so the clock is the approved 234.7 dp, not 176 dp).
   */
  private var scale = scaleFor(ScreensaverLayout.of(context))
  /** The window class the type was last applied for; see [applyLayoutClass]. */
  private var typeClass: LayoutClass? = null

  /** Compact windows: 1 mock unit = 1 dp (the Mini no longer shrinks to 0.72x). Else as shipped. */
  private fun scaleFor(cls: LayoutClass): Float {
    val m = context.resources.displayMetrics
    return ScreensaverLayout.faceScale(cls, m.widthPixels, m.heightPixels, density)
  }
  /** What this panel really draws, for the fleet; null while stopped. */
  private var drawn: FeatureEvidence.Screen? = null
  /** False while something covers the frame, such as a dream over Home, whose window stays visible. */
  private var hostActive = true
  val view: LinearLayout = object : LinearLayout(context) {
    override fun onWindowVisibilityChanged(visibility: Int) {
      super.onWindowVisibilityChanged(visibility)
      if (visibility == View.VISIBLE && hostActive) drawn?.resume() else drawn?.leave()
    }

    /** Also when a parent or, for the night photo, the panel itself is hidden. */
    override fun onVisibilityAggregated(isVisible: Boolean) {
      super.onVisibilityAggregated(isVisible)
      setOnScreen(isVisible)
    }
  }.apply {
    orientation = LinearLayout.VERTICAL
    gravity = Gravity.CENTER_VERTICAL or Gravity.START
    visibility = View.GONE
  }
  private val ui = Handler(Looper.getMainLooper())
  private val wordmark = LinearLayout(context).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
  }
  private val ember = EmberMark(context)
  private val brand = text(13f, 600, tracking = .18f)
  private val clock = text(176f, 200, tracking = -.045f)
  private val date = serif(34f)
  /** "Timer 8:12" under the date, or "Pasta 8:12 · 1 more" ([PhotoTimerNames]); gone while nothing counts down. */
  private val timerLine = text(TIMER_DP, 500).apply { visibility = View.GONE }
  private val rule = View(context).apply { setBackgroundColor(0x24FFFFFF) }
  private val facts = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
  private val weatherColumn = column()
  private val weatherRow = LinearLayout(context).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
  }
  private val glyph = HearthWeatherGlyph(context)
  private val temperature = text(30f, 300)
  /** Today's high and low, only with "Larger weather" on. */
  private val weatherRange = text(17f, 400).apply { visibility = View.GONE }
  private val nextColumn = column()
  private val nextTitle = text(24f, 500).apply { ellipsize = TextUtils.TruncateAt.END }
  private val nextTime = text(17f, 400).apply { ellipsize = TextUtils.TruncateAt.END }
  private var accent = HearthReadability.EMBER
  private var accentFade: ValueAnimator? = null
  /** 0 = day ink, 1 = the dark room's warm, dimmed ink (mock night veil); see [setNight]. */
  private var nightMix = 0f
  private var nightFade: ValueAnimator? = null
  /** The small WEATHER / NEXT labels (filled while the views are built, so declared before them). */
  private val faintLabels = mutableListOf<TextView>()
  private var running = false
  /** Whether the panel and all around it are visible. */
  private var onScreen = false
  private val timers = PhotoTimerWatch(post = { task, delay -> ui.postDelayed(task, delay) },
      remove = { ui.removeCallbacks(it) }, stored = { TimerStore.load(context) }, show = { showTimer(it) },
      storedNames = { PhotoTimerNames.load(context) })
  private val timerFit = PhotoTimerFit()
  private var shownTime = ""
  private var orbitOn = true

  init {
    brand.text = Brand.NAME.uppercase(Locale.getDefault())
    wordmark.addView(ember, LinearLayout.LayoutParams(dp(10f), dp(12f)).apply { marginEnd = dp(10f) })
    wordmark.addView(brand)
    view.addView(wordmark)
    view.addView(clock, params(top = 14f))
    view.addView(date, params(top = 8f))
    // As wide as the panel, so a new second draws this line again and lays nothing out.
    view.addView(timerLine, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(TIMER_TOP_DP) })
    view.addView(rule, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, maxOf(1, density.toInt()))
        .apply { topMargin = dp(30f); bottomMargin = dp(22f) })
    weatherColumn.addView(label("WEATHER"))
    weatherRow.addView(glyph, LinearLayout.LayoutParams(dp(30f), dp(30f)).apply { marginEnd = dp(8f) })
    weatherRow.addView(temperature)
    weatherColumn.addView(weatherRow, params(top = 6f))
    weatherColumn.addView(weatherRange)
    nextColumn.addView(label("NEXT"))
    nextColumn.addView(nextTitle, params(top = 6f))
    nextColumn.addView(nextTime)
    facts.addView(weatherColumn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
        LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(36f) })
    facts.addView(nextColumn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    view.addView(facts)
    applyLayoutClass(ScreensaverLayout.of(context))
    applyInk()
    setWeather("")
    setNext(null, null)
  }

  /**
   * Type for the window's class (mock "ty"). The Portal+ values equal the views' built sizes; the
   * Mini gets its compact type upright and turned. Re-applied only when the class changes.
   */
  fun applyLayoutClass(cls: LayoutClass) {
    if (typeClass == cls) return
    typeClass = cls
    scale = scaleFor(cls)
    val t = ScreensaverLayout.splitType(cls)
    fun size(v: TextView, dp: Float) = v.setTextSize(TypedValue.COMPLEX_UNIT_DIP, dp * scale)
    size(brand, t.brand); size(clock, t.clock); size(date, t.date)
    size(temperature, t.temperature); size(nextTitle, t.next); size(nextTime, t.nextTime)
    size(weatherRange, t.nextTime)
    size(timerLine, TIMER_DP)
    faintLabels.forEach { size(it, t.label) }
    (ember.layoutParams as? LinearLayout.LayoutParams)?.let {
      it.width = dp(10f); it.height = dp(12f); it.marginEnd = dp(10f); ember.layoutParams = it
    }
    (clock.layoutParams as? LinearLayout.LayoutParams)?.let { it.topMargin = dp(14f); clock.layoutParams = it }
    (date.layoutParams as? LinearLayout.LayoutParams)?.let { it.topMargin = dp(8f); date.layoutParams = it }
    (timerLine.layoutParams as? LinearLayout.LayoutParams)?.let {
      it.topMargin = dp(TIMER_TOP_DP); timerLine.layoutParams = it
    }
    (rule.layoutParams as? LinearLayout.LayoutParams)?.let {
      it.topMargin = dp(t.ruleTop); it.bottomMargin = dp(t.ruleBottom); rule.layoutParams = it
    }
    (glyph.layoutParams as? LinearLayout.LayoutParams)?.let {
      it.width = dp(30f); it.height = dp(30f); it.marginEnd = dp(8f); glyph.layoutParams = it
    }
    (weatherColumn.layoutParams as? LinearLayout.LayoutParams)?.let {
      it.marginEnd = dp(t.factsGap); weatherColumn.layoutParams = it
    }
  }

  fun start() {
    if (running) return
    running = true
    view.visibility = View.VISIBLE
    drawn = FeatureEvidence.shared.open(::lookAtPanel).also { if (hostActive) it.resume() }
    tick.run()
    watchTimers()
  }

  private fun setOnScreen(visible: Boolean) {
    onScreen = visible
    watchTimers()
  }

  private fun watchTimers() = timers.setActive(running && hostActive && onScreen)

  private fun showTimer(line: PhotoTimerLine?) {
    val visibility = if (line == null) View.GONE else View.VISIBLE
    if (timerLine.visibility != visibility) timerLine.visibility = visibility
    if (line == null) return
    // The width it is given, known before the first layout.
    val width = view.layoutParams?.width?.takeIf { it > 0 } ?: view.width
    val text = timerFit.text(line, unnamed = "Timer ", widthPx = width.toFloat(), textPx = timerLine.textSize) {
      timerLine.paint.measureText(it)
    }
    if (timerLine.text.toString() != text) timerLine.text = text
  }

  /**
   * Reads the panel's views when the fleet asks, and once as the panel goes away. Its weather keeps its one size, so
   * "Larger weather" only adds the high and low here, and no photo's date is written on it.
   */
  private fun lookAtPanel(leaving: Boolean): DrawnFace? = when {
    !DrawnViews.windowUp(view, leaving) -> null
    covered() || !DrawnViews.shown(view) -> DrawnFace(FeatureEvidence.HIDDEN)
    else -> DrawnFace(FeatureEvidence.SPLIT, highLow = DrawnViews.text(weatherRange))
  }

  /** Whether this panel is the one on screen. [drawn] and the wait for the timer's next second follow it. */
  fun setHostActive(active: Boolean) {
    hostActive = active
    if (active) drawn?.resume() else drawn?.leave()
    watchTimers()
  }

  fun stop() {
    drawn?.leave()
    drawn = null
    running = false
    watchTimers()
    ui.removeCallbacks(tick)
    accentFade?.cancel()
  }

  fun setOrbitEnabled(enabled: Boolean) { orbitOn = enabled }

  /** Cross-fade the wordmark to the incoming photo's accent with its dissolve. */
  fun setAccent(target: Int, durationMs: Long) {
    accentFade?.cancel()
    val from = accent
    if (from == target) return
    if (durationMs <= 0 || !ValueAnimator.areAnimatorsEnabled()) { accent = target; brand.setTextColor(shade(target, nightMix)); return }
    accentFade = ValueAnimator.ofFloat(0f, 1f).apply {
      duration = durationMs
      interpolator = HearthEasing.SOFT
      addUpdateListener {
        accent = HearthReadability.lerpArgb(from, target, it.animatedValue as Float)
        brand.setTextColor(shade(accent, nightMix))
      }
      start()
    }
  }

  /**
   * The dark room: the panel keeps its layout and turns to the mock's night ink under its night
   * veil (warm, dimmed), cross-fading over [durationMs] with the photo card. Only colours change.
   */
  fun setNight(night: Boolean, durationMs: Long) {
    val target = if (night) 1f else 0f
    nightFade?.cancel()
    if (nightMix == target) return
    if (durationMs <= 0 || !ValueAnimator.areAnimatorsEnabled()) { nightMix = target; applyInk(); return }
    nightFade = ValueAnimator.ofFloat(nightMix, target).apply {
      duration = durationMs
      interpolator = HearthEasing.SOFT
      addUpdateListener { nightMix = it.animatedValue as Float; applyInk() }
      start()
    }
  }

  private fun applyInk() {
    val m = nightMix
    listOf(clock, timerLine, temperature, nextTitle).forEach { it.setTextColor(HearthReadability.lerpArgb(INK, NIGHT_INK, m)) }
    date.setTextColor(HearthReadability.lerpArgb(SUB, NIGHT_SUB, m))
    listOf(nextTime, weatherRange).forEach { it.setTextColor(HearthReadability.lerpArgb(FAINT, NIGHT_FAINT, m)) }
    faintLabels.forEach { it.setTextColor(HearthReadability.lerpArgb(FAINT, NIGHT_FAINT, m)) }
    glyph.color = shade(EMBER_GLYPH, m)
    brand.setTextColor(shade(accent, m))
    ember.alpha = 1f - (1f - NIGHT_MARK_ALPHA) * m
    rule.alpha = 1f - (1f - NIGHT_MARK_ALPHA) * m
  }

  fun setWeather(text: String) {
    val parsed = HearthWeather.parse(text)
    weatherColumn.visibility = if (parsed == null) View.GONE else View.VISIBLE
    if (parsed != null) {
      glyph.condition = parsed.first
      if (temperature.text.toString() != parsed.second) temperature.text = parsed.second
    }
  }

  /** Today's high and low, checked again each minute: they go when that day ends. */
  private var today: Weather.Today? = null

  fun setToday(value: Weather.Today?, nowMillis: Long) {
    today = value
    setWeather(value?.let(LargeWeather::now).orEmpty())
    showRange(LargeWeather.range(value, nowMillis))
  }

  private fun showRange(range: String?) {
    weatherRange.visibility = if (range == null) View.GONE else View.VISIBLE
    if (range != null && weatherRange.text.toString() != range) weatherRange.text = range
  }

  /** The next (or current) event; null hides the column. */
  fun setNext(title: String?, timeLabel: String?) {
    nextColumn.visibility = if (title == null) View.GONE else View.VISIBLE
    if (title != null && nextTitle.text.toString() != title) nextTitle.text = title
    val t = timeLabel.orEmpty()
    if (nextTime.text.toString() != t) nextTime.text = t
  }

  private val tick = object : Runnable {
    override fun run() {
      if (!running) return
      val now = Date()
      val use24 = ImmortalSettings.use24HourClock(context)
      val locale = Locale.getDefault()
      val time = SimpleDateFormat(if (use24) "H:mm" else "h:mm", locale).format(now)
      if (today != null) showRange(LargeWeather.range(today, now.time))
      if (time != shownTime) {
        shownTime = time
        clock.text = time
        date.text = SimpleDateFormat("EEEE '·' " +
            android.text.format.DateFormat.getBestDateTimePattern(locale, "dMMMM"), locale).format(now)
        if (orbitOn) {
          // Burn-in orbit stepped with the minute redraw: no extra frames.
          val r = HearthOrbit.FACE_RADIUS_DP * density
          view.translationX = HearthOrbit.x(now.time, r, HearthOrbit.FACE_PERIOD_X_MS)
          view.translationY = HearthOrbit.y(now.time, r, HearthOrbit.FACE_PERIOD_Y_MS)
        }
      }
      ui.postDelayed(this, 60_000L - System.currentTimeMillis() % 60_000L + 30L)
    }
  }

  private fun text(sizeDp: Float, weight: Int, tracking: Float = 0f) = TextView(context).apply {
    typeface = HearthFonts.display(context, weight)
    setTextSize(TypedValue.COMPLEX_UNIT_DIP, sizeDp * scale)
    includeFontPadding = false
    fontFeatureSettings = "'tnum' 1, 'lnum' 1"
    letterSpacing = tracking
    maxLines = 1
  }

  private fun serif(sizeDp: Float) = TextView(context).apply {
    typeface = HearthFonts.serif(context)
    setTextSize(TypedValue.COMPLEX_UNIT_DIP, sizeDp * scale)
    includeFontPadding = false
    maxLines = 1
  }

  private fun label(value: String) = text(12f, 600, tracking = .16f).apply {
    faintLabels += this
    text = value
    setTextColor(FAINT)
  }

  private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

  private fun params(top: Float) = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
      LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) }

  private fun dp(v: Float): Int = (v * density * scale).toInt()

  /** The Hearthpane ember drop with the brand gradient. */
  private class EmberMark(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
      paint.shader = android.graphics.LinearGradient(0f, 0f, 0f, h.toFloat(), 0xFFF0A65A.toInt(),
          0xFFD9773A.toInt(), android.graphics.Shader.TileMode.CLAMP)
    }
    override fun onDraw(canvas: Canvas) {
      canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), width * .5f, height * .5f, paint)
      canvas.drawRoundRect(0f, 0f, width.toFloat(), height * .6f, width * .27f, height * .23f, paint)
    }
  }

  /** A pixel rectangle (pure, so the layout is JVM-testable). */
  data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
  }

  companion object {
    private const val INK = 0xFFFBF7F1.toInt()
    private const val SUB = 0xDBFBF7F1.toInt()
    private const val FAINT = 0x8CFBF7F1.toInt()
    private const val EMBER_GLYPH = 0xFFF0A65A.toInt()
    /** Mock night ink rgba(243,208,172,.9) under its night veil ([HearthNight.multiplyColor] at 1). */
    private val NIGHT_INK = nightInk(0xE6F3D0AC.toInt())
    private val NIGHT_SUB = nightInk(0xC5F3D0AC.toInt())
    private val NIGHT_FAINT = nightInk(0x7EF3D0AC.toInt())
    private const val NIGHT_MARK_ALPHA = .58f
    /** Fits under the date in the lowest panel, the upright Mini's, with everything else shown. */
    private const val TIMER_DP = 28f
    private const val TIMER_TOP_DP = 8f

    /** [argb] under the night veil (warm multiply and dim), alpha kept. */
    fun nightInk(argb: Int): Int {
      val veil = HearthNight.multiplyColor(1f)
      fun ch(shift: Int) = ((argb shr shift and 255) * (veil shr shift and 255) / 255)
      return (argb and 0xFF000000.toInt()) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** [argb] [mix] of the way to its veiled night colour. */
    fun shade(argb: Int, mix: Float): Int = if (mix <= 0f) argb else HearthReadability.lerpArgb(argb, nightInk(argb), mix)

    /** The panel's next item by the Today card's rule ([TodayNextEvent]). Its line needs a time, so never an all-day event. */
    fun nextEvent(events: List<CalendarFeed.Event>, now: Long, timeZone: TimeZone = TimeZone.getDefault()): CalendarFeed.Event? =
        TodayNextEvent.of(events.filterNot { it.allDay }, now, timeZone)

    /**
     * Card and panel rectangles for a viewport, in px: landscape side by side, portrait stacked.
     * A compact window ([cls]) uses the Mini mock's boxes; LARGE is the shipped layout.
     */
    fun layout(width: Int, height: Int, density: Float, cls: LayoutClass = LayoutClass.LARGE): Pair<Box, Box> {
      ScreensaverLayout.splitBoxes(cls, width, height, density)?.let { (card, panel) ->
        return Box(card.left, card.top, card.right, card.bottom) to
            Box(panel.left, panel.top, panel.right, panel.bottom)
      }
      // Margins are mock units too (44 / 64 / 48 / 24), so the card keeps the mock's proportions.
      val unit = density * HearthMockUnit.boost(width, height, density)
      val m = (44 * unit).toInt()
      return if (width >= height) {
        val pw = (width * .56f).toInt()
        val card = Box(width - pw - m, m, width - m, height - m)
        card to Box((64 * unit).toInt(), m, card.left - (48 * unit).toInt(), height - m)
      } else {
        val ch = (height * .56f).toInt()
        val card = Box(m, m, width - m, m + ch)
        card to Box(m, card.bottom + (24 * unit).toInt(), width - m, height - m)
      }
    }
  }
}
