/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.TimeZone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Portal-wide Control Center banners, generalised from the doorbell card: the same
 * `TYPE_ACCESSIBILITY_OVERLAY` host ([BarWatchService]) so they show over Home, any app or the
 * photo frame. [CcBannerPolicy] decides: critical alerts take over the screen on every Portal
 * (kids mode and banners-only too); warnings/info are a top banner on Full Portals. Sound obeys
 * the household quiet hours (Settings › Sounds, 22:00–08:00 by default). A real alert outlives its
 * window: an accessibility unbind (UiAutomation, an app update) parks it in an [OverlayHold], and the
 * next bind draws it again for the rest of its time; dismissals and expiry while parked still count.
 * Main thread only.
 */
internal object ControlCenterBanners {
  private const val TAG = "HearthpaneBanner"
  private const val BANNER_MS = 20_000L
  private const val TAKEOVER_MS = 10 * 60_000L
  private const val CRITICAL_RINGS = 3
  private const val RING_GAP_MS = 1_400L
  private const val RING_TAIL_MS = 1_600L
  private const val PERCENT = 100f
  private const val MIN_VOLUME = 0.5f
  private const val CRITICAL_BG = 0xFF43191E.toInt()
  private const val CRITICAL_ACCENT = 0xFFFF747D.toInt()
  private const val WARN_ACCENT = 0xFFF0A65A.toInt()
  private const val PREVIEW_TRACKING = 0.12f

  private val main = Handler(Looper.getMainLooper())
  private val scope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main) }
  private var host: AccessibilityService? = null
  private var wm: WindowManager? = null
  private var app: Context? = null
  private var view: View? = null
  val onScreen: Boolean get() = view != null
  /** The window manager [view] was added to (the accessibility host's, or a preview's Control Center window). */
  private var viewWm: WindowManager? = null
  private var viewHost: CcBannerHost = CcBannerHost.NONE
  /** What [view] draws: a real alert or a preview. */
  private var showing: CcBannerSlot.Showing? = null
  /** The real alert, kept through an accessibility unbind (see [OverlayHold]); previews are never held. */
  private var answered = false
  private var real = OverlayHold<CcBannerHold.Entry>()
    set(value) {
      field = value
      CriticalTakeover.set(app, value.held?.payload?.takeover == true, answered)
    }
  private var restored = false
  private var queue = CcBannerQueue()
  private val previewTimeout = Runnable { if (showing?.preview == true) removeView() }
  private val realExpiry = Runnable { expireReal() }

  /** The accessibility host bound: a real alert parked by an unbind (or an app update) comes back. */
  fun attach(service: AccessibilityService) = main.post {
    host = service; wm = service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    restoreOnce(service.applicationContext)
    real = real.copy(hostUp = true)
    if (real.held != null && real.remainingMs(OverlayHoldStore.now()) == null) expireReal()
    if (real.shown) { Log.i(TAG, "real alert back after a rebind"); drawReal() } else persist()
  }

  /** [service] unbound: the system takes its windows; the real alert stays held until it binds again. */
  fun detach(service: AccessibilityService) = main.post {
    if (host !== service) return@post // an older instance's unbind after the new one bound
    if (CcBannerHost.removedOnDetach(viewHost)) removeView()
    if (real.held != null) Log.i(TAG, "accessibility host unbound; real alert held")
    real = real.hostLost(); host = null; wm = null
  }

  /** From the engine thread when an alert first becomes active. Without [wake] it is drawn but doesn't light the screen. */
  fun offer(context: Context, alert: CcAlert, settings: ControlCenterConfig.Settings, appVisible: Boolean, dryRun: Boolean = false,
            wake: Boolean = true) {
    val app = context.applicationContext
    val chime = runCatching { ChimeConfig.load(app) }.getOrNull()
    val quiet = quietNow(chime)
    val decision = CcBannerPolicy.decide(alert, settings, quiet)
    if (dryRun) {
      // Dry run: the decision is logged; nothing is shown and no sound plays.
      Log.i(TAG, "dry-run banner ${alert.severity.name.lowercase()} class=${alert.deviceClass ?: "-"} quiet=$quiet " +
          "show=${decision.show.name.lowercase()} sound=${decision.sound}")
      return
    }
    if (decision.show == CcBannerPolicy.Show.NONE) return
    // The Control Center already lists warnings and info while it's on screen; only criticals cover it.
    if (appVisible && decision.show != CcBannerPolicy.Show.TAKEOVER) return
    Log.i(TAG, "control center ${alert.severity.name.lowercase()} alert shown")
    main.post {
      val takeover = decision.show == CcBannerPolicy.Show.TAKEOVER
      restoreOnce(app)
      if (!takeover && CcBannerQueue.waits(CcBannerHold.slot(real, showing), alert)) {
        queue = queue.add(CcBannerQueue.Item(alert, OverlayHoldStore.now()))
        return@post
      }
      val replaced = real.held?.payload?.alert
      if (!holdReal(app, alert, takeover, wake)) return@post
      // An info banner cut short by something more urgent gets its turn afterwards.
      if (replaced != null && replaced.severity == CcSeverity.INFO)
        queue = queue.add(CcBannerQueue.Item(replaced, OverlayHoldStore.now()))
      if (decision.sound) ping(app, chime?.volume ?: 0)
    }
  }

  /** The sound of a critical alert, over an alarm and other apps' music. */
  internal fun ping(app: Context, chimeVolume: Int) {
    val volume = (chimeVolume / PERCENT).coerceIn(MIN_VOLUME, 1f)
    val pingMs = CRITICAL_RINGS * RING_GAP_MS + RING_TAIL_MS
    AlarmSound.duck(pingMs) // the alarm shares this stream
    CriticalPing.household.sounding(pingMs)
    LowerOthers.during(app, pingMs)
    runCatching { ChimePlayer.playPing(app, CRITICAL_RINGS, volume) }.onFailure { Log.w(TAG, "alert sound failed", it) }
  }

  /** The slot is free: the next waiting info banner takes it. */
  private fun showNext() {
    val app = app ?: return
    if (real.held != null) return
    val (item, rest) = queue.next(OverlayHoldStore.now())
    queue = rest
    if (item != null) holdReal(app, item.alert, takeover = false)
  }

  /**
   * Fleet `cc_debug` `showTestTakeover` (operator only, dry run on): [alert] as a real takeover, held
   * like one, so the unbind and update paths can be checked on a device. Silent; no relay, gate or history.
   */
  fun offerTest(context: Context, alert: CcAlert) {
    val app = context.applicationContext
    main.post { if (holdReal(app, alert, takeover = true)) Log.i(TAG, "test takeover shown (silent)") }
  }

  /** Main thread. Holds [alert] (replacing whatever was held) and draws it when the host is up. */
  private fun holdReal(app: Context, alert: CcAlert, takeover: Boolean, wake: Boolean = true): Boolean {
    restoreOnce(app)
    if (!CcBannerSlot.admitReal(CcBannerHold.slot(real, showing), alert)) return false
    val now = OverlayHoldStore.now()
    // Before the panel lights: what was dark or in use decides what comes back afterwards.
    real = real.offer(alert.id, CcBannerHold.arriving(real.held?.payload, alert, takeover), now + if (takeover) TAKEOVER_MS else BANNER_MS)
    if (wake) ScreenControl.wake(app)
    persist()
    if (real.shown) drawReal()
    else { scheduleExpiry(now); Log.w(TAG, "real alert held until the accessibility host binds") }
    return true
  }

  /**
   * A preview from the Alerts screen ([CcBannerPreview]): the real banner or takeover look, tagged
   * "Preview", gone after [CcBannerPreview.TIMEOUT_MS]. It never sounds, wakes, relays or touches the
   * alert gate, and never replaces a real alert. Not a sample? Ignored. Drawn in [activity]'s own
   * window (see [CcBannerHost]); the accessibility overlay only when there is no usable activity.
   */
  fun preview(activity: Activity?, alert: CcAlert) {
    val req = CcBannerPreview.request(alert) ?: return
    main.post {
      val sev = req.alert.severity.name.lowercase()
      if (!CcBannerSlot.admitPreview(CcBannerHold.slot(real, showing))) {
        Log.i(TAG, "banner preview $sev skipped: a real alert is showing"); return@post
      }
      val a11y = host
      val a11yWm = wm
      val usable = activity?.takeUnless { it.isFinishing || it.isDestroyed }
      val where = CcBannerHost.forPreview(a11y != null && a11yWm != null, usable != null)
      Log.i(TAG, "banner preview $sev host=${where.name.lowercase()}")
      val drawn = when {
        where == CcBannerHost.ACCESSIBILITY && a11y != null && a11yWm != null ->
          draw(a11y, a11yWm, req.alert, req.takeover, preview = true, CcBannerHost.ACCESSIBILITY)
        where == CcBannerHost.ACTIVITY && usable != null -> draw(usable, usable.windowManager, req.alert, req.takeover,
            preview = true, CcBannerHost.ACTIVITY, usable.window?.decorView?.windowToken)
        else -> { Log.w(TAG, "banner preview $sev: no window to draw in; not shown"); false }
      }
      if (drawn) main.postDelayed(previewTimeout, req.timeoutMs)
    }
  }

  /** [activity] is leaving the screen: a preview drawn in its window goes with it. */
  fun releaseActivity(activity: Activity) = main.post { if (viewWm === activity.windowManager) removeView() }

  /** Household quiet hours now (Settings › Sounds); unreadable settings count as quiet, so nothing sounds by mistake. */
  fun quietNow(context: Context): Boolean = quietNow(runCatching { ChimeConfig.load(context.applicationContext) }.getOrNull())

  private fun quietNow(chime: ChimeConfig.Settings?): Boolean =
      chime?.let { DinnerQuiet.isQuiet(it, System.currentTimeMillis(), TimeZone.getDefault()) } ?: true

  /** The held real alert, in the accessibility overlay, for the rest of its time. */
  private fun drawReal() {
    val held = real.held ?: return
    val ctx = host ?: return
    val wmgr = wm ?: return
    val now = OverlayHoldStore.now()
    if (real.remainingMs(now) == null) { expireReal(); return }
    if (!draw(ctx, wmgr, held.payload.alert, held.payload.takeover, preview = false, CcBannerHost.ACCESSIBILITY)) {
      real = real.hostLost() // no window (the host is going away): stay held for the next bind
    }
    scheduleExpiry(now)
  }

  private fun scheduleExpiry(now: Long) {
    main.removeCallbacks(realExpiry)
    real.remainingMs(now)?.let { main.postDelayed(realExpiry, it) }
  }

  private fun expireReal() {
    val now = OverlayHoldStore.now()
    val held = real.held ?: return
    if (now < held.deadlineMs) return scheduleExpiry(now)
    if (CriticalLateCheck.late(held.deadlineMs, now)) {
      // Slept through: nothing lights up for old news. Ask first ([CriticalLateCheck]).
      val earlier = held.payload.earlier
      real = real.offer(held.id, held.payload.copy(earlier = emptyList()), held.deadlineMs)
      if (earlier.isNotEmpty()) checkLate(earlier)
    }
    finishReal(byPerson = false)
    showNext()
  }

  /** The user (or [hide]) dismissed the real alert: it is not brought back by a rebind. */
  private fun dismissReal() {
    val app = app
    real.held?.payload?.takeIf { it.takeover && app != null }?.let { CriticalAnswers.answer(checkNotNull(app), it.alert) }
    finishReal(byPerson = true)
  }

  /**
   * The held alert was answered or ran out. An earlier critical it had replaced takes its place in the same step, with
   * its full time and no second sound, unless its sensor has cleared since.
   */
  private fun finishReal(byPerson: Boolean) {
    main.removeCallbacks(realExpiry)
    val now = OverlayHoldStore.now()
    val next = CcBannerHold.following(real.held?.payload, ::isOver)
    answered = byPerson
    real = if (next == null) real.dismiss() else real.offer(next.alert.id, next, now + TAKEOVER_MS)
    persist()
    if (showing?.preview == false) removeView()
    if (next == null) return
    Log.i(TAG, "an earlier critical alert is still unanswered; showing it again")
    app?.let(ScreenControl::wake)
    if (real.shown) drawReal() else scheduleExpiry(now)
  }

  private var lateCheck: Job? = null

  private fun checkLate(earlier: List<CcAlert>) {
    val app = app ?: return
    lateCheck?.cancel()
    var check = CriticalLateCheck(earlier, OverlayHoldStore.now())
    lateCheck = scope.launch {
      ControlCenter.restart(app) // a new connection reports every sensor afresh
      // The bound is real time too: a Portal that dozes off again finds the check over when it wakes.
      val verdict = withTimeoutOrNull(CriticalLateCheck.ANSWER_MS) {
        ControlCenter.state(app).map { s ->
          check.heard(s, OverlayHoldStore.now()) { a -> CriticalAnswers.answered(a.id) || (s.dismissed[a.id] ?: 0L) > System.currentTimeMillis() }
              .also { if (it is CriticalLateCheck.Verdict.Wait) check = it.check }
        }.first { it !is CriticalLateCheck.Verdict.Wait }
      }
      if (verdict is CriticalLateCheck.Verdict.Show) showConfirmed(app, verdict.confirmed)
      else Log.i(TAG, "an old critical alert was not confirmed; not shown again")
    }
  }

  private fun showConfirmed(app: Context, confirmed: List<CcAlert>) {
    val held = real.held
    if (held?.payload?.takeover == true) { // a new one is up: these follow it
      real = real.offer(held.id, held.payload.copy(earlier = confirmed + held.payload.earlier), held.deadlineMs)
      return persist()
    }
    val now = OverlayHoldStore.now()
    real = real.offer(confirmed.last().id, CcBannerHold.Entry(confirmed.last(), true, confirmed.dropLast(1)), now + TAKEOVER_MS)
    persist()
    ScreenControl.wake(app)
    if (real.shown) drawReal() else scheduleExpiry(now)
  }

  private fun isOver(alert: CcAlert): Boolean = CriticalAnswers.answered(alert.id) || runCatching {
    val state = ControlCenter.state(app ?: return false).value
    CcBannerHold.over(alert, live = state.connection.phase == CcPhase.LIVE, entity = state.entities[alert.entityId],
        dismissed = (state.dismissed[alert.id] ?: 0L) > System.currentTimeMillis())
  }.onFailure { Log.w(TAG, "alert state unreadable; it counts as still on", it) }.getOrDefault(false)

  private fun restoreOnce(app: Context) {
    this.app = app
    if (restored) return
    restored = true
    if (real.held != null) return
    val r = OverlayHoldStore.load(app, CcBannerHold.SLOT) ?: return
    val entry = CcBannerHold.decode(r.payload) ?: return
    Log.i(TAG, "real alert restored after a restart")
    real = real.offer(r.id, entry, r.deadlineMs)
    scheduleExpiry(OverlayHoldStore.now())
  }

  private fun persist() {
    val ctx = app ?: return
    OverlayHoldStore.save(ctx, CcBannerHold.SLOT, real.held?.let { OverlayHold.Held(it.id, CcBannerHold.encode(it.payload), it.deadlineMs) })
  }

  private fun draw(ctx: Context, wmgr: WindowManager, alert: CcAlert, takeover: Boolean, preview: Boolean,
                   where: CcBannerHost, token: android.os.IBinder? = null): Boolean {
    val type = if (where == CcBannerHost.ACTIVITY) WindowManager.LayoutParams.TYPE_APPLICATION_PANEL
        else WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
    removeView()
    val root = if (takeover) takeoverView(ctx, alert, preview) else bannerView(ctx, alert, preview)
    val lp = WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT,
        if (takeover) WindowManager.LayoutParams.MATCH_PARENT else WindowManager.LayoutParams.WRAP_CONTENT,
        type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT)
        .apply {
          gravity = Gravity.TOP; this.token = token
          if (takeover && !preview) {
            // It is the topmost window: neither the system's screen timeout nor a dimmed night clock below may hide it.
            flags = flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL
          }
        }
    runCatching { wmgr.addView(root, lp) }.onFailure { Log.w(TAG, "addView failed (preview=$preview)", it); return false }
    view = root; viewWm = wmgr; viewHost = where; showing = CcBannerSlot.Showing(alert.severity, preview)
    return true
  }

  /** Closes the real alert and any preview. */
  fun hide() = main.post { queue = CcBannerQueue(); answered = true; real = real.dismiss(); dismissReal(); removeView() }

  /** A button on the drawn banner: a preview just closes, a real alert is dismissed for good. */
  private fun close(preview: Boolean) = if (preview) removeView() else { dismissReal(); showNext() }

  private fun removeView() {
    main.removeCallbacks(previewTimeout)
    view?.let { v -> runCatching { viewWm?.removeView(v) }.onFailure { Log.w(TAG, "removeView failed", it) } }
    view = null
    viewWm = null
    viewHost = CcBannerHost.NONE
    showing = null
  }

  private fun px(ctx: Context, dp: Int) = (dp * ctx.resources.displayMetrics.density).toInt()

  private fun bannerView(ctx: Context, alert: CcAlert, preview: Boolean): View {
    val frame = FrameLayout(ctx).apply { setPadding(px(ctx, 24), px(ctx, 20), px(ctx, 24), 0) }
    val row = LinearLayout(ctx).apply {
      orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
      background = rounded(DinnerCardOverlay.CARD, px(ctx, 32).toFloat()); elevation = px(ctx, 12).toFloat()
      setPadding(px(ctx, 28), px(ctx, 22), px(ctx, 22), px(ctx, 22)); isClickable = true
      contentDescription = "${alert.title}. ${alert.body}"
    }
    row.addView(glyph(ctx, alert, 88, if (alert.severity == CcSeverity.WARNING) WARN_ACCENT else Color.WHITE),
        LinearLayout.LayoutParams(px(ctx, 88), px(ctx, 88)).apply { rightMargin = px(ctx, 24) })
    row.addView(texts(ctx, alert, 30f, 22f, preview), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    // View goes to the alert, not the Map (found 2026-12-04: "Washer is done → View" opened the plan).
    if (!preview) row.addView(button(ctx, "View", false) { close(preview); ControlCenterActivity.open(ctx, CcScreen.ALERTS) },
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, px(ctx, 80)).apply { rightMargin = px(ctx, 14) })
    row.addView(button(ctx, if (preview) CcBannerPreview.CLOSE_LABEL else "Dismiss", true) { close(preview) },
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, px(ctx, 80)))
    frame.addView(row, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
    return frame
  }

  private fun takeoverView(ctx: Context, alert: CcAlert, preview: Boolean): View {
    val root = LinearLayout(ctx).apply {
      orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setBackgroundColor(CRITICAL_BG); isClickable = true
      setPadding(px(ctx, 80), px(ctx, 60), px(ctx, 80), px(ctx, 60)); contentDescription = "${alert.title}. ${alert.body}"
    }
    if (preview) root.addView(previewTag(ctx, 26f), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
        LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = px(ctx, 28) })
    root.addView(glyph(ctx, alert, 180, CRITICAL_ACCENT), LinearLayout.LayoutParams(px(ctx, 180), px(ctx, 180)).apply { bottomMargin = px(ctx, 36) })
    root.addView(TextView(ctx).apply { text = alert.title; setTextColor(Color.WHITE); textSize = 64f; typeface = Typeface.SERIF; gravity = Gravity.CENTER })
    root.addView(TextView(ctx).apply { text = alert.body; setTextColor(DinnerCardOverlay.SECONDARY); textSize = 30f; gravity = Gravity.CENTER
      setPadding(0, px(ctx, 16), 0, px(ctx, 44)) })
    val actions = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
    if (!preview) actions.addView(button(ctx, "Open Control Center", false) { close(preview); ControlCenterActivity.open(ctx, CcScreen.ALERTS) },
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, px(ctx, 104)).apply { rightMargin = px(ctx, 24) })
    actions.addView(button(ctx, if (preview) CcBannerPreview.CLOSE_LABEL else "I'm on it", true) { close(preview) },
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, px(ctx, 104)))
    root.addView(actions)
    if (preview) return root
    // Above the alert, in its top margin: it never pushes "I'm on it" off a short screen.
    return FrameLayout(ctx).apply {
      addView(root, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
      addView(callLine(ctx), FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP))
    }
  }

  /** The room is still being heard while the alert hides the call: said for as long as the call lasts. */
  private fun callLine(ctx: Context): View = TextView(ctx).apply {
    setTextColor(Color.WHITE); textSize = 20f; gravity = Gravity.CENTER; maxLines = 2
    setPadding(px(ctx, 24), px(ctx, 12), px(ctx, 24), 0)
    fun show(state: CallState) {
      val line = AlarmCall.overAlert(state)
      text = line.orEmpty()
      visibility = if (line == null) View.GONE else View.VISIBLE
    }
    show(CallNow.flow.value)
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
      private var following: Job? = null
      override fun onViewAttachedToWindow(v: View) { following = scope.launch { CallNow.flow.collect { show(it) } } }
      override fun onViewDetachedFromWindow(v: View) { following?.cancel() }
    })
  }

  private fun glyph(ctx: Context, alert: CcAlert, sizeDp: Int, tint: Int): View = FrameLayout(ctx).apply {
    background = GradientDrawable().apply { setColor(DinnerCardOverlay.TONAL); cornerRadius = px(ctx, sizeDp / 4).toFloat() }
    addView(ImageView(ctx).apply { setImageResource(icon(alert)); setColorFilter(tint) },
        FrameLayout.LayoutParams(px(ctx, sizeDp / 2), px(ctx, sizeDp / 2), Gravity.CENTER))
  }

  private fun icon(alert: CcAlert): Int = when (alert.kind) {
    CcKind.GARAGE, CcKind.DOOR -> DinnerIcons.resource("door")
    CcKind.BATTERY -> R.drawable.approved_icon_battery
    CcKind.LEAK, CcKind.SMOKE -> R.drawable.approved_icon_bell
    else -> R.drawable.approved_icon_info
  }

  private fun texts(ctx: Context, alert: CcAlert, titleSp: Float, lineSp: Float, preview: Boolean): View = LinearLayout(ctx).apply {
    orientation = LinearLayout.VERTICAL
    if (preview) addView(previewTag(ctx, 18f), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
        LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = px(ctx, 8) })
    addView(TextView(ctx).apply { text = alert.title; setTextColor(Color.WHITE); textSize = titleSp; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
      // Narrow (the Mini upright leaves ~260 dp beside View and Dismiss): two lines, then an ellipsis — never cut mid-word.
      maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
    addView(TextView(ctx).apply { text = alert.body; setTextColor(DinnerCardOverlay.SECONDARY); textSize = lineSp; maxLines = 2
      ellipsize = android.text.TextUtils.TruncateAt.END })
  }

  private fun button(ctx: Context, label: String, solid: Boolean, onClick: () -> Unit): View = TextView(ctx).apply {
    text = label; gravity = Gravity.CENTER; textSize = 26f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    setPadding(px(ctx, 40), 0, px(ctx, 40), 0)
    setTextColor(if (solid) Color.BLACK else Color.WHITE)
    background = rounded(if (solid) Color.WHITE else DinnerCardOverlay.TONAL, px(ctx, 52).toFloat())
    isClickable = true; isFocusable = true; contentDescription = label
    setOnClickListener { onClick() }
  }

  /** The amber "PREVIEW" pill on every preview, so it can't be read as a real alert. */
  private fun previewTag(ctx: Context, sp: Float): View = TextView(ctx).apply {
    text = CcBannerPreview.TAG_LABEL.uppercase(); textSize = sp; letterSpacing = PREVIEW_TRACKING
    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD); setTextColor(Color.BLACK)
    setPadding(px(ctx, 16), px(ctx, 4), px(ctx, 16), px(ctx, 4)); background = rounded(WARN_ACCENT, px(ctx, 20).toFloat())
  }

  private fun rounded(color: Int, radius: Float) = GradientDrawable().apply { setColor(color); cornerRadius = radius }
}
