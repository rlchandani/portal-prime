/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The asked room's on-air banner (owner-approved 2026-12-04): "Family Area is listening to this room
 * 3:12 · Stop", on top of every screen for the whole session, so the room always knows. A small
 * `TYPE_ACCESSIBILITY_OVERLAY` pill hosted by [BarWatchService] like the other cards; touches around
 * it reach the screen below. Redrawn from [IntercomAsk.onAir] when the host binds again. Main thread.
 */
internal object IntercomOnAirOverlay {
  private const val TAG = "ImmortalOnAir"
  private const val TOP_DP = 120f
  private const val PANEL = 0xF01C1E23.toInt()
  private const val RED = 0xFFFF747D.toInt()
  private const val MUTED = 0xFF8E9097.toInt()
  private const val INK = 0xFF182C39.toInt()

  private val main = Handler(Looper.getMainLooper())
  private var host: AccessibilityService? = null
  private var wm: WindowManager? = null
  private var view: View? = null
  private var elapsed: TextView? = null
  private var shown: IntercomAsk.OnAir? = null
  private val tick = object : Runnable {
    override fun run() {
      val onAir = shown ?: return
      val before = elapsed?.text?.length
      elapsed?.text = IntercomAskBook.clock((System.currentTimeMillis() - onAir.sinceMs).coerceAtLeast(0) / 1000)
      if (elapsed?.text?.length != before) refit() // "9:59" to "10:00": the time must not take its room from Stop
      main.postDelayed(this, 1_000L)
    }
  }

  /**
   * How wide the banner wants to be, the screen's edges left free. Asked here and given to the window as a number: a window
   * that wraps its content is first measured at a dialog's width (580 dp on a Portal), keeps that, and squeezes the last
   * child, which is Stop.
   */
  private fun widthOf(ctx: Context, banner: View): Int {
    val most = ctx.resources.displayMetrics.widthPixels - dp(ctx, OnAirBanner.SCREEN_EDGES_DP)
    banner.measure(View.MeasureSpec.makeMeasureSpec(most, View.MeasureSpec.AT_MOST),
        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
    return banner.measuredWidth
  }

  private fun refit() {
    val banner = view ?: return
    val lp = banner.layoutParams as? WindowManager.LayoutParams ?: return
    lp.width = widthOf(host ?: return, banner)
    runCatching { wm?.updateViewLayout(banner, lp) }.onFailure { Log.w(TAG, "on-air banner keeps its width", it) }
  }

  fun attach(service: AccessibilityService) {
    main.post {
      host = service; wm = service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
      IntercomAsk.onAir.value?.let { show(it) }
    }
  }

  fun detach(service: AccessibilityService) {
    main.post {
      if (host !== service) return@post
      removeView(); host = null; wm = null
    }
  }

  fun show(onAir: IntercomAsk.OnAir) {
    shown = onAir
    val ctx = host
    val wmgr = wm
    if (ctx == null || wmgr == null) { Log.w(TAG, "on-air banner waits for the accessibility host"); return }
    removeView()
    val root = build(ctx, onAir)
    val lp = WindowManager.LayoutParams(widthOf(ctx, root), WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT).apply {
      gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
      y = dp(ctx, TOP_DP)
    }
    runCatching { wmgr.addView(root, lp); view = root }.onFailure { Log.w(TAG, "on-air banner could not show", it) }
    main.removeCallbacks(tick); main.post(tick)
  }

  fun hide() {
    shown = null
    main.removeCallbacks(tick)
    removeView()
  }

  private fun removeView() {
    val v = view ?: return
    runCatching { wm?.removeView(v) }
    view = null; elapsed = null
  }

  private fun build(ctx: Context, onAir: IntercomAsk.OnAir): View {
    val metrics = ctx.resources.displayMetrics
    val words = OnAirBanner.words(onAir.listening, metrics.widthPixels / metrics.density, ctx.resources.configuration.fontScale)
    val pill = object : LinearLayout(ctx) {
      /** Turned, or another text size: the words have another width to fit in. */
      override fun onConfigurationChanged(newConfig: android.content.res.Configuration?) {
        super.onConfigurationChanged(newConfig)
        main.post { if (view === this) shown?.let(::show) }
      }
    }.apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
      minimumHeight = dp(ctx, 84f)
      setPadding(dp(ctx, 30f), dp(ctx, 12f), dp(ctx, 14f), dp(ctx, 12f))
      background = GradientDrawable().apply {
        cornerRadius = dp(ctx, 42f).toFloat(); setColor(PANEL); setStroke(dp(ctx, 1.5f), 0x8CFF747D.toInt())
      }
      elevation = dp(ctx, 18f).toFloat()
      contentDescription = words.who + words.rest
    }
    pill.addView(View(ctx).apply {
      background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(RED) }
    }, LinearLayout.LayoutParams(dp(ctx, 14f), dp(ctx, 14f)).apply { marginEnd = dp(ctx, 18f) })
    pill.addView(ImageView(ctx).apply { setImageResource(R.drawable.approved_icon_mic); setColorFilter(Color.WHITE) },
        LinearLayout.LayoutParams(dp(ctx, 28f), dp(ctx, 28f)).apply { marginEnd = dp(ctx, 16f) })
    pill.addView(TextView(ctx).apply {
      text = android.text.SpannableStringBuilder().apply {
        append(words.who, android.text.style.StyleSpan(Typeface.BOLD), 0)
        append(words.rest)
      }
      setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, words.sp)
      // Never so wide that Stop has no room beside it.
      maxWidth = dp(ctx, words.maxWidthDp); maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
      // The weight: in a row that is too narrow all the same, the time and Stop are measured whole and only the words give way.
    }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    val time = TextView(ctx).apply {
      setTextColor(MUTED); setTextSize(TypedValue.COMPLEX_UNIT_SP, OnAirBanner.TIME_SP)
      fontFeatureSettings = "tnum"; isSingleLine = true
    }
    elapsed = time
    pill.addView(time, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        .apply { marginStart = dp(ctx, 18f); marginEnd = dp(ctx, 18f) })
    pill.addView(TextView(ctx).apply {
      text = "Stop"; setTextColor(INK); setTextSize(TypedValue.COMPLEX_UNIT_SP, OnAirBanner.STOP_SP); typeface = Typeface.DEFAULT_BOLD
      isSingleLine = true
      gravity = Gravity.CENTER
      minHeight = dp(ctx, 58f); minWidth = dp(ctx, 110f)
      setPadding(dp(ctx, 28f), 0, dp(ctx, 28f), 0)
      background = GradientDrawable().apply { cornerRadius = dp(ctx, 29f).toFloat(); setColor(Color.WHITE) }
      isClickable = true; isFocusable = true
      contentDescription = "Stop sharing this room's microphone"
      setOnClickListener { IntercomAsk.stopOnAir(ctx) }
    })
    return pill
  }

  private fun dp(ctx: Context, v: Float): Int =
      TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics).toInt()
}
