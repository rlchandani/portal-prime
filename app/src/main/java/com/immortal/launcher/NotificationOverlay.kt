/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The MQTT-notify toast. A bottom- or top-anchored card with optional image + title +
 * message, hosted by [BarWatchService] as a third `wm.addView` peer alongside [QuickBar]
 * and [RemoteCursor].
 *
 * Why an accessibility-service overlay instead of a regular window: `TYPE_ACCESSIBILITY_OVERLAY`
 * renders above the system bar and doesn't require `SYSTEM_ALERT_WINDOW`, matching how
 * [QuickBar] already pins its row to the bar.
 *
 * Replace-don't-stack: a new [show] takes over the slot, cancels the previous auto-dismiss
 * timer, and re-arms a new one. Tap dismisses early and fires the payload's `on_tap` action
 * (the host passes the dispatcher in — the overlay doesn't know about HA routing).
 *
 * Windows of this kind stack in the order they were added, so nothing is drawn while a smoke, leak, gas or CO takeover
 * is up ([CriticalTakeover]): the message waits in [NotifyWaiting] and shows once the takeover is over.
 *
 * See `docs/design/mqtt-notifications.md` for the full schema and behavior contract.
 */
object NotificationOverlay {
  private const val TAG = "ImmortalNotifyOverlay"
  private const val IMAGE_MAX_BYTES = 8 * 1024 * 1024
  private const val IMAGE_BUDGET_MS = 8_000L
  private val main by lazy { Handler(Looper.getMainLooper()) }

  @Volatile private var host: AccessibilityService? = null

  /** Whether [show] has somewhere to draw; false until the accessibility service has connected. */
  val ready: Boolean get() = host != null
  private var wm: WindowManager? = null
  private var view: View? = null
  private var dismissAt: Long = 0
  private var onTapCallback: (() -> Unit)? = null
  /** What [view] draws. */
  private var current: NotifyWaiting.Item? = null
  private var waiting = NotifyWaiting()

  // --- lifecycle (called by BarWatchService) ----------------------------------

  fun attach(service: AccessibilityService) {
    main.post {
      host = service
      wm = service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
      showNext()
    }
  }

  fun detach() {
    main.post {
      current?.takeIf { it.late }?.let(::wait)
      hideInternal()
      host = null
      wm = null
    }
  }

  // --- public API (called by MqttPublisher.handleNotify) ----------------------

  /**
   * Display [spec]. Replaces any current toast. Image fetch and decode happen on a worker
   * thread; the toast renders text immediately and the image fills in when it lands (or
   * never, if the fetch fails — the toast still shows). [onTap] is invoked when the toast
   * is tapped before auto-dismiss; the overlay itself doesn't know about HA routing.
   */
  fun show(spec: NotifyPayload, onTap: (() -> Unit)? = null) {
    main.post { offer(NotifyWaiting.Item(spec, onTap, MonotonicMs.now())) }
  }

  private fun offer(item: NotifyWaiting.Item) {
    if (CriticalTakeover.up) {
      Log.i(TAG, "a critical alert is up; the message waits")
      return wait(item)
    }
    // One that waited and is only now on screen isn't lost to a newer message: it goes on after it.
    current?.takeIf { it.late }?.let(::wait)
    showInternal(item)
  }

  private fun wait(item: NotifyWaiting.Item) {
    val (next, dropped) = waiting.add(item)
    waiting = next
    if (dropped > 0) Log.w(TAG, "too many messages waiting; dropped $dropped")
  }

  /** Main thread. A critical takeover is about to be drawn: the message on screen waits until it is over. */
  internal fun stepAside() {
    val showing = current ?: return
    hideInternal()
    wait(showing)
  }

  /** The takeover is over: what waited shows, one message after another. */
  internal fun stepBack() { if (waiting.items.isNotEmpty()) main.post { showNext() } }

  private fun showNext() {
    if (CriticalTakeover.up || host == null || wm == null || view != null) return
    val (item, rest, expired) = waiting.next(MonotonicMs.now())
    waiting = rest
    if (expired > 0) Log.w(TAG, "$expired messages waited too long; not shown")
    if (item != null) showInternal(item)
  }

  private fun showInternal(item: NotifyWaiting.Item) {
    val spec = item.spec
    val ctx = host ?: run {
      // Boot race: MqttPublisher may receive a notify before BarWatchService.onServiceConnected
      // has fired. Drop with a log so it's visible in logcat — producers can retry.
      Log.w(TAG, "show() before attach(); dropping payload")
      return
    }
    val wmgr = wm ?: return

    // Cancel any in-flight auto-dismiss before we replace.
    main.removeCallbacks(dismissRunnable)
    onTapCallback = item.onTap
    removeView(wmgr)

    val card = buildCard(ctx, spec)
    // Explicit pixel width (display width minus side insets) — MATCH_PARENT plus
    // CENTER_HORIZONTAL collapses to content-width on TYPE_ACCESSIBILITY_OVERLAY in some
    // configurations, leaving the toast pinned narrow and left-aligned. Pixel width is
    // unambiguous. Standoff from the gravity edge goes on the window via `y`, not on the
    // root view (addView overwrites the root view's layoutParams with the WindowManager
    // params we pass).
    val dm = ctx.resources.displayMetrics
    val sideInsetPx = (24 * dm.density).toInt()
    val standoffPx = (48 * dm.density).toInt()
    val lp =
        WindowManager.LayoutParams(
                dm.widthPixels - 2 * sideInsetPx,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT,
            )
            .apply {
              // Full width: it takes the screen edge away from Home's (draggable) Now Playing
              // card while that shows the YouTube player, so it never lands on the player.
              val bottom = MusicCardAvoidance.notificationAtBottom(
                  spec.position == NotifyPayload.Position.BOTTOM, YouTubeMusicEngine.shownIn,
                  MusicHomeCardState.placement.value)
              gravity = Gravity.CENTER_HORIZONTAL or if (bottom) Gravity.BOTTOM else Gravity.TOP
              y = standoffPx
            }

    runCatching { wmgr.addView(card, lp); view = card; current = item }
        .onFailure { Log.w(TAG, "addView failed", it) }

    // Wire taps (whole-card click).
    card.setOnClickListener {
      val cb = onTapCallback
      hideInternal()
      runCatching { cb?.invoke() }
      showNext()
    }

    // Schedule auto-dismiss unless duration is 0 (acknowledgement-required).
    if (spec.durationSec > 0) {
      dismissAt = System.currentTimeMillis() + spec.durationSec * 1000L
      main.postDelayed(dismissRunnable, spec.durationSec * 1000L)
    } else {
      dismissAt = 0
    }

    // Image (if any) fetches in the background and sets when ready.
    spec.image?.let { src ->
      val imageView = card.findViewWithTag<ImageView>(IMAGE_TAG) ?: return@let
      loadImage(src, imageView, card.findViewWithTag(IMAGE_PROBLEM_TAG))
    }
  }

  /** Hide and free the current toast without firing on-tap. Safe to call repeatedly. */
  fun dismiss() {
    main.post { hideInternal(); showNext() }
  }

  // --- internals --------------------------------------------------------------

  private val dismissRunnable = Runnable { hideInternal(); showNext() }

  private fun hideInternal() {
    main.removeCallbacks(dismissRunnable)
    onTapCallback = null
    val wmgr = wm
    if (wmgr != null) removeView(wmgr)
  }

  private fun removeView(wmgr: WindowManager) {
    view?.let { v -> runCatching { wmgr.removeView(v) } }
    view = null
    current = null
  }

  // --- view building ----------------------------------------------------------

  private const val IMAGE_TAG = "notify_image"
  private const val IMAGE_PROBLEM_TAG = "notify_image_problem"

  private fun buildCard(ctx: Context, spec: NotifyPayload): View {
    val d = ctx.resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()

    // Root view's layoutParams are overwritten by the WindowManager.LayoutParams passed to
    // addView, so don't bother setting margins or width here — the window's pixel width and
    // y-standoff (set in showInternal) are the source of truth for size and position.
    val card =
        LinearLayout(ctx).apply {
          orientation = LinearLayout.HORIZONTAL
          gravity = Gravity.CENTER_VERTICAL
          setPadding(dp(16), dp(12), dp(16), dp(12))
          background =
              GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(16).toFloat()
                setColor(0xE6101010.toInt()) // ~90% opaque near-black, matches launcher overlays
              }
        }

    if (spec.image != null) {
      val img =
          ImageView(ctx).apply {
            tag = IMAGE_TAG
            scaleType = ImageView.ScaleType.CENTER_CROP
            background =
                GradientDrawable().apply {
                  shape = GradientDrawable.RECTANGLE
                  cornerRadius = dp(8).toFloat()
                  setColor(0x33FFFFFF) // placeholder until the bitmap loads
                }
            clipToOutline = true
          }
      val imgLp = LinearLayout.LayoutParams(dp(80), dp(80))
      imgLp.setMargins(0, 0, dp(12), 0)
      // The reason takes the empty picture's place, in the message's own colour.
      val problem =
          TextView(ctx).apply {
            tag = IMAGE_PROBLEM_TAG
            visibility = View.GONE
            gravity = Gravity.CENTER
            setTextColor(0xFFCCCCCC.toInt())
            textSize = 12f
            setPadding(dp(4), 0, dp(4), 0)
          }
      val frame = FrameLayout(ctx)
      val fill = FrameLayout.LayoutParams.MATCH_PARENT
      frame.addView(img, FrameLayout.LayoutParams(fill, fill))
      frame.addView(problem, FrameLayout.LayoutParams(fill, fill))
      card.addView(frame, imgLp)
    }

    val textColumn =
        LinearLayout(ctx).apply {
          orientation = LinearLayout.VERTICAL
          val lp =
              LinearLayout.LayoutParams(
                  0,
                  LinearLayout.LayoutParams.WRAP_CONTENT,
                  1f,
              )
          layoutParams = lp
        }

    if (spec.title.isNotEmpty()) {
      textColumn.addView(
          TextView(ctx).apply {
            text = spec.title
            setTextColor(Color.WHITE)
            textSize = 16f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
          })
    }
    if (spec.message.isNotEmpty()) {
      textColumn.addView(
          TextView(ctx).apply {
            text = spec.message
            setTextColor(0xFFCCCCCC.toInt())
            textSize = 14f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            if (spec.title.isNotEmpty()) {
              val lp = layoutParams as? LinearLayout.LayoutParams ?: LinearLayout.LayoutParams(
                  LinearLayout.LayoutParams.MATCH_PARENT,
                  LinearLayout.LayoutParams.WRAP_CONTENT,
              )
              lp.topMargin = dp(2)
              layoutParams = lp
            }
          })
    }
    card.addView(textColumn)
    return card
  }

  // --- image loading ----------------------------------------------------------

  private fun loadImage(source: String, target: ImageView, problem: TextView) {
    fun say(text: String) {
      problem.text = text
      problem.visibility = View.VISIBLE
    }
    val image = NotifySources.image(source) ?: run {
      Log.w(TAG, "image refused: not from the household")
      say(NotifyImage.BLOCKED)
      return
    }
    HouseholdFetch.execute {
      val bitmap = runCatching {
        when (image) {
          is NotifySources.Source.Remote ->
              decodeSampled(HouseholdFetch.bytes(image.url, IMAGE_MAX_BYTES, IMAGE_BUDGET_MS))
          is NotifySources.Source.Inline ->
              decodeSampled(Base64.decode(image.uri.substringAfter(','), Base64.DEFAULT))
          else -> null
        }
      }.onFailure { Log.w(TAG, "image failed: ${it.javaClass.simpleName}") }
      main.post {
        val ready = bitmap.getOrNull()
        if (ready != null) runCatching { target.setImageBitmap(ready) } else say(NotifyImage.problem(bitmap.exceptionOrNull()))
      }
    }
  }

  /**
   * Decode [bytes] so both edges land at or under [NotifyImage.MAX_EDGE_PX], or null when it isn't a
   * picture or is too large to try. Two passes: the header first, then the pixels at the sampled size.
   * Non-optional on Gen-1 Portal+: full-res decode of a 4K snapshot will OOM.
   */
  private fun decodeSampled(bytes: ByteArray): Bitmap? {
    val header = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, header)
    val sample = NotifyImage.sampleSize(header.outWidth, header.outHeight) ?: return null
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
  }
}
