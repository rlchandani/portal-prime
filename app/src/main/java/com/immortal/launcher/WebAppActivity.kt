/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.annotation.SuppressLint
import android.content.Intent
import org.json.JSONObject
import android.os.Bundle
import android.os.Build
import android.os.SystemClock
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.doOnAttach
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * A fullscreen kiosk WebView for web apps that have no installable client on the Portal
 * (no GMS — so e.g. YouTube Music runs as its PWA instead). Generic on purpose: the URL and
 * label come from the launch Intent, so any future web-app tile reuses this Activity.
 *
 * - Media playback without a user gesture (it's a music player on a wall display).
 * - Desktop-ish viewport (wide viewport + overview) so responsive PWAs pick their tablet layout.
 * - DOM storage on → the site keeps its login/session across launches (default WebView cookie
 *   persistence applies).
 * - Back navigates the page history first; only exits when the page can't go back.
 * - The WebView instance is retained across pause/resume; audio keeps playing until destroy.
 * - A link that needs another app stays here and says so; no app is ever started from a page ([WebAppLinks]).
 * - A page whose render process dies leaves "This page stopped" here instead of ending the launcher ([WebAppCrashPolicy]).
 */
class WebAppActivity : ComponentActivity() {

  companion object {
    private const val TAG = "ImmortalWebApp"
    const val EXTRA_URL = "url"
    /** YouTube Music's PWA — the Music tile's target. */
    const val URL_YT_MUSIC = "https://music.youtube.com"
    private const val OTHER_APP = "This link needs another app"
  }

  private var web: WebView? = null
  private lateinit var entry: WebAppEntryState
  private var entryUrl: String = URL_YT_MUSIC
  private var loads = 0
  private val contentReveal = WebAppContentRevealGate()
  private lateinit var root: FrameLayout
  private lateinit var opening: LinearLayout
  private lateinit var openingProgress: ProgressBar
  private lateinit var openingTitle: TextView
  private lateinit var errorMessage: TextView
  private lateinit var errorActions: LinearLayout
  private var failedUrl: String? = null
  private val openingGate = WebAppOpeningGate()
  private val crash = WebAppCrashPolicy()
  private val links = WebAppLinks { SystemClock.elapsedRealtime() }
  private var frameCommit: Runnable? = null
  private var drawListener: ViewTreeObserver.OnDrawListener? = null
  private val createWeb = Runnable { createWebAfterFirstFrame() }

  internal fun isGeneratedProbe(): Boolean = WebAppProbe.isProbeUrl(entryUrl) &&
      WebAppProbe.isProbeUrl(web?.url?.substringBefore('#'))

  internal fun generatedProbeSnapshot(callback: (JSONObject?) -> Unit) {
    val view = web
    if (view == null || !isGeneratedProbe() || !hasWindowFocus()) {
      callback(null)
      return
    }
    view.evaluateJavascript("""(() => ({document: window.portalProbeDocument,
        seeded: document.getElementById('probe').value === 'generated marker',
        scrolled: window.scrollY > 100, history: location.hash === '#chapter'}))()""") { raw ->
      if (!isGeneratedProbe() || !hasWindowFocus()) callback(null)
      else {
        val value = runCatching { JSONObject(raw) }.getOrNull()
        val document = value?.opt("document") as? String
        if (document == null || !document.matches(Regex("[a-z0-9-]{1,64}")) ||
            listOf("seeded", "scrolled", "history").any { value.opt(it) !is Boolean }) callback(null)
        else callback(value.put("ok", true).put("active", true).put("probe", true)
            .put("focused", true).put("activityIdentity", System.identityHashCode(this))
            .put("viewIdentity", System.identityHashCode(view)).put("loads", loads))
      }
    }
  }

  internal fun seedGeneratedProbe(): Boolean {
    if (!isGeneratedProbe() || !hasWindowFocus()) return false
    web?.evaluateJavascript("""(() => {document.getElementById('probe').value = 'generated marker';
        window.scrollTo(0, 600); history.pushState({}, '', '#chapter'); return true;})()""", null)
    return true
  }

  @SuppressLint("SetJavaScriptEnabled")
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    // Immersive: this is a kiosk surface — no status/nav chrome (swipe reveals transiently).
    WindowCompat.setDecorFitsSystemWindows(window, false)
    WindowInsetsControllerCompat(window, window.decorView).apply {
      hide(WindowInsetsCompat.Type.systemBars())
      systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }
    val url = intent?.getStringExtra(EXTRA_URL) ?: URL_YT_MUSIC
    entryUrl = url
    entry = WebAppEntryState(url)
    root = FrameLayout(this).apply { setBackgroundColor(Color.rgb(19, 20, 22)) }
    opening = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      gravity = Gravity.CENTER
      setBackgroundColor(Color.rgb(19, 20, 22))
      isClickable = true
      val size = (44 * resources.displayMetrics.density).toInt()
      openingProgress = ProgressBar(context).apply {
        indeterminateTintList = ColorStateList.valueOf(Color.WHITE)
      }
      addView(openingProgress, LinearLayout.LayoutParams(size, size))
      openingTitle = TextView(context).apply {
        text = if (entryUrl == URL_YT_MUSIC) "Opening Music…" else "Opening page…"
        textSize = 28f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
      }
      addView(openingTitle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
          ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(24) })
      errorMessage = TextView(context).apply {
        text = "Check your connection, then try again."
        textSize = 20f
        setTextColor(Color.rgb(180, 183, 190))
        gravity = Gravity.CENTER
        visibility = View.GONE
      }
      addView(errorMessage, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
          ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
      errorActions = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        visibility = View.GONE
        addView(recoveryButton("Back") { finish() }, LinearLayout.LayoutParams(dp(160), dp(64)))
        addView(recoveryButton("Try again") { retryFailedPage() },
            LinearLayout.LayoutParams(dp(200), dp(64)).apply { leftMargin = dp(16) })
      }
      addView(errorActions, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
          ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(28) })
    }
    root.addView(opening, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    setContentView(root)
    WebAppProbe.created(this)
    root.doOnAttach { view ->
      if (Build.VERSION.SDK_INT >= 29 && view.isHardwareAccelerated) {
        val callback = Runnable { root.post { firstFrameReady(true) } }
        frameCommit = callback
        view.viewTreeObserver.registerFrameCommitCallback(callback)
      } else {
        var drawn = false
        val listener = ViewTreeObserver.OnDrawListener {
          if (!drawn) {
            drawn = true
            root.post {
              drawListener?.let { if (root.viewTreeObserver.isAlive)
                root.viewTreeObserver.removeOnDrawListener(it) }
              drawListener = null
              firstFrameReady(false)
            }
          }
        }
        drawListener = listener
        view.viewTreeObserver.addOnDrawListener(listener)
      }
    }

    onBackPressedDispatcher.addCallback(
        this,
        object : OnBackPressedCallback(true) {
          override fun handleOnBackPressed() {
            val w = web
            if (failedUrl != null) finish()
            else if (w != null && w.canGoBack()) w.goBack()
            else {
              isEnabled = false
              onBackPressedDispatcher.onBackPressed()
            }
          }
        })
  }

  private fun firstFrameReady(hardware: Boolean) {
    frameCommit = null
    if (isFinishing || isDestroyed) return
    WebAppOpeningDiagnostics.frameReady(hardware)
    openingGate.frameCommitted()
    root.post(createWeb)
  }

  @SuppressLint("SetJavaScriptEnabled")
  private fun createWebAfterFirstFrame() {
    val foreground = lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
    if (isFinishing || isDestroyed) return
    if (!openingGate.tryStart(foreground) && !crash.tryRestart(foreground)) return
    WebAppOpeningDiagnostics.creationStarting()
    val view = WebView(this).apply {
      setBackgroundColor(Color.BLACK)
      isVerticalScrollBarEnabled = false
      isHorizontalScrollBarEnabled = false
      settings.javaScriptEnabled = true
      settings.domStorageEnabled = true
      settings.mediaPlaybackRequiresUserGesture = false
      settings.loadWithOverviewMode = true
      settings.useWideViewPort = true
      webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
          when (val step = links.step(request.url.toString(), request.isForMainFrame, request.hasGesture())) {
            WebAppLinks.Step.Follow -> return false
            WebAppLinks.Step.Ignore -> if (request.isForMainFrame) staysHere(view, request, tell = false)
            WebAppLinks.Step.Tell -> staysHere(view, request, tell = true)
            is WebAppLinks.Step.Open -> view.post { openInstead(view, step.url) }
          }
          return true
        }
        override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
          super.onPageStarted(view, url, favicon)
          if (view !== web || isFinishing || isDestroyed) return
          if (contentReveal.started(url)) showLoading()
        }
        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
          super.onReceivedError(view, request, error)
          if (view !== web || isFinishing || isDestroyed || !request.isForMainFrame) return
          if (WebAppLoadErrorPolicy.needsAnotherApp(request.isForMainFrame, error.errorCode)) {
            if (contentReveal.crashed()) showProblem(entryUrl, OTHER_APP, "Go back, or try again.")
            return
          }
          // Keep HTTP error bodies and failed subresources under the website's control.
          if (!WebAppLoadErrorPolicy.shouldRecover(request.isForMainFrame, error.errorCode)) return
          val failed = request.url.toString()
          if (!contentReveal.fail(failed, view.url)) return
          if (error.errorCode == ERROR_UNKNOWN) showProblem(failed, "Couldn’t open page", "Try again, or go back.")
          else showProblem(failed, "Couldn’t connect", "Check your connection, then try again.")
        }
        // Unhandled, Android ends the whole app with the page's process, and this app is Home.
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail?): Boolean {
          val crashed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) detail?.didCrash() else null
          Log.w(TAG, "the page's render process is gone (crash=$crashed)") // false: Android took its memory
          pageStopped(view)
          return true
        }
        override fun onPageCommitVisible(view: WebView, url: String?) {
          super.onPageCommitVisible(view, url)
          revealReadyContent(view, url)
        }
        override fun onPageFinished(view: WebView, url: String?) {
          super.onPageFinished(view, url)
          if (view !== web || isFinishing || isDestroyed || url?.substringBefore('#') != view.url?.substringBefore('#')) return
          WebAppOpeningDiagnostics.pageFinished()
          // Retain a readiness fallback for providers which omit commit-visible callbacks.
          revealReadyContent(view, url)
        }
      }
      webChromeClient = WebChromeClient()
    }
    web = view
    root.addView(view, 0, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    // An entry change arriving during first-frame admission uses the latest request.
    loads++
    WebAppOpeningDiagnostics.loadRequested()
    contentReveal.request(entryUrl, view.url)
    view.loadUrl(entryUrl)
  }

  private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

  private fun recoveryButton(label: String, action: () -> Unit): Button = Button(this).apply {
    text = label
    isAllCaps = false
    textSize = 22f
    setTextColor(Color.WHITE)
    background = GradientDrawable().apply {
      setColor(Color.rgb(48, 50, 54))
      cornerRadius = dp(20).toFloat()
    }
    setOnClickListener { action() }
  }

  /** A link for another app was not followed. When it came in place of the page itself, there is no page to stay on. */
  private fun staysHere(view: WebView, request: WebResourceRequest, tell: Boolean) {
    if (view !== web || isFinishing || isDestroyed) return
    if (request.isRedirect && failedUrl == null && opening.visibility == View.VISIBLE) {
      if (contentReveal.crashed()) showProblem(entryUrl, OTHER_APP, "Go back, or try again.")
    } else if (tell && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
      // A page that plays on behind another screen says nothing there.
      Toast.makeText(applicationContext, OTHER_APP, Toast.LENGTH_LONG).show()
    }
  }

  /** The web address that a link for another app names itself. */
  private fun openInstead(view: WebView, url: String) {
    if (view !== web || isFinishing || isDestroyed) return
    // A part of the page that is open never starts a page: nothing would take the loading screen away again.
    if (contentReveal.request(url, view.url, force = failedUrl != null)) showLoading()
    loads++
    WebAppOpeningDiagnostics.loadRequested()
    view.loadUrl(url)
  }

  private fun showLoading() {
    failedUrl = null
    openingProgress.visibility = View.VISIBLE
    openingTitle.text = if (entryUrl == URL_YT_MUSIC) "Opening Music…" else "Opening page…"
    errorMessage.visibility = View.GONE
    errorActions.visibility = View.GONE
    opening.visibility = View.VISIBLE
  }

  private fun showProblem(url: String, title: String, message: String) {
    failedUrl = url
    openingProgress.visibility = View.GONE
    openingTitle.text = title
    errorMessage.text = message
    errorMessage.visibility = View.VISIBLE
    errorActions.visibility = View.VISIBLE
    opening.visibility = View.VISIBLE
  }

  /** [view]'s render process is gone: nothing may be asked of it any more, not even its address. Also comes after onDestroy. */
  private fun pageStopped(view: WebView) {
    val tell = crash.viewGone(current = view === web, closing = isFinishing || isDestroyed)
    if (view === web) web = null
    (view.parent as? ViewGroup)?.removeView(view)
    view.destroy()
    // The address that was asked for: the page it had come to may be what brought it down.
    if (tell && contentReveal.crashed()) showProblem(entryUrl, "This page stopped", "Try again, or go back.")
  }

  private fun retryFailedPage() {
    val url = failedUrl ?: return
    if (isFinishing || isDestroyed) return
    val view = web
    if (view == null) {
      if (crash.askAgain()) openNewView()
      return
    }
    // Force a fresh readiness attempt even when Chromium retains the failed URL.
    contentReveal.request(url, view.url, force = true)
    showLoading() // Hide the buttons synchronously: repeated taps cannot enqueue retries.
    loads++
    WebAppOpeningDiagnostics.loadRequested()
    view.loadUrl(url)
  }

  /** A new view for [entryUrl] in place of the dead one, as soon as this screen is in front. */
  private fun openNewView() {
    showLoading() // Hide the buttons synchronously, as for a failed page.
    root.post(createWeb)
  }

  private fun revealReadyContent(view: WebView, url: String?) {
    if (view !== web || isFinishing || isDestroyed) return
    val ticket = contentReveal.capture(url, view.url) ?: return
    view.postVisualStateCallback(ticket, object : WebView.VisualStateCallback() {
      override fun onComplete(requestId: Long) {
        if (view !== web || isFinishing || isDestroyed || !contentReveal.complete(requestId)) return
        opening.visibility = View.GONE
        WebAppOpeningDiagnostics.contentRevealed()
      }
    })
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    val url = intent.getStringExtra(EXTRA_URL) ?: URL_YT_MUSIC
    // Compare the requested entry, not the current page after redirects/navigation.
    val next = crash.opened(otherAddress = entry.request(url))
    if (next == WebAppCrashPolicy.Opening.NOTHING) return
    entryUrl = url
    if (next == WebAppCrashPolicy.Opening.NEW_VIEW) {
      openNewView()
      return
    }
    // Without a view yet, the one being made takes the latest address.
    web?.let {
      loads++
      if (contentReveal.request(url, it.url, force = failedUrl != null)) showLoading()
      WebAppOpeningDiagnostics.loadRequested()
      it.loadUrl(url)
    }
  }

  override fun onResume() {
    super.onResume()
    web?.onResume()
    if (::root.isInitialized) root.post(createWeb)
  }

  override fun onPause() {
    // Do not pauseTimers(): it affects every WebView in this process, including clocks.
    web?.onPause()
    super.onPause()
  }

  override fun onDestroy() {
    openingGate.destroy()
    contentReveal.destroy()
    if (::root.isInitialized) {
      root.removeCallbacks(createWeb)
      if (Build.VERSION.SDK_INT >= 29) frameCommit?.let {
        if (root.viewTreeObserver.isAlive) root.viewTreeObserver.unregisterFrameCommitCallback(it)
      }
      drawListener?.let { if (root.viewTreeObserver.isAlive)
        root.viewTreeObserver.removeOnDrawListener(it) }
    }
    frameCommit = null
    drawListener = null
    WebAppProbe.destroyed(this)
    // Stop audio and free the renderer when the kiosk actually closes.
    web?.apply {
      stopLoading()
      (parent as? ViewGroup)?.removeView(this)
      destroy()
    }
    web = null
    super.onDestroy()
  }
}
