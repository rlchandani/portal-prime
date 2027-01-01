/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.exifinterface.media.ExifInterface
import java.util.Date
import java.util.concurrent.Executors
import org.json.JSONObject
import com.immortal.launcher.PhotoFrameViews.Companion.MATCH
import com.immortal.launcher.PhotoFrameViews.Companion.WRAP

/** Layout-driven reservations, with no timer and no callback ownership after close. */
internal class GalleryOverlayLayoutObserver(
    private val root: View, private val refresh: () -> Unit,
) : View.OnAttachStateChangeListener, ViewTreeObserver.OnGlobalLayoutListener {
  private var active = false
  private var closed = false
  private var tree: ViewTreeObserver? = null

  init { root.addOnAttachStateChangeListener(this) }

  fun setActive(value: Boolean) {
    if (closed || active == value) return
    active = value
    if (value) attach() else detach()
  }

  private fun attach() {
    if (closed || !active || !root.isAttachedToWindow) return
    val next = root.viewTreeObserver
    if (!next.isAlive) return
    if (tree !== next) {
      detach()
      tree = next
      next.addOnGlobalLayoutListener(this)
    }
    // Bounds may have changed while the host was suspended without another layout on resume.
    onGlobalLayout()
  }

  private fun detach() {
    tree?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(this)
    tree = null
  }

  override fun onGlobalLayout() {
    if (!closed && active && tree?.isAlive == true && root.isAttachedToWindow) refresh()
  }
  override fun onViewAttachedToWindow(v: View) { attach() }
  override fun onViewDetachedFromWindow(v: View) { detach() }

  fun close() {
    if (closed) return
    closed = true
    active = false
    detach()
    root.removeOnAttachStateChangeListener(this)
  }
}

/**
 * The photo-frame UI + update logic, decoupled from any host. Used by both
 * [PhotoDreamService] (the real screensaver) and [PhotoFramePreviewActivity]
 * (an in-app preview you can launch on demand). Reproduces the stock Portal
 * idle screen: full-screen rotating media with a clock / battery / date /
 * weather cluster bottom-left.
 *
 * Source is configurable via [ScreensaverConfig]:
 *  - **default** — the built-in keyless photo feed. This is also the fallback whenever
 *    any other source is unset, empty, or unreachable (e.g. a USB drive was unplugged,
 *    a shared album was unshared). It walks an ordered chain — Unsplash (if a key is
 *    supplied) → Lorem Picsum → Wikimedia Commons featured landscapes → CC0 photos
 *    bundled in the APK — showing the first image it can fetch, so the frame is never
 *    blank even with no network or a third-party outage. See [fetchWebPhoto].
 *  - **folder** — photos and videos from a folder the user picked (internal, SD, or
 *    a USB-C drive), read through the Storage Access Framework.
 *  - **url** — a public share link to an iCloud Shared Album or a Google Photos
 *    shared album. Fetched once on start; the screensaver rotates through the
 *    returned direct image URLs and silently falls back to the default feed if the
 *    album can't be resolved.
 *
 * Weather is Open-Meteo + IP geolocation (both keyless). All network is best-effort.
 */
class PhotoFrameController(
    private val context: Context,
    /** Show the welcome-back overlay when [start] is called (set true for presence-triggered starts). */
    val showWelcome: Boolean = false,
    private val unsplashKey: String = "",
    private val unsplashQuery: String = "nature,landscape,scenic",
    private val weatherRefreshMs: Long = 30 * 60_000L,
    private val calendarRefreshMs: Long = 30 * 60_000L,
    /** Deliberate Photos viewer; Dream/continuation retains tap-to-dismiss. */
    var interactivePreview: Boolean = false,
    /** In-page music photos: no clock/calendar/voice/soundscape or dream handoff. */
    private val photosOnly: Boolean = false,
    /** Scheduled night clock: don't start a photo, calendar, weather or audio pipeline at all. */
    private val nightClockOnly: Boolean = false,
    /** Scheduled night clock in the "Night photo" colour: dim warm photos with a small clock. */
    private val overnightNightPhoto: Boolean = false,
) {
  // The pure screensaver logic and its platform edges (see PhotoFramePorts).
  private val ports = PhotoFrameAndroidPorts(context)
  private val clock: PhotoFrameClock = ports
  private val prefs: PhotoFramePrefs = ports
  private val presence: PhotoFramePresence = ports
  private val decoder: PhotoFrameDecoder<Bitmap> = ports
  private val decodePlan = PhotoFrameDecodePlan(decoder)
  private val schedule = PhotoFrameSchedule(clock)
  private val webChain = PhotoFrameWebChain<Bitmap>(clock::wallMs, { Log.w(TAG, it) })
  private val io = Executors.newSingleThreadExecutor()
  private val sourceDiscoveryDelegate = lazy { SlideshowSourceDiscovery() }
  private val sourceDiscovery get() = sourceDiscoveryDelegate.value
  // Decode-once screen-sized copies of local photos for the engine (see [EngineScaledCache]).
  // Decode/cache edges follow the panel's long edge (2400 on a Portal+, 1472 on a Portal Mini).
  private val photoDisplayLongEdge = PhotoEdges.displayLongEdge(context)
  private val photoDecodeEdge = PhotoEdges.decodeEdge(photoDisplayLongEdge)
  // The copy budget scales off the same long edge: a Portal Mini's smaller copies need a smaller
  // budget to hold the same photo working set (~160 MB stays on the Portal+ it was tuned for).
  private val photoCacheBudgetBytes =
      PhotoEdges.cacheBudgetBytes(photoDisplayLongEdge, EngineScaledCache.BUDGET_BYTES)
  // ProcessCacheDir: the path is resolved once per process (FirstOpenWarmup, off main), not
  // statted again inside the frame Activity's onCreate.
  private val scaledCache = EngineScaledCache(
      java.io.File(ProcessCacheDir.of(context), "ss_scaled"),
      targetEdge = photoDecodeEdge,
      budgetBytes = photoCacheBudgetBytes,
  )
  // A separate single-thread executor for caption work (EXIF read + the reverse-geocode
  // network call), so an 8s geocode lookup can never stall the image-decode pipeline on [io].
  private val metaIo = Executors.newSingleThreadExecutor()
  // Shared-album re-reads wait up to 30 s per reply ([RemoteAlbum]); on [io] that would hold the next photo.
  private val albumIoDelegate = lazy { Executors.newSingleThreadExecutor() }
  private val albumIo get() = albumIoDelegate.value
  private val ui = PausableFrameCallbacks()

  private lateinit var photo: ImageView
  // Second photo layer for crossfade transitions. Sits behind [photo] in the z-order;
  // during a transition the incoming bitmap is loaded here, Ken Burns starts on it, and
  // the two layers swap visibility. After the crossfade completes the roles flip so the
  // next transition always writes the new image into whichever layer is currently behind.
  private lateinit var photoBack: ImageView
  // True when [photoBack] is currently the front (visible) layer and [photo] is the back.
  private var photoBackIsFront = false
  private lateinit var nativeStage: SlideshowStage
  private var galleryOverlayObserver: GalleryOverlayLayoutObserver? = null
  @Volatile private var legacyPhotoLayoutBounds = "{}"
  private val pixelBudget = SlideshowPixelBudget()
  private val photoPause = SlideshowPhotoPause<List<SlideshowPhoto>>(
      onHeldChanged = { photos ->
        pixelBudget.setOwner("userPause", photos.orEmpty().map {
          SlideshowPixelBudget.Entry(it.bitmap, it.bitmap.allocationByteCount.toLong())
        })
      },
      onDiscard = { photos -> photos.forEach { if (!it.bitmap.isRecycled) it.bitmap.recycle() } })
  private val nativeLoaderDelegate = lazy {
    SlideshowLoader(context, pixelBudget, onCancelTransports = { cancelPhotoTransports() }, ui = ui)
  }
  private val nativeLoader get() = nativeLoaderDelegate.value
  private var nativeFilmstrip: FilmstripEngine? = null
  private var hybridFilmstrip: HybridFilmstripHost? = null
  private data class NativeFilmstripInput(val urls: List<String>, val dims: Map<String, Pair<Int, Int>>,
      val headers: Map<String, String>, val warmLocal: Boolean)
  private var nativeFilmstripInput: NativeFilmstripInput? = null
  private var legacyFaceStore: FaceFocusStore? = null
  private var legacyWarmup: LegacySlideshowWarmupGate? = null
  // Main owns both a pending store and the admitted WebView; preparation owns no Android view.
  private val legacyPreparationDelegate = lazy {
    LegacySlideshowPreparation(
        submitWorker = { task -> io.execute { task() } },
        postMain = { task -> ui.post { task() } })
  }
  private val legacyPreparation get() = legacyPreparationDelegate.value
  @Volatile private var legacyEngineRevision = 0L // Main writes; request threads check ownership.
  private var engineLayoutRoot: View? = null
  private var engineLayoutListener: View.OnLayoutChangeListener? = null
  @Volatile private var stopped = false
  private val nativeNavigation = SlideshowNavigation()
  private var nativeStarting = false
  private var afterNativeStartup: (() -> Unit)? = null
  private var videoReady = false
  private var paused = false // User choice; covering the host must never overwrite it.
  @Volatile private var hostActive = true
  private var hostVisible = true
  private var ambientNight = false
  private var quietClock: QuietNightClockView? = null
  private var darkRoomObserver: DarkRoomObserver? = null
  private var nightSettingsReceiver: BroadcastReceiver? = null
  private val revealClockRefresh = ClockRevealRefresh { wallClockMs ->
    if (!photosOnly && faceRendererDelegate.isInitialized())
      faceRenderer.refreshRetainedTime(Date(wallClockMs))
  }
  private val nightTransitionHandler = android.os.Handler(android.os.Looper.getMainLooper())
  private val nightTransition = NightClockTransition(
      nowMs = clock::uptimeMs,
      postDelayed = { task, delay -> nightTransitionHandler.postDelayed(task, delay) },
      removeCallbacks = { task -> nightTransitionHandler.removeCallbacks(task) },
      onReveal = { level ->
        // Photos remain suspended throughout the dissolve, but their clock is already visible.
        if (!ambientNight && hostVisible && !stopped && level < 1f)
          revealClockRefresh.update(clock.wallMs())
        quietClock?.setReveal(level)
        if (level == 0f) quietClock?.visibility = View.GONE
      },
      onSettled = { night ->
        revealClockRefresh.reset()
        quietClock?.setActive(night && hostVisible && !stopped)
        applyHostActive(hostVisible && !night && !stopped)
      })
  /** Hosts apply window-scoped dimming; restoring it never writes the device's global brightness. */
  var onNightClockChanged: ((Boolean) -> Unit)? = null
  val isNightClockShowing: Boolean get() = nightClockOnly || ambientNight
  private var retainedVideoPosition = 0
  private var photoFade: AnimatorSet? = null
  private var nativeFailures = 0
  private lateinit var viewerControls: SlideshowViewerControls
  private lateinit var videoView: SlideshowVideoView

  // tvOS-style slow zoom/pan ("Ken Burns") on the photo layer. Runs over the dwell time and is
  // cancelled/restarted on each advance; only in fill mode (fit/letterbox is "show the whole
  // image", which zooming would crop into). [kenBurnsStyle] cycles the motion so consecutive
  // photos don't all move the same way.
  private var kenBurns: AnimatorSet? = null
  private var kenBurnsBack: AnimatorSet? = null
  private var kenBurnsStyle = 0

  // The "place · date" caption is now a FaceRenderer grid element (so it stacks with the
  // now-playing card instead of overlapping it). This controller still reads the EXIF here
  // (own photos only — local folder / SMB) and pushes it via [FaceRenderer.setCaption].

  // The overlay (clock / date / weather / battery / now-playing) is built and driven by the
  // FaceRenderer from a Face descriptor; this controller owns only the photo/video layer.
  private val faceRendererDelegate: Lazy<FaceRenderer> = lazy {
    FaceRenderer(context, weatherRefreshMs).also {
      it.onTopStackChanged = { calendar.relayout() }
      it.reservedTop = { calendar.shownBottom() }
      it.covered = ::faceCovered
    }
  }
  private val faceRenderer get() = faceRendererDelegate.value
  /** A web page fills the frame, or the dashboard card is up: the clock face is still built, but behind it. */
  private fun faceCovered(): Boolean = webPageActive || dashboard.covers

  // New modes: Split glance's clock panel and the Night photo veil + clock; null until used.
  private var splitPanel: SplitGlancePanel? = null
  private var nightPhotoOverlay: NightPhotoOverlay? = null
  private var nightPhotoOn = false
  /** Split glance in a dark room: its own layout, warm and dimmed ([setSplitNight]). */
  private var splitNightOn = false
  private val splitGlance: Boolean
    get() = PhotoFrameStartPlan.splitGlance(settings, host())
  // Verification-only generated scenes (see ScreensaverTestSource); decided once per start.
  private var testSourceOn = false
  private val testIndex = java.util.concurrent.atomic.AtomicInteger()
  private val testScenes = java.util.Collections.synchronizedMap(
      java.util.WeakHashMap<Bitmap, ScreensaverTestSource.Scene>())

  // The frame's panels over the photos: calendar widget, ambient dashboard, welcome-back overlay.
  private val views = PhotoFrameViews(context)
  private val calendar: PhotoFrameCalendarPanel = PhotoFrameCalendarPanel(context, views, clock, settings = { settings },
      testSource = { testSourceOn }, featureOwnsScreen = { splitGlance || nightPhotoOn }, splitPanel = { splitPanel },
      topStackBottom = { if (faceRendererDelegate.isInitialized()) faceRenderer.topStackBottom() else 0 })
  private val dashboard = PhotoFrameDashboard(context, views, io = { io }, post = { r, d -> ui.postDelayed(r, d) },
      enabled = { settings.ambientDashboard }, nightPhoto = { nightPhotoOn }, linked = ::dashboardCalendar,
      remove = { ui.removeCallbacks(it) }, wallMs = clock::wallMs)
  /** The dashboard card comes up in this show. */
  private var dashboardPlanned = false
  private val welcome = PhotoFrameWelcome(context, views, post = { r, d -> ui.postDelayed(r, d) },
      remove = { ui.removeCallbacks(it) })

  // Ambient soundscape (synthesized) played while the frame is up (fork feature).
  private val soundscape = SoundscapePlayer()
  // AudioTrack release may wait for its render thread. Keep all start/stop calls serialized off main.
  private val soundscapeIoDelegate = lazy { Executors.newSingleThreadExecutor() }
  private val soundscapeIo get() = soundscapeIoDelegate.value

  // Optional contact-free "wave to advance" (Camera2 motion; opt-in, off by default).
  private var gestureCamera: GestureCamera? = null

  private var settings = ScreensaverConfig.Settings()

  // "Photo date" (off by default): capture days by photo URL or path, and which engine photo the last answer is for.
  private val captureDatesDelegate = lazy { PhotoCaptureDates() }
  private val captureDates get() = captureDatesDelegate.value
  /** Files and the NAS are asked for their data here, never on [metaIo]: it also fetches the weather. */
  private val photoReadsDelegate = lazy { PhotoReadLane(clock::uptimeMs) }
  private val photoReads get() = photoReadsDelegate.value
  private val showsPhotoDate get() = settings.photoDate && !photosOnly
  @Volatile private var enginePhotosTurn = 0

  // Local-folder playback state.
  private var localMode = false
  private var playlist: List<MediaItem> = emptyList()
  private var localDeckKeys: List<String> = emptyList()
  /** Photos a phone shared, spliced into [playlist]: not in the source, so a refresh must not drop them. */
  private var sharedPaths: Set<String> = emptySet()
  private var localIndex = -1
  private var localImageFailStreak = 0
  // Bumped on every advance so a slow image-decode or an old video's completion
  // callback can tell it's been superseded and bow out.
  @Volatile private var gen = 0

  // Remote playback state (iCloud / Google Photos shared albums, or an Immich server).
  private var remoteMode = false
  private var remoteUrls: List<String> = emptyList()
  private var remoteIndex = -1
  private var remoteFailStreak = 0
  // Shared-album signed image URLs (iCloud/Google) expire over time. When a whole loop of
  // downloads fails we re-mint fresh URLs and keep playing instead of dropping to the built-in
  // feed; [remoteReresolveStreak] caps consecutive re-resolves so a genuine outage still settles
  // on the fallback rather than re-fetching forever. [remoteReresolving] guards against
  // overlapping re-fetches.
  private var remoteReresolveStreak = 0
  private val remoteRecovery = SlideshowRecoveryIntent()
  private val remoteReresolving get() = remoteRecovery.resolving
  // Auth headers sent with each remote fetch (image download or video stream) — empty for
  // public shares, the x-api-key for Immich. Applied in [advanceRemote]/[downloadBitmap]/
  // [showRemoteVideo].
  private var remoteHeaders: Map<String, String> = emptyMap()
  // The subset of [remoteUrls] that are videos (Immich with "Play videos" on); these stream
  // through the VideoView instead of the bitmap download. See [showRemoteVideo].
  private var remoteVideos: Set<String> = emptySet()
  // Optional custom fetcher for the remote path: when set (SMB), each "url" is fetched through
  // this instead of an HTTP download, so SMB reuses all the remote advance/tick/fallback logic.
  private var remoteFetch: ((String, Int) -> Bitmap?)? = null
  private var smbSource: SmbSource? = null
  // On-device media cache for stable-URL HTTP sources (Immich, WebDAV): images are stored as
  // fetched, videos as 1200x800 derivatives, so each asset is pulled from the server once and
  // then replayed from local storage on every loop. Null unless such a source is active. A
  // background worker on [transcodeIo] warms the video cache ahead of playback. See
  // [enableMediaCache]/[fetchRemoteImage]/[schedulePrefetch].
  private var mediaCache: MediaCache? = null
  private var transcoder: VideoTranscoder? = null
  private val transcodeIo = Executors.newSingleThreadExecutor()
  @Volatile private var prefetchRunning = false
  // Set when a prefetch pass finds the cache out of room, so later misses don't spawn a worker
  // (and log) just to rediscover that every ~30s. Cleared when a corrupt entry is deleted (space
  // freed); resets with the controller each dream session.
  @Volatile private var prefetchFull = false
  // Web-page source: a fullscreen WebView that owns the whole frame (the page brings its own
  // clock/widgets, so the photo layer and Immortal overlay are skipped).
  @Volatile private var webView: android.webkit.WebView? = null
  private var legacyRemoteImages: EngineRemoteImageCache? = null // Main owns retirement.
  private var legacyRemoteTransports: EnginePhotoTransports? = null

  // Web-feed history so swipes can go back as well as forward.
  private val history = ArrayList<Bitmap>() // Classic retains its original history policy.
  private val nativeHistory = ArrayList<SlideshowPhoto>()
  private val photoIdentities = java.util.WeakHashMap<Bitmap, String>()
  private var index = -1
  private val transport = PhotoFrameTransport { stopped }
  // The built-in feed's sources (see [fetchWebPhoto]).
  private val webFeed = PhotoFrameWebFeed(context, transport, clock, unsplashKey, unsplashQuery,
      download = { url, generation -> downloadBitmap(url, generation = generation) },
      decodeStream = { decodeBoundedStream(it) }, testSource = { testSourceOn }, testPhoto = ::nextTestPhoto)

  /** A photo (or video, or web page) has fully faded in since [start]; hosts may rest the frame from then on. */
  var photoShown = false
    private set
  /** Called once, on main, when [photoShown] turns true. */
  var onFirstPhoto: (() -> Unit)? = null

  private fun markPhotoShown() {
    if (photoShown || stopped) return
    photoShown = true
    onFirstPhoto?.invoke()
  }

  /** Host (dream / preview activity) sets this to dismiss the frame on tap. */
  var onExit: (() -> Unit)? = null

  /** Debug/preview override: render this face instead of the built-in classic one. */
  var faceOverride: Face? = null

  // Deterministic gesture from raw down/up deltas (robust to synthetic input
  // that omits MOVE events): clear horizontal swipe = prev/next, clear tap = exit.
  private var downX = 0f
  private var downY = 0f
  private var webPageActive = false
  // "Swipe photos" (off by default): built on the first touch while it is on.
  private val swipeDelegate = lazy {
    PhotoFrameSwipe(width = { view.width.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels },
        onFrame = { view.postOnAnimation(it) }, follow = ::followSwipe, release = ::releaseSwipe,
        later = { task, delay -> view.postDelayed(task, delay) }, forget = { view.removeCallbacks(it) })
  }
  private val swipesPhotos get() = settings.swipePhotos && !photosOnly

  /** Hosts forward their touch events here. */
  fun onTouch(ev: MotionEvent) {
    // Meta can stop the Dream before ACTION_UP arrives. An in-progress touch is user
    // interaction, so recovery must not reopen photos between finger-down and dismissal.
    if (!photosOnly && ev.actionMasked == MotionEvent.ACTION_DOWN) presence.touched(clock.wallMs())
    if (isNightClockShowing) {
      if (ev.actionMasked == MotionEvent.ACTION_UP && PhotoFrameGesture.isTap(ev.x - downX, ev.y - downY)) onExit?.invoke()
      if (ev.actionMasked == MotionEvent.ACTION_DOWN) { downX = ev.x; downY = ev.y }
      return
    }
    if (webPageActive) {
      webView?.dispatchTouchEvent(ev)
      return
    }
    // While the timer alarm is showing, the slide-to-stop owns the touch stream.
    if (faceRenderer.handleAlarmTouch(ev)) { cancelSwipe(); return }
    // A tap on the now-playing card opens its walk-up controls instead of exiting the frame.
    if (!welcome.visible && faceRenderer.handleMusicCardTouch(ev)) { cancelSwipe(); return }
    if (swipesPhotos && !welcome.visible) { swipeDelegate.value.touch(ev); return }
    when (ev.actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        downX = ev.x
        downY = ev.y
      }
      MotionEvent.ACTION_UP -> {
        val dx = ev.x - downX
        val dy = ev.y - downY
        // A tap while the welcome overlay is showing dismisses it early
        // rather than exiting the screensaver.
        if (welcome.visible && PhotoFrameGesture.isTap(dx, dy)) {
          welcome.dismiss()
          return
        }
        when (PhotoFrameGesture.classify(dx, dy)) {
          PhotoFrameGesture.Kind.NEXT -> next()
          PhotoFrameGesture.Kind.PREVIOUS -> prev()
          PhotoFrameGesture.Kind.TAP -> tapped()
          PhotoFrameGesture.Kind.NONE -> Unit
        }
      }
    }
  }

  private fun tapped() {
    if (interactivePreview && nativePhotoMode) viewerControls.toggle() else onExit?.invoke()
  }

  private fun cancelSwipe() { if (swipeDelegate.isInitialized()) swipeDelegate.value.cancel() }

  /** The page moves its own photos (never the native filmstrip, which the page doesn't draw). */
  private val swipePage: android.webkit.WebView? get() = webView?.takeIf { engineActive && nativeFilmstrip == null }

  /** With animations turned off nothing follows the finger; letting go still changes the photo. */
  private fun followSwipe(share: Float) {
    if (stopped || !hostActive) return
    if (android.os.Build.VERSION.SDK_INT >= 26 && !android.animation.ValueAnimator.areAnimatorsEnabled()) return
    val page = swipePage
    when {
      page != null -> bridge(page).run(PhotoFrameEngineScript.swipe(share))
      // The native styles decode the next photo only when asked, so the one on screen gives a little.
      nativePhotoMode && !splitGlance -> {
        nativeStage.animate().cancel()
        nativeStage.translationX = PhotoSwipeTracker.give(share) * nativeStage.width
      }
    }
  }

  private fun releaseSwipe(end: PhotoSwipeTracker.End) {
    if (stopped) return
    if (end.kind == PhotoFrameGesture.Kind.TAP) { tapped(); return }
    val page = swipePage
    if (end.followed && page != null) {
      bridge(page).run(PhotoFrameEngineScript.swipeEnd(end.kind, end.speed))
      return
    }
    if (end.followed && nativeStage.translationX != 0f)
        nativeStage.animate().translationX(0f).setDuration(SWIPE_BACK_MS).start()
    when (end.kind) {
      PhotoFrameGesture.Kind.NEXT -> next()
      PhotoFrameGesture.Kind.PREVIOUS -> prev()
      else -> Unit
    }
  }

  val view: View by lazy {
    val construction = FramePerformanceCapture.beginSlideshowWork(SlideshowWorkStage.VIEW_BUILD)
    try { buildUi() } finally { construction?.finish() }
  }
  private var nativePhotoMode = false

  fun start() {
    val startup = FramePerformanceCapture.beginSlideshowWork(SlideshowWorkStage.CONTROLLER_START)
    try { startFrame() } finally { startup?.finish() }
  }

  private fun startFrame() {
    stopped = false
    // Guest mode swaps personal photos and the calendar for neutral ones (GuestPolicy); operator
    // performance runs may hold one mode at a fixed interval (the test-source pin).
    settings = PhotoFrameStartPlan.settings(prefs.household(), host(), prefs::testSourcePin)
    val root = view as FrameLayout
    observeNightSettings()
    if (nightClockOnly) {
      markPhotoShown()
      quietClock?.setActive(hostVisible)
      onNightClockChanged?.invoke(true)
      return
    }
    val welcomeCfg = WelcomeConfig.load(context)
    val plan = PhotoFrameStartPlan.plan(settings, host(), prefs, welcomeCfg.enableTts)
    // Verification builds only: generated scenes replace every configured (household) source.
    testSourceOn = plan.testSource
    dashboardPlanned = plan.dashboard
    if (testSourceOn) Log.i(TAG, "screensaver test source active: generated scenes only")
    if (plan.darkRoomSensor) {
      darkRoomObserver = DarkRoomObserver(context, settings.darkRoomLux.toFloat(),
          onNightChanged = ::setAmbientNight)
      darkRoomObserver?.setActive(hostVisible)
    }
    val source = plan.source
    nativePhotoMode = plan.nativePhotoMode
    if (plan.forcedNight) {
      // Like lights going out: the day frame draws first, then the room turns dark.
      Log.i("ImmortalNight", "dark room forced by the operator test source")
      ui.postDelayed({ setAmbientNight(true) }, ScreensaverTestSource.FORCED_NIGHT_DELAY_MS)
    }
    if (nativePhotoMode) {
      nativeStarting = true
      nativeStage.visibility = View.VISIBLE
      root.setBackgroundColor(SlideshowStage.MATTE)
      // A local bundled image is immediately available while source discovery is underway.
      // It never waits behind calendar/weather requests or a failing network provider.
      nativeLoader.load(
          SlideshowAsset("feed", { webFeed.bundled() }, contentIdentity = true,
              identity = { bitmap -> synchronized(photoIdentities) { photoIdentities.remove(bitmap) } }),
          emptyList(), null, false, false,
          { photos, _ ->
            if (!stopped) {
              if (!localMode && !remoteMode) rememberNativePhoto(photos.first())
              presentNative(photos)
            }
          }, { finishNativeStartup() })
    }
    // Caching off? Reclaim any space a previous "on" session left behind (best-effort, off-thread).
    if (plan.purgeCache) Thread {
      if (!stopped && !prefs.saved().cacheEnabled) MediaCache.purge(context)
    }.apply { name = "slideshow-cache-housekeeping"; start() }
    applyFit()
    if (plan.calendar) {
      refreshCalendar.run()
      calendarTick.run()
    }
    // Build + drive the overlay from the user's selected face ([FaceCatalog]); faceOverride lets
    // the debug preview harness (and the overnight night clock) render a specific face instead.
    when (plan.overlay) {
      PhotoFrameOverlay.SPLIT -> startSplitGlance(root)
      PhotoFrameOverlay.FACE -> faceRenderer.start(faceOverride ?: FaceCatalog.active(context))
      PhotoFrameOverlay.NONE -> Unit
    }
    if (plan.nightPhoto) setNightPhoto(true)
    if (plan.galleryObserver) {
      galleryOverlayObserver?.close()
      galleryOverlayObserver = GalleryOverlayLayoutObserver(root, ::refreshGalleryOverlays).also {
        it.setActive(hostActive)
      }
    }

    if (!photosOnly) watchPhotoPlace()

    // --- fork features layered on top of the Face overlay ---
    // Only spin up TTS when the welcome overlay will actually speak. The greeting uses the
    // Android TTS service selected on the device, keeping any neural engine out-of-process.
    if (plan.speakWelcome) welcome.startVoice(welcomeCfg)

    // Start the ambient soundscape (no-op when set to Off).
    if (plan.soundscape) updateSoundscape()

    // Optional "wave to advance" — wholly guarded; any failure just disables it so the
    // always-on dream process is never put at risk.
    if (plan.gestureWave) resumeGestureCamera()

    // Feed the ambient dashboard's weather, and schedule its cycle (first card after ~45s).
    if (plan.weather) { refreshWeather.run(); watchWeatherPlace() }
    if (plan.dashboard) ui.postDelayed(dashboard.cycle, PhotoFrameStartPlan.DASHBOARD_FIRST_MS)

    if (plan.welcomeOverlay) welcome.show()
    startSource(source, plan.feedRoute)
  }

  /** How this frame is hosted; the face override is read at each start. */
  private fun host() = PhotoFrameHost(photosOnly, nightClockOnly, overnightNightPhoto, showWelcome, faceOverride != null)

  /** Starts [source]'s pipeline: discovery off Main, then the engine, the native deck or the web feed. */
  private fun startSource(source: PhotoFrameSource, feedRoute: PhotoFrameFeedRoute) {
    chosenSource = source to feedRoute
    scheduleSourceRefresh(source)
    when (source) {
      is PhotoFrameSource.WebPage -> {
        // Web-page source takes over the whole frame — no photo feed, no Immortal overlay.
        startWebPage(source.url)
      }
      is PhotoFrameSource.Folder -> {
        io.execute {
          val started = System.nanoTime()
          val list =
              if (LocalMedia.isAccessible(source.path))
                  LocalMedia.enumerate(source.path, source.includeVideo, max = PhotoTurns.FOLDER_PHOTOS)
              else emptyList()
          val more = PhotoTurns.moreThan("folder", list.size, PhotoTurns.FOLDER_PHOTOS, started)
          val ordered = PhotoFrameDeck.ordered(list, source.shuffle)
          val deckKeys = if (ScreensaverConfig.isNativeStage(settings.mode)) {
            ordered.map { localKey(it.path) }
          } else emptyList()
          // Engine mode: each photo's oriented size (header-only) for the orientation-aware mode
          // scheduler in modes.js, junk dropped, the pool bounded ([PhotoFrameDeck.enginePool]).
          val useEngine = ScreensaverConfig.usesEngine(settings.mode)
          val day = PhotoTurns.today()
          val pool = if (useEngine) PhotoFrameDeck.enginePool(PhotoFrameDeck.engineTurn(ordered, source.shuffle, day),
              decodePlan::orientedSize) else null
          ui.post {
            if (stopped) return@post
            if (more) readTurnsSoon()
            if (pool != null && pool.urls.isNotEmpty()) {
              leaveWebFeed()
              startEngine(pool.urls, dims = pool.dims, warmLocalCopies = true)
              engineDeck = PhotoListRefresh.EngineDeck(pool.urls, ordered.mapTo(HashSet()) { "file://" + it.path },
                  day = if (more) null else PhotoFrameDeck.turnDay(source, day))
              return@post
            }
            if (ordered.isNotEmpty()) {
              leaveWebFeed()
              playlist = ordered
              sharedPaths = emptySet()
              localDeckKeys = deckKeys
              localMode = true
              localIndex = -1
              localImageFailStreak = 0
              advanceLocal(+1)
            } else {
              // Folder empty / unreachable → never leave the frame blank.
              startWeb()
            }
          }
        }
      }
      is PhotoFrameSource.SharedAlbum -> {
        val m = context.resources.displayMetrics
        sourceDiscovery.load(
            block = { RemoteAlbum.fetch(source.url, m.widthPixels, m.heightPixels) },
            onResult = { album ->
          val urls = album?.photoUrls.orEmpty()
          ui.post {
            if (stopped) return@post
            if (urls.isNotEmpty()) {
              leaveWebFeed()
              val ordered = PhotoFrameDeck.ordered(urls, source.shuffle)
              // Shared-album URLs are direct https with no auth header, so the WebView engine can
              // load them straight into <img>. Hand off to the engine when a mode is selected.
              // The album keeps refreshing underneath (scheduleEngineAlbumRefresh): photos the
              // user adds in Google Photos / iCloud appear without touching the Portal.
              if (ScreensaverConfig.usesEngine(settings.mode)) {
                startEngine(ordered, authHeaders = album?.headers.orEmpty())
                scheduleEngineAlbumRefresh(source.url, ordered, source.shuffle, album?.headers.orEmpty())
                return@post
              }
              remoteUrls = ordered
              remoteHeaders = album?.headers.orEmpty()
              remoteMode = true
              remoteIndex = -1
              remoteFailStreak = 0
              advanceRemote(+1)
              scheduleRemoteRefresh()
            } else {
              // Album unshared / unreachable → never leave the frame blank.
              startWeb()
            }
          }
        })
      }
      is PhotoFrameSource.Immich -> {
        sourceDiscovery.load(block = {
          val started = System.nanoTime()
          val media =
              ImmichSource.listMedia(source.url, source.key, source.albumId, source.includeVideo, cap = PhotoTurns.IMMICH_PAGE)
                  .orEmpty()
          PhotoTurns.moreThan("Immich", media.size, PhotoTurns.IMMICH_PAGE, started)
          if (!stopped && media.isNotEmpty() && !ScreensaverConfig.usesEngine(settings.mode)) enableMediaCache()
          media
        }, onResult = { discovered ->
          val media = discovered.orEmpty()
          ui.post {
            if (stopped) return@post
            if (media.size >= PhotoTurns.IMMICH_PAGE) readTurnsSoon()
            if (media.isNotEmpty()) {
              leaveWebFeed()
              val ordered = PhotoFrameDeck.ordered(media, source.shuffle)
              // Engine mode: images only (WebView can't play the video URLs), auth via header inject.
              if (ScreensaverConfig.usesEngine(settings.mode)) {
                val urls = PhotoFrameDeck.engineImages(ordered, { it.isVideo }, { it.url })
                if (urls.isNotEmpty()) {
                  startEngine(urls, authHeaders = ImmichSource.authHeaders(source.key))
                  engineDeck = PhotoListRefresh.EngineDeck(urls, urls.toHashSet())
                  return@post
                }
              }
              remoteUrls = ordered.map { it.url }
              remoteVideos = media.filter { it.isVideo }.mapTo(HashSet()) { it.url }
              remoteHeaders = ImmichSource.authHeaders(source.key)
              remoteMode = true
              remoteIndex = -1
              remoteFailStreak = 0
               advanceRemote(+1)
              schedulePrefetch()
            } else {
              // Server unreachable / album empty → never leave the frame blank. Say so: the
              // swap to the built-in feed is otherwise invisible in a user report (issue #142).
              Log.w(TAG, "Immich gave no media (album=${source.albumId ?: "library"}); falling back to built-in feed")
              startWeb()
            }
          }
        })
      }
      is PhotoFrameSource.WebDav -> {
        sourceDiscovery.load(block = {
          val media =
              DavSource.listMedia(source.url, source.user, source.pass, source.includeVideo)
                  .orEmpty()
          if (!stopped && media.isNotEmpty() && !ScreensaverConfig.usesEngine(settings.mode)) enableMediaCache()
          media
        }, onResult = { discovered ->
          val media = discovered.orEmpty()
          ui.post {
            if (stopped) return@post
            if (media.isNotEmpty()) {
              leaveWebFeed()
              val ordered = PhotoFrameDeck.ordered(media, source.shuffle)
              if (ScreensaverConfig.usesEngine(settings.mode)) {
                val urls = PhotoFrameDeck.engineImages(ordered, { it.isVideo }, { it.url })
                if (urls.isNotEmpty()) {
                  startEngine(urls, authHeaders = DavSource.authHeaders(source.user, source.pass))
                  engineDeck = PhotoListRefresh.EngineDeck(urls, urls.toHashSet())
                  return@post
                }
              }
              remoteUrls = ordered.map { it.url }
              remoteVideos = ordered.filter { it.isVideo }.mapTo(HashSet()) { it.url }
              remoteHeaders = DavSource.authHeaders(source.user, source.pass)
              remoteMode = true
              remoteIndex = -1
              remoteFailStreak = 0
               advanceRemote(+1)
              schedulePrefetch()
            } else {
              startWeb()
            }
          }
        })
      }
      is PhotoFrameSource.Smb -> {
        val src =
            SmbSource(
                host = source.host,
                shareName = source.share,
                basePath = source.path,
                user = source.user,
                password = source.pass,
            )
        io.execute {
          val queued = try {
            prepareSlideshowSource(
                source = src,
                prepare = { connected ->
                  val started = System.nanoTime()
                  if (connected.connect()) connected.listImages(PhotoTurns.SHARE_PHOTOS).takeIf { it.isNotEmpty() }?.also {
                    PhotoTurns.moreThan("share", it.size, PhotoTurns.SHARE_PHOTOS, started)
                    enableMediaCache()
                  }
                  else null
                },
                release = ::closeSmbSourceAsync,
                handoff = { connected, paths, discard ->
                  ui.postOwned(Runnable {
                    if (stopped) {
                      discard()
                      return@Runnable
                    }
                    if (paths.size >= PhotoTurns.SHARE_PHOTOS) readTurnsSoon()
                    leaveWebFeed()
                    smbSource?.takeIf { it !== connected }?.let(::closeSmbSourceAsync)
                    smbSource = connected
                    remoteUrls = PhotoFrameDeck.ordered(paths, source.shuffle)
                    remoteFetch = { p, edge -> fetchSmbImage(connected, p, edge) }
                    remoteMode = true
                    remoteIndex = -1
                    remoteFailStreak = 0
                    advanceRemote(+1)
                  }, onDiscard = discard)
                })
          } catch (error: Exception) {
            Log.w(TAG, "SMB startup failed (${error.javaClass.simpleName}); using built-in photos")
            false
          }
          if (!queued && !stopped) ui.post { if (!stopped) startWeb() }
        }
      }
      PhotoFrameSource.DefaultFeed -> {
        // Engine mode + built-in feed: give the engine a batch of keyless Picsum URLs with varied
        // aspect ratios (portraits/landscapes/squares/panos) so every mode has material to work with
        // out of the box, before the user configures their own photo source. Otherwise, classic feed.
        when (feedRoute) {
          PhotoFrameFeedRoute.TEST_SCENES -> startEngineOnTestScenes()
          PhotoFrameFeedRoute.ENGINE -> startEngine(defaultFeedUrls())
          PhotoFrameFeedRoute.WEB -> startWeb()
        }
      }
    }
  }

  /** Render an arbitrary web page fullscreen (Immich Kiosk, a dashboard, …). The page owns the
   *  whole frame; the host's touch handling still gives tap-to-exit. */
  @android.annotation.SuppressLint("SetJavaScriptEnabled")
  private fun startWebPage(url: String) {
    // Dreams dispatch directly to this child; previews forward the stream through onTouch.
    // The document owns swipes, while a short tap retains the frame's exit gesture.
    val wv =
        object : android.webkit.WebView(context) {
          override fun onTouchEvent(event: MotionEvent): Boolean {
            if (isNightClockShowing) {
              this@PhotoFrameController.onTouch(event)
              return true
            }
            when (event.actionMasked) {
              MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                presence.touched(clock.wallMs())
              }
              MotionEvent.ACTION_UP -> {
                if (PhotoFrameGesture.isTap(event.x - downX, event.y - downY)) {
                  onExit?.invoke()
                  return true
                }
              }
            }
            return super.onTouchEvent(event)
          }
        }
    wv.setBackgroundColor(Color.BLACK)
    wv.isVerticalScrollBarEnabled = false
    wv.isHorizontalScrollBarEnabled = false
    wv.overScrollMode = View.OVER_SCROLL_NEVER
    wv.settings.apply {
      javaScriptEnabled = true
      domStorageEnabled = true
      mediaPlaybackRequiresUserGesture = false
      loadWithOverviewMode = true
      useWideViewPort = true
    }
    wv.webViewClient = object : android.webkit.WebViewClient() {
      override fun onPageFinished(v: android.webkit.WebView, url: String) {
        if (!stopped && webView === v) { markPhotoShown(); if (!hostActive) v.onPause() }
      }

      override fun onRenderProcessGone(v: android.webkit.WebView, detail: android.webkit.RenderProcessGoneDetail?) =
          rendererGone(v)

      // The kiosk server down at start left Chromium's "Webpage not available" as the frame for good (found
      // 2026-12-05): try the page again every minute until it loads.
      override fun onReceivedError(v: android.webkit.WebView, request: android.webkit.WebResourceRequest,
          error: android.webkit.WebResourceError) {
        if (!request.isForMainFrame || stopped || webView !== v) return
        Log.w(TAG, "web page failed to load (${error.errorCode}); retrying in ${WEB_PAGE_RETRY_MS / 1000} s")
        ui.postDelayed({ if (!stopped && webView === v) v.reload() }, WEB_PAGE_RETRY_MS)
      }
    } // Keep navigation inside this retained document.

    (view as FrameLayout).addView(wv, FrameLayout.LayoutParams(MATCH, MATCH))
    // pauseTimers() is process-wide; resume any suspension left by an older frame lifecycle.
    wv.resumeTimers()
    wv.onResume()
    webView = wv
    webPageActive = true
    wv.loadUrl(url)
    if (!hostActive) wv.onPause()
  }

  /**
   * Render the photos with the bundled HTML/JS screensaver engine (assets/screensaver) instead of
   * the native crossfade — the premium multi-style modes. [photoUrls] are file:// paths (local
   * folder) or http(s) URLs (Immich/DAV/album/feed). When a source needs auth headers (Immich
   * x-api-key, WebDAV Basic) the WebView's plain <img> loads can't send them, so [authHeaders] are
   * injected by intercepting each request and re-fetching with the headers (see the WebViewClient
   * below). The engine reads the photo list + mode via the injected JS bridge.
   *
   * The engine draws the photos; the Face overlay (clock/weather) stays on top as usual, and
   * tap-to-exit still works because we suppress the WebView's own touch handling.
   */
  @androidx.annotation.MainThread
  @android.annotation.SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
  private fun startEngine(
      photoUrls: List<String>,
      dims: Map<String, Pair<Int, Int>> = emptyMap(),
      authHeaders: Map<String, String> = emptyMap(),
      warmLocalCopies: Boolean = false,
      forceLegacy: Boolean = false,
  ) {
    if (stopped) return
    val links = AlbumLinks().also { engineLinks = it }
    if (BuildConfig.PORTAL_NATIVE_FILMSTRIP && settings.mode == "filmstrip" && !forceLegacy) {
      startNativeFilmstrip(photoUrls, dims, authHeaders, warmLocalCopies, links)
      return
    }
    if (legacyPreparationDelegate.isInitialized()) legacyPreparation.cancel()
    val owner = ++legacyEngineRevision
    legacyWarmup?.close()
    legacyWarmup = null
    legacyFaceStore?.close()
    // Freeze source/bridge inputs without doing cache hydration or JSON work on Main.
    val urls = photoUrls.toList()
    val catalog = EnginePhotoCatalog(urls, owner)
    engineCatalog = catalog
    val dimensions = dims.toMap()
    val headers = authHeaders.toMap()
    val mode = settings.mode
    val intervalSec = settings.intervalSec
    val photoMotion = settings.photoMotion
    val use24 = ImmortalSettings.use24HourClock(context)
    val showDates = showsPhotoDate
    val frozenFetch = remoteFetch
    val faceStore = FaceFocusStore(context.applicationContext).also {
      it.setActive(hostActive && !paused)
      legacyFaceStore = it
    }
    engineActive = true // Preparing is already legacy-owned; do not admit native playback.
    legacyPreparation.request(
        prepare = { current ->
          val preparation = FramePerformanceCapture.beginSlideshowWork(SlideshowWorkStage.METADATA_PREPARATION)
          try {
            LegacySlideshowPreparation.photosJson(urls, dimensions,
                faceStore::focusFor, faceStore::weightFor, current)
          } finally { preparation?.finish() }
        },
        onReady = { photosJson ->
          if (!stopped && owner == legacyEngineRevision && legacyFaceStore === faceStore) {
            val admission = FramePerformanceCapture.beginSlideshowWork(SlideshowWorkStage.WEB_VIEW_ADMISSION)
            try {
              // Keep the previous view owned while metadata prepares. No new WebView exists
              // before admission, so stop/reload cannot strand an unattached allocation.
              retireWebView()
              val construction = FramePerformanceCapture.beginSlideshowWork(SlideshowWorkStage.WEB_VIEW_CONSTRUCTION)
              val wv = try {
                object : android.webkit.WebView(context) {
                  override fun onTouchEvent(event: MotionEvent): Boolean = false
                  override fun performClick(): Boolean = false
                }
              } finally { construction?.finish() }
              // Register immediately so any later bridge/layout/load failure has Main-owned cleanup.
              webView = wv
              if (BuildConfig.DEBUG) android.webkit.WebView.setWebContentsDebuggingEnabled(true)
              val remoteTransports = if (catalog.remote.hasSources)
                EnginePhotoTransports { transport.cancelIo.execute(it) }.also { legacyRemoteTransports = it } else null
              val remoteImages = if (catalog.remote.hasSources) EngineRemoteImageCache(
                  java.io.File(context.cacheDir, "ss_remote/${java.util.UUID.randomUUID()}"),
                  download = { url, target, current ->
                    val generation = transport.generation.get()
                    runCatching {
                      EngineRemoteHttp.download(links.newest(url), headers, USER_AGENT, target, remoteTransports!!) {
                        current() && photoRequestCurrent(generation)
                      }.also { whole ->
                        if (whole) links.downloaded(target.length())
                        // The download still has its own data here; the scaled copy the page shows doesn't.
                        if (whole && showDates) captureDates.readFile(url, target.path)
                      }
                    }.getOrDefault(false)
                  },
                  prepare = { source, edge, current, cancelled ->
                    val format = source.inputStream().use(EnginePhotoContentType::inspect)
                    // Animated sources retain encoded playback. Their pixel residency remains
                    // outside the static-copy budget; never silently flatten a user's animation.
                    if (format.animation) source else scaledCache.prepareForLoad(source.path, edge, current, cancelled)
                  },
                  isActive = { !stopped && hostActive && owner == legacyEngineRevision && webView === wv },
                  onCancel = { remoteTransports?.close() },
              ).also { legacyRemoteImages = it } else null
              wv.setBackgroundColor(Color.BLACK)
              wv.isVerticalScrollBarEnabled = false
              wv.isHorizontalScrollBarEnabled = false
              wv.overScrollMode = View.OVER_SCROLL_NEVER
              wv.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                mediaPlaybackRequiresUserGesture = false
                // Local engine + local photo files: allow file access (same as the flip-clock face WebView).
                allowFileAccess = true
                @Suppress("DEPRECATION")
                allowFileAccessFromFileURLs = true
              }
              // Local misses wait on the request thread for the shared bounded decoder, never Main.
              // Remote authentication and the engine's bundled assets retain their existing path.
              wv.webViewClient =
                  object : android.webkit.WebViewClient() {
                    override fun onPageFinished(v: android.webkit.WebView, url: String) {
                      if (!stopped && webView === v) {
                        FramePerformanceCapture.markSlideshowWork(SlideshowWorkStage.ENGINE_PAGE_FINISHED)
                        applyEnginePlayback(v)
                      }
                    }

                    override fun onRenderProcessGone(
                        v: android.webkit.WebView, detail: android.webkit.RenderProcessGoneDetail?) = rendererGone(v)

                    override fun shouldInterceptRequest(
                        v: android.webkit.WebView,
                        req: android.webkit.WebResourceRequest,
                    ): android.webkit.WebResourceResponse? {
                      val u = req.url
                      if (catalog.local.owns(u.toString()) || catalog.remote.owns(u.toString())) {
                        fun unavailable() = android.webkit.WebResourceResponse("image/jpeg", null,
                            404, "Photo unavailable", emptyMap(), java.io.ByteArrayInputStream(byteArrayOf()))
                        if (stopped || webView !== v || owner != legacyEngineRevision ||
                            !req.method.equals("GET", ignoreCase = true)) return unavailable()
                        val remote = catalog.remote.resolve(u.toString())
                        val local = catalog.local.resolve(u.toString())
                        val file = when {
                          remote != null -> remoteImages?.prepareForLoad(remote.first, remote.second)
                          local != null -> scaledCache.prepareForLoad(local.first, local.second)
                          else -> null
                        } ?: return unavailable()
                        if (stopped || webView !== v || owner != legacyEngineRevision) return unavailable()
                        val stream = runCatching { file.inputStream().buffered() }.getOrNull() ?: return unavailable()
                        val format = runCatching {
                          stream.mark(32); EnginePhotoContentType.inspect(stream).also { stream.reset() }
                        }.getOrElse { stream.close(); return unavailable() }
                        return android.webkit.WebResourceResponse(format.mime, null, stream)
                      }
                      if (headers.isEmpty()) return null
                      val scheme = u.scheme?.lowercase()
                      if (scheme != "http" && scheme != "https") return null
                      if (!req.method.equals("GET", ignoreCase = true)) return null
                      // Auxiliary non-photo image requests keep their existing behavior, but no
                      // longer allocate an unbounded byte array or bypass transport cancellation.
                      val generation = transport.generation.get()
                      val bytes = runCatching { downloadBytes(u.toString(), headers, generation) }.getOrNull()
                          ?: return android.webkit.WebResourceResponse("image/jpeg", null,
                              404, "Photo unavailable", emptyMap(), java.io.ByteArrayInputStream(byteArrayOf()))
                      val mime = when {
                        u.toString().endsWith(".png", true) -> "image/png"
                        u.toString().endsWith(".webp", true) -> "image/webp"
                        u.toString().endsWith(".gif", true) -> "image/gif"
                        else -> "image/jpeg"
                      }
                      return android.webkit.WebResourceResponse(mime, "utf-8", java.io.ByteArrayInputStream(bytes))
                    }
                  }
              // Forward the engine's JS console to logcat (tag "ImmortalEngine") — the WebView was a black box
              // before (no console reached a bug report), which made field diagnosis impossible.
              wv.webChromeClient =
                  object : android.webkit.WebChromeClient() {
                    override fun onConsoleMessage(m: android.webkit.ConsoleMessage): Boolean {
                      Log.i("ImmortalEngine", "${m.message()} @${m.sourceId()}:${m.lineNumber()}")
                      return true
                    }
                  }
              val hybrid = if (BuildConfig.PORTAL_NATIVE_FILMSTRIP && mode == "shuffle" && !forceLegacy) {
                HybridFilmstripHost(view as FrameLayout,wv,catalog.urls,intervalSec.toLong()*1000,
                    decode={ url,edge ->
                      decodeNativeFilmstrip(url, edge, headers, frozenFetch, links)
                    },
                    isCurrent={ !stopped && owner == legacyEngineRevision && webView === wv && legacyFaceStore === faceStore },
                    liftOverlays={
                      runCatching { faceRenderer.view.bringToFront() }
                      calendar.bringToFront()
                      dashboard.bringToFront()
                      welcome.bringToFront()
                    }).also {
                  hybridFilmstrip = it
                  it.setHostActive(hostActive)
                  it.setPaused(paused)
                }
              } else null
              val warmup = LegacySlideshowWarmupGate(
                  postMain = { task -> ui.post { task() } },
                  isCurrent = { !stopped && owner == legacyEngineRevision &&
                      legacyFaceStore === faceStore && engineActive && webView === wv },
                  mayRun = { hostActive && !paused },
                  startWarm = { faceStore.startWarmUp(catalog.urls.toList(), headers, links::newest) },
              ).also { legacyWarmup = it }
              val liveFocus = LegacyPhotoFocusBridge(catalog.urls,
                  isCurrent = { !stopped && owner == legacyEngineRevision &&
                      legacyFaceStore === faceStore && engineActive && webView === wv },
                  cachedMetadata = faceStore::cachedMetadata)
              val styleReporter = SlideshowStyleReporter(
                  host = when (context) {
                    is PhotoFramePreviewActivity -> SlideshowStyleHost.PREVIEW
                    is PhotoDreamService -> SlideshowStyleHost.DREAM
                    else -> SlideshowStyleHost.UNKNOWN
                  },
                  prepare = { host, style ->
                    FramePerformanceCapture.prepareSlideshowStyleReport(host, style) {
                      if (style == SlideshowStyle.FILMSTRIP && hybrid?.hasActiveNative == true) null
                      else SlideshowLayerObservation(wv.layerType, wv.isHardwareAccelerated,
                          wv.isAttachedToWindow, wv.width, wv.height)
                    }
                  },
                  postMain = { task -> ui.post { task() } },
                  isCurrent = { !stopped && owner == legacyEngineRevision && legacyFaceStore === faceStore &&
                      engineActive && webView === wv && hostActive && !paused })
              wv.addJavascriptInterface(
                  object {
                    @android.webkit.JavascriptInterface
                    fun reportPresentedStyle(modeId: String) {
                      styleReporter.receive(modeId)
                      ui.post { if (owner == legacyEngineRevision && webView === wv) enginePresented() }
                      // The scheduler reports only after its decoded scene is promoted.
                      // Warming is independent of optional diagnostics being enabled.
                      if (SlideshowStyle.fromWire(modeId) != null) warmup.presented()
                    }
                    @android.webkit.JavascriptInterface fun supportsNativeFilmstrip(): Boolean = hybrid != null
                    @android.webkit.JavascriptInterface fun prepareNativeFilmstrip(token: String, idsJson: String): Boolean =
                        hybrid?.prepare(token,idsJson) ?: false
                    @android.webkit.JavascriptInterface fun nativeFilmstripCommand(token: String, action: String, requestId: Int): Boolean =
                        hybrid?.command(token,action,requestId) ?: false
                    @android.webkit.JavascriptInterface fun promoteNativeFilmstrip(incoming: String, outgoing: String, handoffId: Int): Boolean =
                        hybrid?.promote(incoming,outgoing,handoffId) ?: false
                    @android.webkit.JavascriptInterface fun getPhotos(): String = photosJson
                    @android.webkit.JavascriptInterface
                    fun getPhotoFocus(index: Int): String = liveFocus.read(index)
                    @android.webkit.JavascriptInterface fun getMode(): String = mode
                    // Per-photo dwell (seconds). The engine holds each photo this long instead of its old
                    // hardcoded ~9s step, so the user's interval actually takes effect in engine modes.
                    @android.webkit.JavascriptInterface fun getIntervalSec(): Int = intervalSec
                    @android.webkit.JavascriptInterface fun getPhotoMotion(): Boolean = photoMotion
                    @android.webkit.JavascriptInterface fun getPhotoLayoutBounds(): String = legacyPhotoLayoutBounds
                    @android.webkit.JavascriptInterface fun paperSurfaceChanged(enabled: Boolean) {
                      if (photosOnly) return
                      ui.post {
                        if (!stopped && owner == legacyEngineRevision && webView === wv) {
                          faceRenderer.setPaperPhotoSurface(enabled)
                          refreshGalleryOverlays()
                        }
                      }
                    }
                    @android.webkit.JavascriptInterface fun use24Hour(): Boolean = use24
                    @android.webkit.JavascriptInterface fun wantsPhotosShown(): Boolean = showDates
                    /** The photos now on screen, as numbers in the page's list; none for a wall of photos. */
                    @android.webkit.JavascriptInterface fun photosShown(ids: String) {
                      if (!showDates || ids.length > MAX_SHOWN_IDS) return
                      val shown = ids.split(',').mapNotNull { it.toIntOrNull() }.map { catalog.urls.getOrNull(it) }
                      ui.post { if (!stopped && owner == legacyEngineRevision && webView === wv) showEngineDate(shown) }
                    }
                    // Ready copies or opaque bounded requests; bridge calls never decode or wait.
                    @android.webkit.JavascriptInterface
                    fun scaledUrl(url: String): String = scaledUrlForSize(url, photoDecodeEdge)
                    @android.webkit.JavascriptInterface
                    fun scaledUrlForSize(url: String, edge: Int): String {
                      catalog.remote.urlFor(url, edge)?.let { pending ->
                        return remoteImages?.ready(url, edge)?.let { "file://" + it.absolutePath } ?: pending
                      }
                      val pendingUrl = catalog.local.urlFor(url, edge) ?: return ""
                      val file = FramePerformanceCapture.measureImageResolution { measurement ->
                        scaledCache.resolveForBoundedLoad(url.removePrefix("file://"), edge, measurement)
                      } ?: return pendingUrl
                      return "file://" + file.absolutePath
                    }
                    // Live presence for the engine's people-bias: the deck leans toward photos of
                    // people while someone is actually in front of the frame. Reads the hub fresh
                    // per call (the engine polls at mode-beat cadence, a few times a minute).
                    @android.webkit.JavascriptInterface
                    fun isWatching(): Boolean = PresenceHub.current.presence == Presence.PRESENT
                  },
                  "Android")

              // The engine is the opaque PHOTO layer. Add it on top of the photo ImageViews, then lift the
              // native overlays (clock face, calendar, ambient dashboard, now-playing, welcome) ABOVE it by
              // re-adding them last — so every overlay setting keeps working across engine modes, exactly like
              // the classic renderer, while the WebView stays the opaque base (no home/photo bleed-through in
              // the gaps a mode leaves). The engine's own HTML clock is suppressed (?nativeClock=1) to avoid a
              // double clock — the Face overlay is the single clock everywhere.
              val root = view as FrameLayout
              // Pin the WebView to the root's REAL pixel size, not MATCH. When the engine attaches before
              // the host window's first layout (DreamService does this), a MATCH WebView can get measured
              // at its 256px unmeasured default and keep rendering the page in a narrow left strip with
              // the rest black. Explicit pixels now + a layout listener for any later size change.
              fun engineParams(): FrameLayout.LayoutParams =
                  if (root.width > 0 && root.height > 0) FrameLayout.LayoutParams(root.width, root.height)
                  else FrameLayout.LayoutParams(MATCH, MATCH)
              if (coverEngine()) root.addView(wv, 0, engineParams()) else root.addView(wv, engineParams())
              refreshGalleryOverlays()
              val resize = View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, or2, ob ->
                if (!stopped && webView === wv &&
                    ((r - l) != (or2 - ol) || (b - t) != (ob - ot))) {
                  if (root.width > 0 && root.height > 0) wv.layoutParams = engineParams()
                  refreshGalleryOverlays()
                }
              }
              engineLayoutRoot = root
              engineLayoutListener = resize
              root.addOnLayoutChangeListener(resize)
              // Re-stack the overlays above the engine (bringToFront preserves their relative order).
              runCatching { faceRenderer.view.bringToFront() }
              calendar.bringToFront()
              dashboard.bringToFront()
              welcome.bringToFront()
              // Bust the WebView cache on app UPDATES by versioning the asset URL (VERSION_CODE bumps each
              // release) rather than clearCache(true) on every start — clearing every start wiped the disk
              // cache during the most latency-sensitive moment of cold start. Same URL within a version keeps
              // normal in-session caching.
              val assetVer =
                  runCatching {
                    @Suppress("DEPRECATION") context.packageManager.getPackageInfo(context.packageName, 0).versionCode
                  }.getOrDefault(0)
              // Resume before loading: dimension measurement, image admission and promotion need JS timers.
              wv.resumeTimers()
              wv.onResume()
              wv.loadUrl(PhotoFrameEngineScript.pageUrl(assetVer, hostActive, paused))
              if (!hostActive) wv.onPause()
              // Cached face hints were read during metadata preparation. New analysis waits for
              // the first decoded scene, leaving page/image startup free of that extra work.
              if (warmLocalCopies) {
                val localPaths = urls.map { it.removePrefix("file://") }
                ui.postDelayed({
                  if (!stopped && owner == legacyEngineRevision && legacyFaceStore === faceStore && webView === wv)
                    scaledCache.warm(localPaths)
                }, ENGINE_WARM_DELAY_MS)
              }
            } finally { admission?.finish() }
          }
        },
        onFailure = { error -> failLegacyEngine(owner, faceStore, error) })
  }

  @androidx.annotation.MainThread
  private fun startNativeFilmstrip(photoUrls: List<String>, dims: Map<String, Pair<Int, Int>>,
      authHeaders: Map<String, String>, warmLocalCopies: Boolean, links: AlbumLinks) {
    val urls = photoUrls.toList()
    val headers = authHeaders.toMap()
    val fetch = remoteFetch
    val decoder: (String, Int) -> Bitmap? = { url, edge ->
      decodeNativeFilmstrip(url, edge, headers, fetch, links)
    }
    val input = NativeFilmstripInput(urls,dims.toMap(),headers,warmLocalCopies)
    nativeFilmstrip?.let {
      nativeFilmstripInput = input
      it.reload(urls,decoder,PresenceHub.current.presence == Presence.PRESENT)
      return
    }
    retireLegacyEngine()
    nativeFilmstripInput = input
    val owner = ++legacyEngineRevision
    val faceStore = FaceFocusStore(context.applicationContext).also {
      it.setActive(hostActive && !paused)
      legacyFaceStore = it
    }
    engineActive = true
    val root = view as FrameLayout
    val stage = FilmstripEngine(context, urls, intervalMs(),
        decode = decoder,
        weight = faceStore::weightFor,
        watching = PresenceHub.current.presence == Presence.PRESENT,
        onAdmitted = {
          if (!stopped && owner == legacyEngineRevision && nativeFilmstrip != null) {
            val host = when (context) {
              is PhotoFramePreviewActivity -> SlideshowStyleHost.PREVIEW
              is PhotoDreamService -> SlideshowStyleHost.DREAM
              else -> SlideshowStyleHost.UNKNOWN
            }
            FramePerformanceCapture.prepareSlideshowStyleReport(host, SlideshowStyle.FILMSTRIP)?.accept()
            nativeFilmstripInput?.let { faceStore.startWarmUp(it.urls, it.headers, engineLinks::newest) }
            enginePresented()
          }
        },
        onFailure = {
          if (!stopped && owner == legacyEngineRevision && nativeFilmstrip != null) {
            val current = nativeFilmstripInput ?: input
            val refresh = engineAlbumPlan
            val newest = engineLinks::newest // The next engine starts with links that still work.
            retireLegacyEngine()
            startEngine(current.urls.map(newest), current.dims, current.headers, current.warmLocal, forceLegacy = true)
            refresh?.let { scheduleEngineAlbumRefresh(it.shareUrl,it.current.map(newest),it.shuffle,it.headers) }
          }
        })
    nativeFilmstrip = stage // Main owns the stage before layout/start can fail.
    if (coverEngine()) root.addView(stage, 0, FrameLayout.LayoutParams(MATCH, MATCH))
    else root.addView(stage, FrameLayout.LayoutParams(MATCH, MATCH))
    runCatching { faceRenderer.view.bringToFront() }
    calendar.bringToFront()
    dashboard.bringToFront()
    welcome.bringToFront()
    stage.setHostActive(hostActive)
    stage.setPaused(paused)
    stage.start()
  }

  @androidx.annotation.MainThread
  private fun failLegacyEngine(owner: Long, faceStore: FaceFocusStore, error: Exception) {
    if (stopped || owner != legacyEngineRevision || legacyFaceStore !== faceStore) return
    Log.w("ImmortalSlideshow", "Legacy metadata/attachment failed: ${error.javaClass.simpleName}")
    retireLegacyEngine()
    // The existing default-photo provider chain is the same fallback used for an empty or
    // unreachable source. Clearing engine ownership makes it visible instead of leaving loading.
    startWeb()
  }

  @androidx.annotation.MainThread
  private fun retireLegacyEngine() {
    if (legacyPreparationDelegate.isInitialized()) legacyPreparation.cancel()
    legacyEngineRevision++
    nativeFilmstrip?.let { stage ->
      nativeFilmstrip = null
      nativeFilmstripInput = null
      if (engineActive) FramePerformanceCapture.markSlideshowWork(SlideshowWorkStage.ENGINE_RETIRED)
      stage.close()
      (stage.parent as? android.view.ViewGroup)?.removeView(stage)
    }
    legacyFaceStore?.close()
    legacyFaceStore = null
    engineAlbumRefresh?.let { ui.removeCallbacks(it) }
    engineAlbumRefresh = null
    engineAlbumPlan = null
    engineCatalog = null
    enginePhotosTurn++
    if (showsPhotoDate && faceRendererDelegate.isInitialized()) faceRenderer.setPhotoDate(null)
    releaseEngineCover()
    retireWebView()
    engineActive = false
  }

  /**
   * A screensaver WebView's renderer died (OOM on a long night). Unhandled, Android kills the whole launcher
   * process, Home and Jarvis with it (found 2026-12-05). Retire the dead view and carry on with native photos.
   * Always true: the view is ours to clean up.
   */
  @androidx.annotation.MainThread
  private fun rendererGone(v: android.webkit.WebView): Boolean {
    Log.w(TAG, "screensaver renderer gone; continuing with native photos")
    if (stopped || webView !== v) { runCatching { (v.parent as? android.view.ViewGroup)?.removeView(v); v.destroy() }; return true }
    if (engineActive) retireLegacyEngine() else retireWebView()
    ownPhotosCrashed = true
    ui.post { startWeb() }
    return true
  }

  @androidx.annotation.MainThread
  private fun retireWebView() {
    legacyRemoteImages?.close()
    legacyRemoteImages = null
    legacyRemoteTransports?.close()
    legacyRemoteTransports = null
    legacyWarmup?.close()
    legacyWarmup = null
    hybridFilmstrip?.close()
    hybridFilmstrip = null
    engineLayoutRoot?.let { root ->
      engineLayoutListener?.let { runCatching { root.removeOnLayoutChangeListener(it) } }
    }
    engineLayoutRoot = null
    engineLayoutListener = null
    val owned = webView
    webView = null
    webPageActive = false
    legacyPhotoLayoutBounds = "{}"
    if (faceRendererDelegate.isInitialized()) faceRenderer.setPaperPhotoSurface(false)
    owned?.let { wv ->
      if (engineActive) FramePerformanceCapture.markSlideshowWork(SlideshowWorkStage.ENGINE_RETIRED)
      runCatching { wv.onPause() }
      runCatching { wv.stopLoading() }
      runCatching { (wv.parent as? android.view.ViewGroup)?.removeView(wv) }
      runCatching { wv.destroy() }
    }
  }

  /** True while the legacy engine is preparing or attached (native navigation stays out). */
  private var engineActive = false

  /** Suspend a retained host without destroying its photo, WebView, or user pause choice. */
  @androidx.annotation.MainThread
  fun setHostActive(value: Boolean) {
    if (hostVisible != value) revealClockRefresh.reset()
    hostVisible = value
    darkRoomObserver?.setActive(value && !stopped)
    quietClock?.setActive(PhotoFrameNight.quietClockActive(value, isNightClockShowing, nightTransition.coversPhotos, stopped))
    if (nightClockOnly) return
    nightTransition.setActive(value && !stopped)
    applyHostActive(PhotoFrameNight.photosActive(value, nightTransition.coversPhotos))
  }

  private fun observeNightSettings() {
    if (photosOnly || nightSettingsReceiver != null) return
    val receiver = object : BroadcastReceiver() {
      override fun onReceive(context: Context?, intent: Intent?) {
        if (!stopped && nightSettingsReceiver === this && intent?.action == NightSettingsChanges.ACTION)
          applyNightSettings(prefs.saved())
      }
    }
    nightSettingsReceiver = receiver
    androidx.core.content.ContextCompat.registerReceiver(context, receiver,
        IntentFilter(NightSettingsChanges.ACTION),
        androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
  }

  /** Update only clock controls; source discovery and the retained media session stay intact. */
  private fun applyNightSettings(fresh: ScreensaverConfig.Settings) {
    val change = PhotoFrameNight.change(settings, fresh)
    settings = change.settings
    if (change.toneChanged) quietClock?.updateTone(fresh.nightClockTone)
    if (change.sensorChanged && !nightClockOnly) {
      darkRoomObserver?.setActive(false)
      darkRoomObserver = null
      if (fresh.darkRoomClock) {
        darkRoomObserver = DarkRoomObserver(context, fresh.darkRoomLux.toFloat(),
            initialNight = ambientNight, onNightChanged = ::setAmbientNight)
        darkRoomObserver?.setActive(hostVisible)
      } else setAmbientNight(false)
    }
    if (change.brightnessChanged && isNightClockShowing) onNightClockChanged?.invoke(true)
  }

  private fun setAmbientNight(value: Boolean) {
    when (PhotoFrameNight.ambient(value, ambientNight, stopped, settings.nightClockTone, nativePhotoMode, splitGlance)) {
      PhotoFrameNight.Ambient.NONE -> return
      PhotoFrameNight.Ambient.NIGHT_PHOTO -> { ambientNight = value; setNightPhoto(value); return }
      PhotoFrameNight.Ambient.SPLIT_DIM -> { ambientNight = value; setSplitNight(value); return }
      PhotoFrameNight.Ambient.QUIET_CLOCK -> Unit
    }
    revealClockRefresh.reset()
    ambientNight = value
    val root = view as FrameLayout
    if (value && quietClock == null) {
      quietClock = QuietNightClockView(context, settings.nightClockTone).also {
        it.setReveal(0f)
        root.addView(it, FrameLayout.LayoutParams(MATCH, MATCH))
      }
    }
    if (value) {
      quietClock?.visibility = View.VISIBLE
      quietClock?.bringToFront()
      quietClock?.setActive(hostVisible)
      applyHostActive(false)
    }
    // Both directions retain the same photo until this finite cover has finished.
    nightTransition.setActive(hostVisible)
    nightTransition.setNight(value)
    onNightClockChanged?.invoke(value)
    Log.i("ImmortalNight", PhotoFrameNight.quietClockLog(value))
  }

  /** Effective renderer state combines external visibility with the ambient clock cover. */
  private fun applyHostActive(value: Boolean) {
    if (stopped || hostActive == value) return
    val now = clock.uptimeMs()
    if (!value) {
      cancelSwipe()
      schedule.suspend(now)
      hostActive = false
      photoPause.setHostActive(false)
      legacyRemoteTransports?.cancelCurrent()
      legacyFaceStore?.setActive(false)
      ui.setActive(false)
      if (videoView.visibility == View.VISIBLE) {
        retainVideoPosition()
        runCatching { videoView.pause() }
      }
      kenBurns?.pause(); kenBurnsBack?.pause(); photoFade?.pause()
      nativeStage.setHostActive(false)
      nativeFilmstrip?.setHostActive(false)
      hybridFilmstrip?.setHostActive(false)
      faceRenderer.setHostActive(false)
      splitPanel?.setHostActive(false)
      runCatching { gestureCamera?.stop() }
      gestureCamera = null
      cancelVideoPrefetchTransport()
      webView?.let { wv ->
        if (engineActive) applyEnginePlayback(wv)
        wv.onPause()
      }
    } else {
      // The callback queue freezes delays. Keep the viewer's pause deadline on that same clock.
      schedule.resume(now)
      hostActive = true
      webView?.let { wv ->
        wv.onResume()
        if (engineActive) applyEnginePlayback(wv)
      }
      nativeStage.setHostActive(true)
      nativeFilmstrip?.setHostActive(true)
      hybridFilmstrip?.setHostActive(true)
      kenBurns?.resume(); kenBurnsBack?.resume(); photoFade?.resume()
      faceRenderer.setHostActive(true)
      splitPanel?.setHostActive(true)
      if (videoView.visibility == View.VISIBLE) {
        // A retained player resumes directly; SlideshowVideoView owns surface-loss recovery.
        retainedVideoPosition = 0
        if (!paused) runCatching { videoView.start() }
      }
      ui.setActive(true)
      photoPause.setHostActive(true)
      if (!photosOnly) calendarTick.run()
      dashboard.followMinute()
      if (!photosOnly && settings.gestureWave) resumeGestureCamera()
      if (remoteMode) schedulePrefetch()
      legacyFaceStore?.setActive(!paused)
    }
    galleryOverlayObserver?.setActive(value)
    updateSoundscape()
  }

  private fun updateSoundscape() {
    if (photosOnly || settings.soundscape == ScreensaverConfig.SOUND_OFF) return
    val shouldPlay = !stopped && hostActive
    soundscapeIo.execute {
      if (shouldPlay && !stopped && hostActive)
        runCatching { soundscape.start(settings.soundscape, settings.soundscapeVolume) }
      else runCatching { soundscape.stop() }
    }
  }

  private fun resumeGestureCamera() {
    if (!hostActive || stopped || gestureCamera != null) return
    runCatching {
      gestureCamera = GestureCamera(context) {
        if (hostActive && !stopped) ui.post { if (hostActive && !stopped) runCatching { next() } }
      }.also { it.start() }
    }
  }

  private fun cancelVideoPrefetchTransport() = transport.cancelVideoPrefetch()

  /** Capture the cached playback position before Android tears down the surface. */
  fun retainVideoPosition() {
    if (stopped || !this::videoView.isInitialized || videoView.visibility != View.VISIBLE) return
    val position = runCatching { videoView.currentPosition }.getOrDefault(0)
    if (position > 0) retainedVideoPosition = position
  }


  /** The engine page's script bridge on [wv]. */
  private fun bridge(wv: android.webkit.WebView) = PhotoFrameWebBridge { script -> wv.evaluateJavascript(script, null) }

  private fun applyEnginePlayback(wv: android.webkit.WebView) {
    bridge(wv).run(PhotoFrameEngineScript.playback(hostActive, paused))
    if (PhotoFrameEngineScript.plays(hostActive, paused)) legacyWarmup?.resume()
  }

  @androidx.annotation.MainThread
  fun stop() {
    stopped = true
    stopPlaceWatch?.invoke()
    stopPlaceWatch = null
    stopPhotoPlaceWatch?.invoke()
    stopPhotoPlaceWatch = null
    splitPanel?.stop()
    nightPhotoOverlay?.setActive(false)
    endCalendarWatch()
    stopReturnWatch?.invoke()
    stopReturnWatch = null
    if (sourceDiscoveryDelegate.isInitialized()) sourceDiscovery.close()
    revealClockRefresh.reset()
    nightTransition.close()
    val receiver = nightSettingsReceiver
    nightSettingsReceiver = null
    receiver?.let { runCatching { context.unregisterReceiver(it) } }
    galleryOverlayObserver?.close()
    galleryOverlayObserver = null
    darkRoomObserver?.setActive(false)
    darkRoomObserver = null
    quietClock?.setActive(false)
    // The host window is departing. Restoring brightness here would briefly brighten a frozen
    // night surface; Android restores the underlying window's own brightness when ours disappears.
    onNightClockChanged = null
    if (legacyPreparationDelegate.isInitialized()) legacyPreparation.close()
    retireLegacyEngine()
    gen++
    nativeStarting = false
    afterNativeStartup = null
    cancelPhotoTransports()
    cancelVideoPrefetchTransport()
    if (nativeLoaderDelegate.isInitialized()) nativeLoader.close()
    photoPause.close()
    if (this::nativeStage.isInitialized) nativeStage.stop()
    clearNativeHistory()
    if (this::viewerControls.isInitialized) viewerControls.stop()
    scaledCache.cancel() // don't keep burning CPU on copies while Home redraws
    dashboard.stop()
    ui.close()
    runCatching { gestureCamera?.stop() }
    gestureCamera = null
    // TTS stop/shutdown is an IPC round-trip to the system TTS service, and soundscape.stop() can
    // block briefly — move both off the main thread so neither delays the exit.
    val ttsRef = welcome.release()
    Thread {
      runCatching { ttsRef?.stop() }
      runCatching { ttsRef?.shutdown() }
    }.start()
    if (soundscapeIoDelegate.isInitialized()) {
      soundscapeIo.execute { runCatching { soundscape.stop() } }
      soundscapeIo.shutdown()
    }
    photoFade?.removeAllListeners()
    photoFade?.cancel()
    photoFade = null
    cancelKenBurns()
    // A departed Classic host must release its drawable/history references too.
    // Rendered pixels may still belong to Android's display list; never recycle them here.
    if (this::photo.isInitialized) photo.setImageDrawable(null)
    if (this::photoBack.isInitialized) photoBack.setImageDrawable(null)
    history.clear()
    if (faceRendererDelegate.isInitialized()) faceRenderer.stop()
    if (this::videoView.isInitialized) videoView.close()
    // Close the SMB connection off-thread (network I/O) before the io executor is killed.
    smbSource?.let(::closeSmbSourceAsync)
    smbSource = null
    io.shutdownNow()
    metaIo.shutdownNow()
    if (albumIoDelegate.isInitialized()) albumIo.shutdownNow()
    if (photoReadsDelegate.isInitialized()) photoReads.close()
    transcodeIo.shutdownNow()
    transport.shutdown() // Drain owned closes; never wait for a network read on the UI thread.
  }

  // --- UI ---------------------------------------------------------------------
  // The photo/video layer lives here; the overlay (clock / widgets / now-playing) is the
  // FaceRenderer's [view], stacked on top from a Face descriptor.
  private fun buildUi(): View {
    val root = FrameLayout(context)
    root.setBackgroundColor(Color.BLACK)
    if (nightClockOnly) {
      quietClock = QuietNightClockView(context, ScreensaverConfig.load(context).nightClockTone)
      root.addView(quietClock, FrameLayout.LayoutParams(MATCH, MATCH))
      return root
    }

    // Back photo layer — sits below [photo]; receives the incoming bitmap during a crossfade.
    photoBack = ImageView(context)
    photoBack.scaleType = ImageView.ScaleType.CENTER_CROP
    photoBack.alpha = 0f
    root.addView(photoBack, FrameLayout.LayoutParams(MATCH, MATCH))

    photo = ImageView(context)
    photo.scaleType = ImageView.ScaleType.CENTER_CROP
    root.addView(photo, FrameLayout.LayoutParams(MATCH, MATCH))
    root.addOnLayoutChangeListener { v, l, t, r, b, ol, ot, or, ob ->
      if (ScreensaverLayout.rotated(or - ol, ob - ot, r - l, b - t)) v.post { relayCompactClassic() }
    }

    videoView = SlideshowVideoView(context)
    videoView.visibility = View.GONE
    root.addView(videoView, FrameLayout.LayoutParams(MATCH, MATCH, Gravity.CENTER))

    // Draw the ready photograph above the SurfaceView's transparent hole until video renders.
    nativeStage = SlideshowStage(context, pixelBudget).apply {
      visibility = View.GONE
      // Re-pair on rotation: the dropped companion becomes the next scene's anchor.
      onCompanionDropped = { anchor, _ -> nativeNavigation.commit(anchor, null) }
      onPresented = {
        finishNativeStartup()
        // Split glance's wordmark follows the photo's accent with the dissolve.
        splitPanel?.setAccent(HearthReadability.accent(currentPhoto?.look?.analysis?.dominant, splitNightOn),
            SlideshowStage.SPLIT_DISSOLVE_MS)
        // Finite native scene admission, only while a bounded capture owns a listener.
        val style = PhotoFrameStagePolicy.reportedStyle(settings.mode)
        if (style != null && !stopped && hostActive && !paused) {
          val host = when (context) {
            is PhotoFramePreviewActivity -> SlideshowStyleHost.PREVIEW
            is PhotoDreamService -> SlideshowStyleHost.DREAM
            else -> SlideshowStyleHost.UNKNOWN
          }
          FramePerformanceCapture.prepareSlideshowStyleReport(host, style)?.accept()
        }
      }
    }
    nativeStage.onFadedIn = ::markPhotoShown
    root.addView(nativeStage, FrameLayout.LayoutParams(MATCH, MATCH))

    if (!photosOnly) {
      root.addView(faceRenderer.view)
      calendar.build(root)
      calendar.onBoundsChanged = { faceRenderer.view.post { faceRenderer.refreshReservedTop() } }
    }

    // Ambient dashboard panel — full-screen glanceable card, hidden until cycled in.
    dashboard.build().also {
      it.visibility = View.GONE
      root.addView(it, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    // Welcome-back overlay — added last so it renders above photos and the Face overlay.
    val welcomeOverlay = welcome.build()
    welcomeOverlay.visibility = View.GONE
    root.addView(welcomeOverlay, FrameLayout.LayoutParams(MATCH, MATCH))
    viewerControls = SlideshowViewerControls(
        context, nativeStage,
        onPrevious = { prev() }, onNext = { next() }, onPause = { setPaused(it) },
        onExit = { onExit?.invoke() },
        onSave = { key, adjustment, callback ->
          nativeLoader.savePosition(key, adjustment) { saved ->
            if (saved) {
              for (at in nativeHistory.indices) {
                if (nativeHistory[at].key == key)
                  nativeHistory[at] = nativeHistory[at].copy(adjustment = adjustment)
              }
            }
            callback(saved)
          }
        },
        onEditingStart = { cancelNativeRequest() },
        currentMode = { settings.mode })
    root.addView(viewerControls, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
    viewerControls.visibility = View.GONE
    return root
  }

  /** Read EXIF date/GPS for a local file off [metaIo], reverse-geocode the place, then publish
   *  the caption — guarded by [gen] so a slow lookup for a superseded photo is dropped. */
  private fun loadCaptionForLocal(path: String, g: Int, pair: Boolean = false, partner: String? = null) {
    if (photosOnly) return
    if (showsPhotoDate) {
      photoReads.submit {
        if (g != gen) return@submit
        val day = captureDates.readFile(path, path)
        val other = if (pair) partner?.let { captureDates.readFile(it, it) } else day
        publishDate(PhotoCaptureDate.shared(listOf(day, other)), day?.let { PhotoCaptureDate.memory(it) }, g,
            runCatching { FreshPhotoStore.badgeFor(context, path) }.getOrNull()) { ExifInterface(path) }
      }
      return
    }
    metaIo.execute {
      val meta = runCatching { PhotoCaption.read(ExifInterface(path), PhotoPlaces.allowed(context)) }.getOrNull()
      publishCaption(meta, g, runCatching { FreshPhotoStore.badgeFor(context, path) }.getOrNull())
    }
  }

  /** Same as [loadCaptionForLocal] but for an SMB file: a fresh read stream feeds EXIF. */
  private fun loadCaptionForSmb(path: String, g: Int, pair: Boolean = false, partner: String? = null) {
    if (photosOnly) return
    val src = smbSource ?: return
    if (showsPhotoDate) {
      photoReads.submit {
        if (g != gen) return@submit
        fun dayOf(photo: String) = captureDates.readStream(photo) { src.openStream(photo) }
        val day = dayOf(path)
        publishDate(PhotoCaptureDate.shared(listOf(day, if (pair) partner?.let(::dayOf) else day)),
            day?.let { PhotoCaptureDate.memory(it) }, g, null) {
          src.openStream(path)?.use { ExifInterface(it) }
        }
      }
      return
    }
    metaIo.execute {
      val meta =
          runCatching { src.openStream(path)?.use { PhotoCaption.read(ExifInterface(it), PhotoPlaces.allowed(context)) } }
              .getOrNull()
      publishCaption(meta, g)
    }
  }

  /**
   * The caption with "Photo date" on: the capture day at once, then the place if "Show where photos were taken" is on
   * too, with the first photo's "years ago today" [memory] above both, as without the date. Each switch decides its
   * own line; [open] is only used, for the location, when the place may be shown.
   */
  private fun publishDate(day: java.time.LocalDate?, memory: String?, g: Int, fresh: String?,
      open: () -> ExifInterface?) {
    val label = day?.let { PhotoCaptureDate.label(it) }
    ui.post { if (g == gen) faceRenderer.setPhotoDate(label, fresh, memory = memory) }
    if (g != gen || !PhotoPlaces.allowed(context)) return
    val meta = runCatching { open()?.let { PhotoCaption.read(it) } }.getOrNull()?.takeIf { it.hasLocation } ?: return
    // Refused once the frame has stopped.
    if (!stopped) metaIo.execute {
      val place = PhotoPlaces.nameFor(context, meta.lat!!, meta.lng!!) ?: return@execute
      ui.post { if (g == gen && PhotoPlaces.allowed(context)) faceRenderer.setPhotoDate(label, fresh, place, memory) }
    }
  }

  /** A web photo (Immich, WebDAV) in a native style: its day when it was read on the way in, else nothing. */
  private fun captionForRemote(url: String, pair: Boolean = false, partner: String? = null) {
    if (!showsPhotoDate) { faceRenderer.setCaption(null, null); return }
    val day = captureDates.known(url)?.day
    val other = if (pair) partner?.let { captureDates.known(it)?.day } else day
    faceRenderer.setPhotoDate(PhotoCaptureDate.shared(listOf(day, other))?.let { PhotoCaptureDate.label(it) })
  }

  /**
   * The engine page put [photos] on screen. A day already read shows at once; otherwise the line stays empty until the
   * photo's own data has been read, so the last photo's date is never left over the next one.
   */
  private fun showEngineDate(photos: List<String?>) {
    val turn = ++enginePhotosTurn
    fun show(day: java.time.LocalDate?) = faceRenderer.setPhotoDate(day?.let { PhotoCaptureDate.label(it) })
    val known = photos.map { url -> url?.let { captureDates.known(it) } }
    if (known.all { it != null }) { show(PhotoCaptureDate.shared(known.map { it?.day })); return }
    show(null)
    photoReads.submit {
      if (turn != enginePhotosTurn) return@submit
      // Only files are opened here. A web photo was read as it arrived, or stays unknown.
      val days = photos.map { url ->
        url?.takeIf { it.startsWith("file://") }?.let { captureDates.readFile(it, it.removePrefix("file://")) }
            ?: url?.let { captureDates.known(it)?.day }
      }
      ui.post { if (!stopped && turn == enginePhotosTurn) show(PhotoCaptureDate.shared(days)) }
    }
  }

  private fun publishCaption(meta: PhotoCaption.Meta?, g: Int) = publishCaption(meta, g, null)

  private fun publishCaption(meta: PhotoCaption.Meta?, g: Int, fresh: String?) {
    if ((meta == null || meta.isEmpty) && fresh == null) {
      ui.post { if (g == gen) faceRenderer.setCaption(null, null) }
      return
    }
    // Resolve the place name on this background thread (network) before touching the UI.
    val place = if (meta?.hasLocation == true) PhotoPlaces.nameFor(context, meta.lat!!, meta.lng!!) else null
    val date = meta?.let { PhotoCaption.formatDate(it.dateMillis) }
    // "On this day": an amber badge when the photo was taken on today's month+day in a prior year.
    // A freshly shared photo's "New from <phone> · just now" uses the same badge for its one turn.
    val memory = meta?.let { m -> PhotoCaption.memoryYears(m.dateMillis)?.let { PhotoCaption.memoryLabel(it) } }
    ui.post { if (g == gen) faceRenderer.setCaption(place?.takeIf { PhotoPlaces.allowed(context) }, date, memory, fresh) }
  }

  private var stopPhotoPlaceWatch: (() -> Unit)? = null

  /** The setting went off, or a guest came: the place on screen goes at once, also while the frame is covered. */
  private fun watchPhotoPlace() {
    stopPhotoPlaceWatch?.invoke()
    stopPhotoPlaceWatch = PhotoPlaces.observe {
      view.post { if (!stopped && !PhotoPlaces.allowed(context)) faceRenderer.hideCaptionPlace() }
    }
  }

  private fun applyFit() {
    // Video gets the same choice via [applyVideoFit], sized per-clip once its dimensions are known.
    // Compact Classic keeps the view FIT_CENTER: under fill [startCompactPan] covers or pans it,
    // under fit it rests whole and still.
    val scaleType =
        if (settings.fit == ScreensaverConfig.FIT_FIT || compactClassic()) ImageView.ScaleType.FIT_CENTER
        else ImageView.ScaleType.CENTER_CROP
    photo.scaleType = scaleType
    if (this::photoBack.isInitialized) photoBack.scaleType = scaleType
  }

  /**
   * Honour the fit setting for the shared [videoView]. The video surface letterboxes inside its
   * own bounds (its onMeasure shrinks to the clip's aspect even with EXACTLY specs), so "fill"
   * can't be a scaleType like the photo layer: instead the view is sized to *cover* the screen
   * (aspect-preserving, the video CENTER_CROP) and the parent clips the overflow. "Fit" — or an
   * unknown clip/screen size — restores match-parent letterboxing.
   */
  private fun applyVideoFit(videoW: Int, videoH: Int) {
    val lp = videoView.layoutParams as FrameLayout.LayoutParams
    val host = videoView.parent as? View
    val cover =
        if (settings.fit == ScreensaverConfig.FIT_FILL)
            videoCoverSize(videoW, videoH, host?.width ?: 0, host?.height ?: 0)
        else null
    lp.width = cover?.first ?: MATCH
    lp.height = cover?.second ?: MATCH
    lp.gravity = Gravity.CENTER
    videoView.layoutParams = lp
  }

  // --- ambient dashboard (fork) -----------------------------------------------

  private val refreshWeather: Runnable = Runnable { askDashboardWeather() }
  // The dashboard is off by default; its weather is then read as rarely as before.
  private val dashboardWeather: FrameWeather = frameWeather(refreshWeather, eager = { dashboardPlanned },
      read = { FrameWeather.Reading.of(Weather.fetch(context)) }, show = { dashboard.weatherText = it?.text.orEmpty() })

  /** The dashboard's next event by the rule of the Today card; private ones are covered already. A guest sees none. */
  private fun dashboardCalendar(): PhotoFrameDashboard.Linked? = when {
    GuestMode.hides(GuestContent.CALENDAR) -> PhotoFrameDashboard.Linked(null)
    !settings.hasCalendarLink -> null
    else -> PhotoFrameDashboard.Linked(TodayNextEvent.of(calendar.agenda.events, clock.wallMs()))
  }

  private fun askDashboardWeather() { if (!stopped) dashboardWeather.ask() }

  private val refreshSplitWeather: Runnable = Runnable { askSplitWeather() }
  private val splitWeather: FrameWeather = frameWeather(refreshSplitWeather, eager = { true },
      read = {
        if (settings.largeWeather) FrameWeather.Reading.of(Weather.fetchToday(context))
        else FrameWeather.Reading.of(Weather.fetch(context))
      }, show = ::showSplitWeather)

  private fun askSplitWeather() { if (!stopped && splitPanel != null) splitWeather.ask() }

  private fun showSplitWeather(reading: FrameWeather.Reading?) {
    if (settings.largeWeather) splitPanel?.setToday(reading?.today, clock.wallMs())
    else splitPanel?.setWeather(reading?.text.orEmpty())
  }

  private fun frameWeather(refresh: Runnable, eager: () -> Boolean, read: () -> FrameWeather.Reading?,
      show: (FrameWeather.Reading?) -> Unit): FrameWeather =
      FrameWeather(weatherRefreshMs, SystemClock::elapsedRealtime, refresh,
          post = { task, delay -> ui.postDelayed(task, delay) }, remove = { ui.removeCallbacks(it) },
          read = { answered ->
            metaIo.execute {
              val answer = FrameWeather.answer(context, SystemClock::elapsedRealtime, read)
              ui.post { if (!stopped) answered(answer) }
            }
          }, show = show, eager = eager)

  private var stopPlaceWatch: (() -> Unit)? = null

  /** A new weather location (chosen here or on another Portal) shows at once, not at the next refresh. */
  private fun watchWeatherPlace() {
    stopPlaceWatch?.invoke()
    val stopWatch = Weather.observePlace {
      ui.post {
        if (!stopped) {
          dashboardWeather.forget()
          askDashboardWeather()
          if (splitPanel != null) splitWeather.forget()
          askSplitWeather()
        }
      }
    }
    stopPlaceWatch = {
      stopWatch()
      dashboardWeather.end()
      splitWeather.end()
    }
  }

  private fun renderCalendar() = calendar.render()

  private fun intervalMs(): Long = PhotoFrameSchedule.intervalMs(settings.intervalSec, nightPhotoOn)

  /** Split glance: the clock panel replaces the face overlay; the calendar feeds "Next". */
  private fun startSplitGlance(root: FrameLayout) {
    faceRendererDelegate.value.view.visibility = View.GONE
    calendar.hide()
    val panel = splitPanel ?: SplitGlancePanel(context, ::faceCovered).also { splitPanel = it }
    if (panel.view.parent == null) root.addView(panel.view, FrameLayout.LayoutParams(WRAP, WRAP))
    panel.setOrbitEnabled(settings.antiBurnIn)
    placeSplitPanel(root.width, root.height)
    root.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> v.post { placeSplitPanel(v.width, v.height) } }
    panel.setHostActive(hostActive)
    panel.start()
    renderCalendar()
    refreshSplitWeather.run()
  }

  private fun placeSplitPanel(width: Int, height: Int) {
    val panel = splitPanel ?: return
    val w = if (width > 0) width else context.resources.displayMetrics.widthPixels
    val h = if (height > 0) height else context.resources.displayMetrics.heightPixels
    val cls = ScreensaverLayout.of(context)
    panel.applyLayoutClass(cls)
    val area = SplitGlancePanel.layout(w, h, context.resources.displayMetrics.density, cls).second
    val lp = (panel.view.layoutParams as? FrameLayout.LayoutParams) ?: FrameLayout.LayoutParams(WRAP, WRAP)
    if (lp.width == area.width && lp.height == area.height && lp.leftMargin == area.left && lp.topMargin == area.top) return
    lp.width = area.width; lp.height = area.height; lp.leftMargin = area.left; lp.topMargin = area.top
    lp.gravity = Gravity.TOP or Gravity.START
    panel.view.layoutParams = lp
  }

  /**
   * Split glance in a dark room (mock: the split layout, dimmed): the panel turns to its warm night
   * ink and the on-screen photo is re-presented through the slow night dissolve with the night veil
   * on its draw, so it dims now instead of at the next photo. The screen's night brightness follows,
   * as for the other night looks, and a tap still leaves the screensaver.
   */
  private fun setSplitNight(value: Boolean) {
    if (splitNightOn == value) return
    splitNightOn = value
    splitPanel?.setNight(value, SlideshowStage.NIGHT_DISSOLVE_MS)
    if (PhotoFrameStagePolicy.representForNightPhoto(nativePhotoMode, stopped, nativeStage.photoCount)) nativeStage.currentPhoto?.let {
      presentNative(listOf(it), automatic = true)
    }
    onNightClockChanged?.invoke(value)
    Log.i("ImmortalNight", PhotoFrameNight.splitNightLog(value))
  }

  /**
   * Night photo: photos keep showing, warm and dim, under a vignette with a small amber clock.
   * Used for the dark-room clock and the overnight clock when the night colour is "photo".
   */
  private fun setNightPhoto(value: Boolean) {
    if (nightPhotoOn == value) return
    nightPhotoOn = value
    val root = view as FrameLayout
    if (value && nightPhotoOverlay == null) nightPhotoOverlay = NightPhotoOverlay(context).also {
      root.addView(it, FrameLayout.LayoutParams(MATCH, MATCH))
    }
    nightPhotoOverlay?.let { overlay ->
      overlay.bringToFront()
      overlay.setActive(value && hostVisible)
      overlay.animate().cancel()
      if (value) {
        overlay.visibility = View.VISIBLE
        overlay.alpha = 0f
        overlay.animate().alpha(1f).setDuration(SlideshowStage.NIGHT_DISSOLVE_MS).start()
      } else overlay.visibility = View.GONE
    }
    val overlays = PhotoFrameStagePolicy.nightPhotoOverlays(value, splitGlance)
    val day = if (overlays.dayVisible) View.VISIBLE else View.GONE
    if (faceRendererDelegate.isInitialized() && overlays.faceFollows) faceRenderer.view.visibility = day
    splitPanel?.view?.visibility = day
    if (overlays.rerenderCalendar) renderCalendar() else calendar.hide()
    // Re-present the photo on screen so it warms (or returns to day) now, through the slow
    // night dissolve, instead of waiting for the next photo.
    if (PhotoFrameStagePolicy.representForNightPhoto(nativePhotoMode, stopped, nativeStage.photoCount)) nativeStage.currentPhoto?.let {
      presentNative(listOf(it), automatic = true)
    }
    onNightClockChanged?.invoke(value)
    Log.i("ImmortalNight", PhotoFrameNight.nightPhotoLog(value))
  }
  private fun isGalleryStyle(): Boolean = PhotoFrameStagePolicy.isGallery(settings.mode)
  private fun analyzePeople(): Boolean = PhotoFrameStagePolicy.keepPeople(settings)

  private fun localKey(path: String): String {
    val file = java.io.File(path)
    return "local:$path:${file.length()}:${file.lastModified()}"
  }

  private fun localAsset(path: String, key: String = localKey(path)): SlideshowAsset =
      SlideshowAsset(key, { edge -> decodeBoundedFile(path, edge) }, {
        decodePlan.orientedSize(path)?.let { it.second > it.first } ?: false
      }, revisionVerified = true,
          identity = { bitmap -> synchronized(photoIdentities) { photoIdentities.remove(bitmap) } })

  private fun remoteKey(url: String): String = "remote:${settings.source}:$url"

  private fun remoteAsset(url: String): SlideshowAsset {
    val headers = remoteHeaders
    val fetch = remoteFetch
    return SlideshowAsset(remoteKey(url), { edge -> fetchRemoteImage(url, edge, headers, fetch) },
        contentIdentity = true,
        identity = { bitmap -> synchronized(photoIdentities) { photoIdentities.remove(bitmap) } })
  }

  private fun deferNativeStartup(action: () -> Unit): Boolean {
    if (!ScreensaverConfig.isNativeStage(settings.mode) || !nativeStarting) return false
    afterNativeStartup = action
    return true
  }

  private fun finishNativeStartup() {
    if (!nativeStarting || stopped) return
    nativeStarting = false
    val action = afterNativeStartup
    afterNativeStartup = null
    if (action != null) ui.post { if (!stopped) action() }
  }

  private fun cancelNativeRequest() {
    gen++
    afterNativeStartup = null
    nativeNavigation.cancelRequest()
    photoPause.cancel()
    if (nativeLoaderDelegate.isInitialized()) nativeLoader.cancel()
    // Editing an old photo must not allow a pending video to take over later.
    if (videoView.visibility == View.VISIBLE) restorePhotoAfterVideo()
  }

  private fun rememberNativePhoto(prepared: SlideshowPhoto) {
    if (nativeHistory.lastOrNull()?.key == prepared.key) nativeHistory[nativeHistory.lastIndex] = prepared
    else {
      while (nativeHistory.size >= 2) nativeHistory.removeAt(0)
      nativeHistory.add(prepared)
    }
    index = nativeHistory.lastIndex
    pixelBudget.setOwner("history", nativeHistory.map {
      SlideshowPixelBudget.Entry(it.bitmap, it.bitmap.allocationByteCount.toLong())
    })
  }

  /** Make decode room for a fresh photo: keep only the one on screen (see [NativeHistoryTrim]). */
  private fun trimNativeHistoryForFreshLoad() {
    val kept = NativeHistoryTrim.forFreshLoad(nativeHistory, index)
    if (kept.size == nativeHistory.size) return
    nativeHistory.clear()
    nativeHistory.addAll(kept)
    index = nativeHistory.lastIndex
    pixelBudget.setOwner("history", nativeHistory.map {
      SlideshowPixelBudget.Entry(it.bitmap, it.bitmap.allocationByteCount.toLong())
    })
  }

  private fun clearNativeHistory() {
    nativeHistory.clear()
    pixelBudget.setOwner("history", emptyList())
    if (ScreensaverConfig.isNativeStage(settings.mode)) index = -1
  }

  private fun measuredNativeOcclusions(): List<Rect> {
    val occupied = if (photosOnly) mutableListOf<Rect>() else faceRenderer.photoOcclusions().toMutableList()
    calendar.occlusion { dp(PhotoFrameStagePolicy.CALENDAR_MARGIN_DP) }?.let(occupied::add)
    return occupied
  }

  private fun refreshGalleryOverlays() {
    if (stopped || !hostActive) return
    if (!photosOnly && faceRendererDelegate.isInitialized()) faceRenderer.refreshPaperPhotoSurface()
    webView?.let { wv ->
      val root = view
      if (root.width > 0 && root.height > 0) {
        val origin = IntArray(2)
        root.getLocationInWindow(origin)
        val bounds = org.json.JSONArray()
        val clocks = if (photosOnly) emptyList() else faceRenderer.photoOcclusions().map { area ->
          SlideshowPresentationPolicy.Bounds(area.left, area.top, area.right, area.bottom)
        }
        val calendarArea = listOfNotNull(calendar.bounds { dp(PhotoFrameStagePolicy.CALENDAR_MARGIN_DP) })
        SlideshowPresentationPolicy.paperOcclusions(origin[0], origin[1], clocks, calendarArea).forEach { area ->
          bounds.put(JSONObject().put("left", area.left).put("top", area.top)
              .put("right", area.right).put("bottom", area.bottom))
        }
        val snapshot = JSONObject().put("width", root.width).put("height", root.height)
            .put("occupied", bounds).toString()
        if (legacyPhotoLayoutBounds != snapshot) {
          legacyPhotoLayoutBounds = snapshot
          bridge(wv).run(PhotoFrameEngineScript.RESIZE)
        }
      }
    }
    if (!isGalleryStyle() ||
        !this::nativeStage.isInitialized || nativeStage.visibility != View.VISIBLE ||
        (this::viewerControls.isInitialized && viewerControls.isEditing)) return
    nativeStage.refreshGalleryOverlays(measuredNativeOcclusions())
  }

  private fun presentNative(photos: List<SlideshowPhoto>, automatic: Boolean = true) {
    if (stopped) return
    enginePhotosTurn++
    if (!photosOnly) faceRenderer.setCaption(null, null)
    nativeStage.visibility = View.VISIBLE
    photo.visibility = View.GONE
    photoBack.visibility = View.GONE
    if (paused) nativeStage.pause() else nativeStage.resume()
    val look = PhotoFrameStagePolicy.presentation(settings, nightPhotoOn, splitGlance, splitNightOn)
    nativeStage.show(photos, look.fill, look.motion, intervalMs(), measuredNativeOcclusions(),
        galleryPrint = look.galleryPrint, gallerySpread = look.gallerySpread, automatic = automatic,
        feature = look.feature, keepPeople = look.keepPeople, style = CompactStagePlan.style(settings.mode),
        wholeAtNight = look.wholeAtNight)
    viewerControls.photoChanged()
    Log.i("ImmortalSlideshow", "ready native scene: photos=${photos.size}, pixels=${photos.sumOf { it.bitmap.width.toLong() * it.bitmap.height }}")
  }

  private fun armHold(task: Runnable, delay: Long = intervalMs()) {
    ui.removeCallbacks(task)
    schedule.arm(delay, hostActive)
    if (!paused && !stopped) ui.postDelayed(task, delay)
  }

  private fun setPaused(value: Boolean) {
    if (paused == value) return
    paused = value
    val presentedHeldPhoto = photoPause.setPaused(value)
    legacyFaceStore?.setActive(hostActive && !value)
    nativeFilmstrip?.setPaused(value)
    hybridFilmstrip?.setPaused(value)
    if (hybridFilmstrip != null) webView?.let(::applyEnginePlayback)
    if (!value && hostActive) legacyWarmup?.resume()
    if (value) {
      schedule.pause(hostActive)
      ui.removeCallbacks(localTick); ui.removeCallbacks(remoteTick); ui.removeCallbacks(rotate)
      nativeStage.pause()
      if (videoView.visibility == View.VISIBLE) runCatching { videoView.pause() }
    } else {
      if (videoView.visibility != View.VISIBLE) nativeStage.resume()
      if (hostActive && videoView.visibility == View.VISIBLE) runCatching { videoView.start() }
      val tick = when { localMode -> localTick; remoteMode -> remoteTick; else -> rotate }
      // A still-decoding photo owns the next advance. Its delivery arms the full dwell.
      if (!presentedHeldPhoto && !photoPause.pending)
        armHold(tick, schedule.resumeDelay())
    }
  }

  fun dispatchViewerControls(event: MotionEvent): Boolean =
      !isNightClockShowing && interactivePreview && nativePhotoMode &&
          viewerControls.dispatchViewerTouch(event)

  fun updatePreviewInteraction(enabled: Boolean) {
    interactivePreview = enabled
    if (!enabled && this::viewerControls.isInitialized) {
      viewerControls.resetInteraction()
      setPaused(false)
    }
  }

  // --- periodic loops ---------------------------------------------------------
  private val calendarTick =
      CalendarMinuteRefresh(
          clock = System::currentTimeMillis,
          cancel = ui::removeCallbacks,
          schedule = { task, delay -> ui.postDelayed(task, delay) },
          refresh = ::renderCalendar)

  private val rotate =
      object : Runnable {
        override fun run() {
          webNext()
          if (!ScreensaverConfig.isNativeStage(settings.mode)) ui.postDelayed(this, intervalMs())
        }
      }

  private val refreshCalendar: Runnable =
      object : Runnable {
        override fun run() {
          ui.removeCallbacks(this) // Asked early: a failed read, or the network is back.
          // Pick up calendar changes pushed over the fleet API (or via in-app
          // settings) without restarting the dream: reload just the calendar fields,
          // leaving the live slideshow state untouched.
          val fresh = prefs.household()
          val changed = PhotoFrameStagePolicy.calendarChanged(settings, fresh)
          if (changed) settings = settings.copy(calendarUrl = fresh.calendarUrl, calendarRange = fresh.calendarRange)
          val url = PhotoFrameStagePolicy.fetchCalendar(settings, testSourceOn, dashboardPlanned)
          calendar.agenda = calendar.agenda.of(url)
          if (changed) renderCalendar()
          val read = ++calendarReads
          if (url != null) {
            metaIo.execute {
              val result = runCatching { CalendarFeed.read(url) }
                  .getOrElse { CalendarFeed.Result(emptyList(), unavailable = true) }
              ui.post { calendarAnswered(read, result) }
            }
          } else {
            endCalendarWatch()
            renderCalendar()
          }
          ui.postDelayed(this, calendarRefreshMs)
        }
      }
  /** The newest calendar read; the answer of an older one is dropped. */
  private var calendarReads = 0
  /** Set while the calendar can't be read; ends the wait for the network. */
  private var stopCalendarWatch: (() -> Unit)? = null

  private fun calendarAnswered(read: Int, result: CalendarFeed.Result) {
    if (stopped || read != calendarReads) return
    // Another calendar was chosen while this read was out.
    if (prefs.household().calendarUrl != settings.calendarUrl) { refreshCalendar.run(); return }
    calendar.agenda = calendar.agenda.after(result)
    renderCalendar()
    if (!calendar.agenda.unavailable) { endCalendarWatch(); return }
    ui.removeCallbacks(refreshCalendar)
    ui.postDelayed(refreshCalendar, calendar.agenda.waitMs(calendarRefreshMs))
    if (stopCalendarWatch == null) stopCalendarWatch = NetworkReturns.listen {
      // Once, however often the network came and went while the host was away.
      ui.removeCallbacks(calendarNetworkBack)
      ui.post(calendarNetworkBack)
    }
  }

  private val calendarNetworkBack = Runnable {
    if (stopped || stopCalendarWatch == null) return@Runnable
    calendar.agenda = calendar.agenda.networkReturned()
    refreshCalendar.run()
  }

  private fun endCalendarWatch() {
    stopCalendarWatch?.invoke()
    stopCalendarWatch = null
  }

  // --- navigation (branches on the active source) -----------------------------
  fun next() {
    if (stopped || webPageActive) return
    if (deferNativeStartup { next() }) return
    viewerControls.cancelEdit()
    if (viewerControls.isEditing) return
    photoPause.beforeManualNavigation(::cancelNativeRequest)
    when {
      nativeFilmstrip != null -> nativeFilmstrip?.next()
      engineActive -> webView?.let { bridge(it).run(PhotoFrameEngineScript.NEXT) }
      localMode -> advanceLocal(+1, automatic = false)
      remoteMode -> advanceRemote(+1, automatic = false)
      else -> webNext(automatic = false)
    }
  }

  fun prev() {
    if (stopped || webPageActive) return
    if (deferNativeStartup { prev() }) return
    viewerControls.cancelEdit()
    if (viewerControls.isEditing) return
    photoPause.beforeManualNavigation(::cancelNativeRequest)
    when {
      nativeFilmstrip != null -> nativeFilmstrip?.previous()
      engineActive -> webView?.let { bridge(it).run(PhotoFrameEngineScript.PREVIOUS) }
      localMode -> advanceLocal(-1, automatic = false)
      remoteMode -> advanceRemote(-1, automatic = false)
      else -> webPrev()
    }
  }

  // --- local folder playback --------------------------------------------------
  private val localTick =
      object : Runnable {
        override fun run() {
          advanceLocal(+1)
        }
      }

  private fun advanceLocal(dir: Int, automatic: Boolean = true) {
    if (stopped) return
    if (deferNativeStartup { advanceLocal(dir, automatic) }) return
    if (viewerControls.isEditing) return
    ui.removeCallbacks(localTick)
    if (playlist.isEmpty()) {
      startWeb(automatic)
      return
    }
    gen++
    // Share to Portal: a photo a phone just shared takes the next automatic turn (spliced in after now).
    // A fresh-photo lookup failure must never stop the slideshow, so it degrades to a normal turn.
    val fresh = if (dir > 0 && automatic && !isNightClockShowing && !presence.hidesPhotos())
      runCatching { FreshPhotoStore.slideshowTurn(context, playlist.map { it.path }, localIndex) }.getOrNull() else null
    if (fresh != null) {
      if (fresh.inserted) {
        playlist = PhotoFrameDeck.splice(playlist, fresh.index, MediaItem(fresh.path, false))
        sharedPaths = sharedPaths + fresh.path
        localDeckKeys = PhotoFrameDeck.splice(localDeckKeys, fresh.index, localKey(fresh.path))
      }
      localIndex = fresh.index
      if (ScreensaverConfig.isNativeStage(settings.mode)) { clearNativeHistory(); nativeNavigation.cancelRequest() }
    } else if (ScreensaverConfig.isNativeStage(settings.mode)) {
      clearNativeHistory()
      localIndex = nativeNavigation.request(dir, localDeckKeys)
    } else localIndex = PhotoFrameDeck.step(localIndex, dir, playlist.size)
    val item = playlist[localIndex]
    if (item.isVideo) showVideo(item.path, gen, automatic) else showLocalImage(item.path, gen, automatic)
  }

  private fun showLocalImage(path: String, g: Int, automatic: Boolean) {
    if (ScreensaverConfig.isNativeStage(settings.mode)) {
      photoPause.requested(automatic)
      val anchor = localIndex
      val partners = PhotoFrameDeck.partnerIndices(anchor, playlist.size)
          .filterNot { playlist[it].isVideo }.map { localAsset(playlist[it].path, localDeckKeys[it]) }
      val nextIndex = PhotoFrameDeck.after(anchor, playlist.size)
      val next = playlist.getOrNull(nextIndex)?.takeUnless { it.isVideo }
          ?.let { localAsset(it.path, localDeckKeys[nextIndex]) }
      nativeLoader.load(localAsset(path, localDeckKeys[anchor]), partners, next,
          PhotoFrameStagePolicy.pairs(settings.mode), analyzePeople(),
          { photos, partner ->
            if (g != gen || stopped) return@load
            photoPause.deliver(photos) { ready ->
              nativeFailures = 0
              stopVideo()
              nativeNavigation.commit(ready.first().sourceKey, partner)
              presentNative(ready, automatic)
              loadCaptionForLocal(path, g, pair = ready.size > 1,
                  partner = partner?.let { playlist.getOrNull(localDeckKeys.indexOf(it)) }?.path)
              armHold(localTick)
            }
          }, {
            nativeNavigation.skipFailed()
            if (++nativeFailures >= playlist.size) startWeb(automatic) else advanceLocal(+1, automatic)
          }, nextAfterPartner = { key ->
            val at = localDeckKeys.indexOf(key)
            val nextAt = PhotoFrameDeck.after(at, playlist.size)
            playlist.getOrNull(nextAt)?.takeUnless { it.isVideo }
                ?.let { localAsset(it.path, localDeckKeys[nextAt]) }
          }, pairing = nativePairing(), compact = ScreensaverLayout.of(context).compact)
      return
    }
    stopVideo()
    io.execute {
      // Navigation can supersede requests while they wait behind another decode.
      if (g != gen || stopped) return@execute
      val bmp = runCatching { decodeCorrected(path) }.getOrNull()
      if (g != gen || stopped) { bmp?.recycle(); return@execute }
      ui.postOwned(Runnable {
        if (g != gen || stopped) { bmp?.recycle(); return@Runnable }
        if (bmp == null) {
          // A folder of unreadable images must settle on the existing fallback.
          if (++localImageFailStreak >= playlist.size) startWeb(automatic)
          else advanceLocal(+1, automatic)
          return@Runnable
        }
        photo.visibility = View.VISIBLE
        show(bmp)
        localImageFailStreak = 0
        loadCaptionForLocal(path, g)
        ui.postDelayed(localTick, intervalMs())
      }, onDiscard = { bmp?.let { if (!it.isRecycled) it.recycle() } })
    }
  }

  /**
   * Downsample any photo to a safe size before it ever reaches the [ImageView].
   *
   * A full-resolution camera original is enormous once decoded: a ~39MP shot becomes a ~157MB
   * ARGB_8888 bitmap, which is larger than the hardware Canvas can draw (~100MB). The draw then
   * throws "trying to draw too large bitmap" on the main thread and crashes the whole launcher —
   * and because Android responds to a *home app* crashing by clearing its preferred-activity (HOME)
   * association, the very next Home press pops the "Select Home app" chooser. Bounding the longest
   * edge here keeps every source — folder, SMB, Immich, WebDAV, bundled — well under the cap. The
   * routing (classic vs. native, encoded identity) is [PhotoFrameDecodePlan]'s.
   */
  private fun decodeBoundedFile(path: String, maxEdge: Int = PhotoFrameDecodePlan.DEFAULT_EDGE): Bitmap? =
      decodePlan.file(path, maxEdge, ScreensaverConfig.isNativeStage(settings.mode), ::identify)

  /** Stream variant: buffers to bytes so the bounds pass can run before the real decode. */
  private fun decodeBoundedStream(input: java.io.InputStream, maxEdge: Int = PhotoFrameDecodePlan.DEFAULT_EDGE): Bitmap? =
      decodePlan.stream(input, maxEdge, ScreensaverConfig.isNativeStage(settings.mode), ::identify)

  /** Two-pass decode of in-memory image bytes. */
  private fun decodeBoundedBytes(bytes: ByteArray, maxEdge: Int = PhotoFrameDecodePlan.DEFAULT_EDGE): Bitmap? =
      decodePlan.bytes(bytes, maxEdge, ScreensaverConfig.isNativeStage(settings.mode), ::identify)

  private fun identify(bitmap: Bitmap, identity: String) {
    synchronized(photoIdentities) { photoIdentities[bitmap] = identity }
  }

  /** Classic local decode with EXIF orientation applied (see [SlideshowDecoder.file]). */
  private fun decodeCorrected(path: String): Bitmap? = decoder.file(path, PhotoFrameDecodePlan.DEFAULT_EDGE)

  private fun showVideo(path: String, g: Int, automatic: Boolean) {
    beginVideo(g, localDeckKeys.getOrNull(localIndex) ?: localKey(path)) {
      nativeFailures = 0
      localImageFailStreak = 0
    }
    fun failed() {
      if (g != gen || stopped) return
      restorePhotoAfterVideo()
      nativeNavigation.skipFailed()
      if (ScreensaverConfig.isNativeStage(settings.mode) && ++nativeFailures >= playlist.size) startWeb(automatic)
      else advanceLocal(+1, automatic)
    }
    runCatching {
          videoView.setOnPreparedListener { width, height ->
            // Some streams only report their real dimensions after prepare.
            videoView.setOnVideoSizeChangedListener { w, h -> if (g == gen) applyVideoFit(w, h) }
            if (g == gen) {
              applyVideoFit(width, height)
              if (hostActive && !paused && !stopped) {
                videoView.start()
              }
            }
          }
          videoView.setOnCompletionListener {
            ui.post {
              if (g == gen && !stopped) {
                if (!videoReady) nativeNavigation.skipFailed()
                advanceLocal(+1)
              }
            }
          }
          videoView.setOnErrorListener { _, _ ->
            ui.post { failed() }
          }
          videoView.setVideoPath(path)
          // Safety net: advance even if a clip is very long or never reports done.
          armHold(localTick, PhotoFrameSchedule.videoHoldMs(intervalMs()))
        }
        .onFailure { failed() }
  }

  private fun beginVideo(g: Int, key: String, onRendered: () -> Unit) {
    stopVideo()
    val native = ScreensaverConfig.isNativeStage(settings.mode)
    if (native) {
      photoPause.cancel()
      nativeLoader.cancel()
      nativeStage.pause()
      if (nativeStage.currentPhoto != null) nativeStage.visibility = View.VISIBLE
    }
    cancelKenBurns()
    faceRenderer.setCaption(null, null)
    photo.setImageDrawable(null)
    photo.visibility = View.GONE
    photoBack.setImageDrawable(null)
    photoBack.visibility = View.GONE
    videoView.visibility = View.VISIBLE
    videoView.setOnInfoListener { what, _ ->
      if (g == gen && !stopped && what == android.media.MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
        videoReady = true
        markPhotoShown()
        if (native) {
          nativeNavigation.commit(key, null)
          nativeStage.visibility = View.GONE
          viewerControls.photoChanged()
        }
        onRendered()
      }
    }
    if (native) viewerControls.photoChanged()
  }

  private fun restorePhotoAfterVideo() {
    stopVideo()
    if (ScreensaverConfig.isNativeStage(settings.mode) && nativeStage.currentPhoto != null) {
      nativeStage.visibility = View.VISIBLE
      if (paused) nativeStage.pause() else nativeStage.resume()
      viewerControls.photoChanged()
    }
  }

  private fun stopVideo() {
    retainedVideoPosition = 0
    if (this::videoView.isInitialized && videoView.visibility != View.GONE) {
      runCatching { videoView.stopPlayback() }
      videoView.visibility = View.GONE
      // After video the photo layers are both hidden; reset the crossfade state to a
      // clean baseline so the next show() call starts a normal front=photo, back=photoBack
      // transition rather than an inverted one.
      if (this::photo.isInitialized && this::photoBack.isInitialized) {
        photo.alpha = 1f
        photoBack.alpha = 0f
        photoBackIsFront = false
      }
    }
    videoReady = false
  }

  // --- remote album playback (iCloud / Google Photos public shares) -----------
  private val remoteTick =
      object : Runnable {
        override fun run() {
          advanceRemote(+1)
        }
      }

  // Shuffle is applied once at start, not on refresh — re-shuffling every tick
  // would scramble the user's current position.
  private val remoteRefresh =
      object : Runnable {
        override fun run() {
          if (!remoteMode) return
          val shareUrl = settings.albumUrl
          if (shareUrl.isNullOrBlank()) return
          val m = context.resources.displayMetrics
          albumIo.execute {
            val fresh = RemoteAlbum.fetch(shareUrl, m.widthPixels, m.heightPixels)
            val urls = fresh?.photoUrls.orEmpty()
            ui.post {
              if (stopped || !remoteMode) return@post
              if (remoteMode && urls.isNotEmpty()) {
                applyRemoteManifest(urls, fresh?.headers.orEmpty())
                remoteFailStreak = 0
              }
              scheduleRemoteRefresh()
            }
          }
        }
      }

  private fun scheduleRemoteRefresh() {
    if (stopped || !remoteMode) return
    ui.removeCallbacks(remoteRefresh)
    ui.postDelayed(remoteRefresh, PhotoFrameSchedule.albumRefreshMs(settings.albumRefreshMin))
  }

  // --- engine-mode album auto-refresh ------------------------------------------
  // The engine snapshots its photo list at startEngine(); this re-fetches the share on the
  // user's refresh interval and restarts the engine ONLY when the set of photos actually changed
  // (new links for the same photos are handed to the running one, see [AlbumPhotoIdentity]) —
  // so albums stay live (new photos appear, removed ones drop) without ever interrupting
  // the show for a no-op. The restart itself is cheap: the engine rebuilds from cache-warm
  // URLs, and the shuffle-beat crossfade hides the swap.
  private var engineAlbumRefresh: Runnable? = null
  private data class EngineAlbumPlan(val shareUrl: String, val current: List<String>, val shuffle: Boolean,
      val headers: Map<String, String>)
  private var engineAlbumPlan: EngineAlbumPlan? = null
  /** Main replaces it with every engine; that engine's workers keep their own. */
  private var engineLinks = AlbumLinks()

  private fun scheduleEngineAlbumRefresh(
      shareUrl: String, current: List<String>, shuffle: Boolean,
      currentHeaders: Map<String, String> = emptyMap(),
  ) {
    engineAlbumRefresh?.let { ui.removeCallbacks(it) }
    engineAlbumPlan = EngineAlbumPlan(shareUrl,current.toList(),shuffle,currentHeaders.toMap())
    val owner = legacyEngineRevision
    val task = object : Runnable {
      override fun run() {
        if (!engineActive || stopped || owner != legacyEngineRevision) return
        val m = context.resources.displayMetrics
        albumIo.execute {
          val album = RemoteAlbum.fetch(shareUrl, m.widthPixels, m.heightPixels)
          val fresh = album?.photoUrls.orEmpty()
          val headers = album?.headers.orEmpty()
          ui.post {
            if (!engineActive || stopped || owner != legacyEngineRevision) return@post
            val change = AlbumPhotoIdentity.change(current, fresh, sameHeaders = headers == currentHeaders)
            if (change is AlbumPhotoIdentity.Change.SamePhotos) renewEngineLinks(change.links, current, headers)
            if (change is AlbumPhotoIdentity.Change.OtherPhotos) {
              Log.i(TAG, "album changed (${current.size} -> ${fresh.size} photos); restarting engine; ${engineLinks.takeTraffic()}")
              val ordered = PhotoFrameDeck.ordered(fresh, shuffle)
              startEngine(ordered, authHeaders = headers)
              scheduleEngineAlbumRefresh(shareUrl, ordered, shuffle, headers)
            } else {
              // Unchanged or transient failure: keep showing what we have, try again later.
              ui.postDelayed(this, PhotoFrameSchedule.albumRefreshMs(settings.albumRefreshMin))
            }
          }
        }
      }
    }
    engineAlbumRefresh = task
    ui.postDelayed(task, PhotoFrameSchedule.albumRefreshMs(settings.albumRefreshMin))
  }

  /** The running engine keeps its photos and downloads with these links from now on. */
  private fun renewEngineLinks(newest: Map<String, String>, photos: List<String>, headers: Map<String, String>) {
    val links = engineLinks
    val moved = links.renew(newest)
    Log.i(TAG, "album has the same ${photos.size} photos, $moved new links; engine goes on; ${links.takeTraffic()}")
    // Face analysis that gave up (expired links, or an outage that left the links as they were) goes on; photos
    // already analysed are skipped, and one still running isn't disturbed.
    legacyFaceStore?.startWarmUp(photos, headers, links::newest)
  }

  // --- Folder / Immich / WebDAV / SMB list refresh -----------------------------
  // These lists were read once per start, so an always-on frame never showed a photo added later and kept trying deleted
  // ones (found 2026-12-05). The source is re-read on the household's album interval, on the photo source worker, and
  // the show carries on around it. While the built-in photos stand in, [awaitOwnPhotos] asks instead.
  private var sourceRefresh: Runnable? = null
  /** The day whose turns the native deck shows; null while it has the first photos of the source, or all of them. */
  private var turnDay: Long? = null
  /** The built-in feed is what plays (chosen, or as the fallback). */
  private var webFeedActive = false

  private var engineDeck: PhotoListRefresh.EngineDeck? = null
  private var engineCatalog: EnginePhotoCatalog? = null

  /**
   * What a re-read found, prepared off Main: deck [keys] for a folder ([localKey] stats every file), and what it
   * changes for the [deck] the engine was playing, with the page's JSON for it.
   */
  private class Relisted(val listing: PhotoListing, val keys: Map<String, String>, val deck: PhotoListRefresh.EngineDeck?,
      val update: PhotoListRefresh.EngineUpdate?, val front: String, val back: String)

  private fun relist(source: PhotoFrameSource, deck: PhotoListRefresh.EngineDeck?, faces: FaceFocusStore?): Relisted? {
    val listing = PhotoSourceListing.list(source) ?: return null
    val local = source is PhotoFrameSource.Folder
    if (deck == null) return Relisted(listing,
        if (local) listing.items.associate { it.path to localKey(it.path) } else emptyMap(), null, null, "[]", "[]")
    val update = PhotoListRefresh.engineUpdate(deck, listing,
        url = { if (local) "file://" + it.path else it.path },
        select = { items -> if (local) PhotoFrameDeck.enginePool(items, decodePlan::orientedSize)
            else PhotoFrameDeck.EnginePool(items.map { it.path }, HashMap()) },
        today = PhotoFrameDeck.turnDay(source, PhotoTurns.today()))
    fun json(pool: PhotoFrameDeck.EnginePool?): String = if (pool == null || pool.urls.isEmpty()) "[]" else
        LegacySlideshowPreparation.photosJson(pool.urls, pool.dims, { faces?.focusFor(it) }, { faces?.weightFor(it) ?: 0f })
    return Relisted(listing, emptyMap(), deck, update, json(update?.front), json(update?.back))
  }

  private fun scheduleSourceRefresh(source: PhotoFrameSource) {
    sourceRefresh?.let { ui.removeCallbacks(it) }
    sourceRefresh = null
    turnDay = null
    if (!PhotoSourceListing.refreshes(source)) return
    val task = object : Runnable {
      override fun run() {
        if (stopped || sourceRefresh !== this) return
        val deck = engineDeck
        val faces = legacyFaceStore
        sourceDiscovery.load(block = { relist(source, deck, faces) }, onResult = { found ->
          // Held back while the host is away, like every other deck change.
          ui.post {
            if (stopped || sourceRefresh !== this) return@post
            ui.postDelayed(this, PhotoFrameSchedule.albumRefreshMs(settings.albumRefreshMin))
            if (found != null) applyListing(source, found)
          }
        })
      }
    }
    sourceRefresh = task
    ui.postDelayed(task, PhotoFrameSchedule.albumRefreshMs(settings.albumRefreshMin))
  }

  /**
   * A start reads only the first photos of a big library. Its whole walk, for the turns of the day, is an early
   * refresh once a photo is up; the usual interval goes on after it.
   */
  private fun readTurnsSoon(tries: Int = TURNS_TRIES) {
    val task = sourceRefresh ?: return
    ui.postDelayed({
      if (stopped || sourceRefresh !== task) return@postDelayed
      if (!photoShown && tries > 1) readTurnsSoon(tries - 1)
      else { ui.removeCallbacks(task); task.run() }
    }, TURNS_DELAY_MS)
  }

  private fun applyListing(source: PhotoFrameSource, found: Relisted) {
    val shuffle = when (source) {
      is PhotoFrameSource.Folder -> source.shuffle
      is PhotoFrameSource.Immich -> source.shuffle
      is PhotoFrameSource.WebDav -> source.shuffle
      is PhotoFrameSource.Smb -> source.shuffle
      else -> return
    }
    when {
      localMode -> applyLocalListing(found, shuffle)
      remoteMode -> applyRemoteListing(found, shuffle)
      engineActive -> applyEngineListing(found)
    }
  }

  // --- the built-in photos stand in for the household's own ----------------------
  // At a start without Wi-Fi (after a power cut the Portal is up before the router) or during an outage. A shared album
  // never came back by itself, the other sources only at their next refresh.
  private var chosenSource: Pair<PhotoFrameSource, PhotoFrameFeedRoute>? = null
  private var photoReturn: PhotoReturn? = null
  /** Set while the built-in photos stand in; ends the wait for the network. */
  private var stopReturnWatch: (() -> Unit)? = null
  private val askOwnPhotos = Runnable { askForOwnPhotos() }
  /** The own photos were found and their start is out: a question now would end it, or start them twice. */
  private var ownPhotosStarting = false
  /** What the built-in photos stand in for took the slideshow's web page down. */
  private var ownPhotosCrashed = false
  private val ownPhotosNetworkBack = Runnable {
    val back = photoReturn
    if (stopped || stopReturnWatch == null || back == null) return@Runnable
    if (!back.networkReturned(clock.uptimeMs()) || ownPhotosStarting) return@Runnable
    ui.removeCallbacks(askOwnPhotos)
    askForOwnPhotos()
  }

  private fun awaitOwnPhotos() {
    val crashed = ownPhotosCrashed
    ownPhotosCrashed = false
    val source = chosenSource?.first ?: return
    if (!PhotoReturn.isFor(source)) return
    sourceRefresh?.let { ui.removeCallbacks(it) }
    sourceRefresh = null
    val back = photoReturn ?: PhotoReturn().also { photoReturn = it }
    if (stopReturnWatch != null) { // Asking already.
      if (ownPhotosStarting) { // They were found, but the start failed.
        ownPhotosStarting = false
        askAgainIn(back.nextWaitMs(clock.uptimeMs()))
      }
      return
    }
    back.standsIn(clock.uptimeMs(), crashed)
    stopReturnWatch = NetworkReturns.listen {
      ui.removeCallbacks(ownPhotosNetworkBack)
      ui.post(ownPhotosNetworkBack)
    }
    ui.postDelayed(askOwnPhotos, back.nextWaitMs(clock.uptimeMs()))
  }

  /** One question at a time: [sourceDiscovery] drops an older one, which may hang on the network that went. */
  private fun askForOwnPhotos() {
    val (source, feedRoute) = chosenSource ?: return
    val back = photoReturn ?: return
    ownPhotosStarting = false
    if (stopped || !webFeedActive) return
    // A viewer holding or adjusting a photo keeps it.
    fun held(): Boolean = (paused || viewerControls.isEditing).also { if (it) askAgainIn(PhotoReturn.MINUTE_MS) }
    if (held()) return
    val m = context.resources.displayMetrics
    sourceDiscovery.load(
        block = { PhotoSourceListing.hasPhotos(source, m.widthPixels, m.heightPixels) },
        onResult = { found ->
          ui.post {
            if (stopped || !webFeedActive || held()) return@post
            // Also after a good answer: only [leaveWebFeed] ends the questions. But a slow start gets its time.
            val wait = back.nextWaitMs(clock.uptimeMs())
            ownPhotosStarting = found == true
            askAgainIn(if (ownPhotosStarting) maxOf(wait, PhotoReturn.START_MS) else wait)
            if (ownPhotosStarting) startSource(source, feedRoute)
          }
        })
  }

  private fun askAgainIn(waitMs: Long) {
    ui.removeCallbacks(askOwnPhotos)
    ui.postDelayed(askOwnPhotos, waitMs)
  }

  /** The path of [item], the deck's current one, while it plays as a video: a new list must not cut it off. */
  private fun playingVideo(item: String?): Set<String> =
      if (item != null && videoView.visibility == View.VISIBLE) setOf(item) else emptySet()

  private fun applyLocalListing(found: Relisted, shuffle: Boolean) {
    val native = ScreensaverConfig.isNativeStage(settings.mode)
    val shown = nativeNavigation.lastShownKey?.let { localDeckKeys.indexOf(it) }?.takeIf { native && it >= 0 } ?: localIndex
    val pinned = sharedPaths + playingVideo(playlist.getOrNull(localIndex)?.path)
    val deck = PhotoListRefresh.merged(playlist, found.listing, shuffle, pinned, shown, turnDay) ?: playlist
    turnDay = found.listing.day ?: turnDay
    val oldKeys = if (native) playlist.indices.associate { playlist[it].path to localDeckKeys[it] } else emptyMap()
    val keys = if (native) deck.map { found.keys[it.path] ?: oldKeys.getValue(it.path) } else emptyList()
    if (deck === playlist && keys == localDeckKeys) return
    Log.i(TAG, "photo folder changed (${playlist.size} -> ${deck.size})")
    val old = playlist
    val playing = old.getOrNull(localIndex)
    val keepVideo = videoView.visibility == View.VISIBLE && playing != null && playing in deck
    if (native && !keepVideo) cancelNativeRequest()
    playlist = deck
    localDeckKeys = keys
    if (native) nativeNavigation.refresh(keys)
    val current = if (native && !keepVideo) keys.indexOf(nativeNavigation.currentKey) else -1
    localIndex = if (current >= 0) current else PhotoListRefresh.rebase(old, localIndex, deck)
    if (native && !keepVideo && !paused && !viewerControls.isEditing) armHold(localTick, schedule.leftAfterManifest())
  }

  private fun applyRemoteListing(found: Relisted, shuffle: Boolean) {
    val current = remoteUrls.map { MediaItem(it, it in remoteVideos) }
    val shown = nativeNavigation.lastShownKey?.let { key -> remoteUrls.indexOfFirst { remoteKey(it) == key } }
        ?.takeIf { it >= 0 } ?: remoteIndex
    val merged = PhotoListRefresh.merged(current, found.listing, shuffle, playingVideo(remoteUrls.getOrNull(remoteIndex)),
        shown, turnDay)
    turnDay = found.listing.day ?: turnDay
    val deck = merged ?: return
    Log.i(TAG, "photo source changed (${current.size} -> ${deck.size})")
    val oldUrls = remoteUrls
    val oldIndex = remoteIndex
    remoteVideos = deck.filter { it.isVideo }.mapTo(HashSet()) { it.path }
    applyRemoteManifest(deck.map { it.path }, remoteHeaders)
    if (remoteIndex < 0) remoteIndex = PhotoListRefresh.rebase(oldUrls, oldIndex, remoteUrls)
    schedulePrefetch()
  }

  /** The running engine takes the change in place; nothing on screen moves. Untouched when its pool didn't change. */
  private fun applyEngineListing(found: Relisted) {
    val update = found.update ?: return
    val deck = found.deck ?: return
    if (engineDeck !== deck) return
    if (!update.changed) { engineDeck = update.deck(deck.pool); return }
    Log.i(TAG, "engine photos changed: +${update.front.urls.size} -${update.removed.size} (filled up with ${update.back.urls.size})")
    nativeFilmstrip?.let { strip ->
      val input = nativeFilmstripInput ?: return
      val gone = update.removed.toHashSet()
      val pool = (update.front.urls + deck.pool.filterNot { it in gone } + update.back.urls).take(PhotoFrameDeck.ENGINE_MAX_PHOTOS)
      nativeFilmstripInput = input.copy(urls = pool, dims = input.dims + update.front.dims + update.back.dims)
      engineDeck = update.deck(pool)
      // Holds the strip on screen until the new one is decoded.
      strip.reload(pool, { url, edge -> decodeNativeFilmstrip(url, edge, input.headers, remoteFetch) },
          PresenceHub.current.presence == Presence.PRESENT, first = update.front.urls)
      return
    }
    val wv = webView ?: return // Still preparing its first page: the next read finds the same change again.
    val catalog = engineCatalog ?: return
    val joined = update.front.urls + update.back.urls
    catalog.extend(joined)
    fun numbered(photos: String): org.json.JSONArray = org.json.JSONArray(photos).also { list ->
      for (i in 0 until list.length()) list.getJSONObject(i).let { it.put("id", catalog.indexOf(it.getString("url"))) }
    }
    val change = org.json.JSONObject().put("front", numbered(found.front)).put("back", numbered(found.back))
        .put("removed", org.json.JSONArray(update.removed)).put("max", PhotoFrameDeck.ENGINE_MAX_PHOTOS)
    wv.evaluateJavascript(PhotoFrameEngineScript.update(change.toString())) { answer ->
      if (stopped || webView !== wv || engineDeck !== deck) return@evaluateJavascript
      val held = PhotoListRefresh.pageDeck(answer, catalog.urls)
      if (held == null) { Log.i(TAG, "engine page not ready for new photos; trying again at the next read"); return@evaluateJavascript }
      engineDeck = update.deck(held)
      if (joined.isEmpty()) return@evaluateJavascript
      scaledCache.warm(joined.filter { it.startsWith("file://") }.map { it.removePrefix("file://") })
    }
  }

  /** The configured source takes over from the built-in feed; the photo on screen stays until the first new one. */
  private fun leaveWebFeed() {
    if (!webFeedActive) return
    webFeedActive = false
    ownPhotosStarting = false
    stopReturnWatch?.let { stopWatch ->
      stopWatch()
      stopReturnWatch = null
      ui.removeCallbacks(askOwnPhotos)
      val stoodInMs = photoReturn?.tookOver(clock.uptimeMs()) ?: 0L
      Log.i(TAG, "own photos are back after ${stoodInMs / 1000} s (${chosenSource?.first?.setupKey})")
    }
    ui.removeCallbacks(rotate)
    if (ScreensaverConfig.isNativeStage(settings.mode)) {
      cancelNativeRequest()
      nativeNavigation.reset()
      clearNativeHistory()
    } else {
      history.clear()
      index = -1
      engineTakesOver = ScreensaverConfig.usesEngine(settings.mode)
    }
  }

  // An engine starting over a photo of the built-in feed is attached behind it and only shown once its own first
  // photo has faded in, so the change is one dissolve and never a black screen.
  private var engineTakesOver = false
  private var engineCovered = false
  private val engineReveal = Runnable { revealEngine() }
  private val engineCoverTimeout = object : Runnable {
    override fun run() {
      if (!engineCovered) return
      if (paused) { ui.postDelayed(this, ENGINE_COVER_TIMEOUT_MS); return } // A held page loads nothing.
      Log.w(TAG, "the returning photo source drew nothing; keeping the built-in feed")
      startWeb()
    }
  }

  /** Whether the engine view being attached goes behind the photo on screen. */
  private fun coverEngine(): Boolean {
    if (!engineTakesOver) return engineCovered
    engineTakesOver = false
    engineCovered = true
    ui.postDelayed(engineCoverTimeout, ENGINE_COVER_TIMEOUT_MS)
    return true
  }

  /** The engine's first composition is up (or fading in, on its page). */
  private fun enginePresented() {
    if (!photoShown) ui.postDelayed({ markPhotoShown() }, ENGINE_ENTRY_MS)
    if (!engineCovered) return
    ui.removeCallbacks(engineCoverTimeout)
    ui.removeCallbacks(engineReveal)
    ui.postDelayed(engineReveal, ENGINE_ENTRY_MS)
  }

  private fun revealEngine() {
    if (!engineCovered || stopped) return
    photoFade?.removeAllListeners()
    photoFade?.cancel()
    val fade = AnimatorSet().apply {
      playTogether(ObjectAnimator.ofFloat(photo, View.ALPHA, 0f), ObjectAnimator.ofFloat(photoBack, View.ALPHA, 0f))
      duration = ENGINE_REVEAL_MS
      interpolator = AccelerateDecelerateInterpolator()
      addListener(object : AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: Animator) {
          if (stopped || photoFade !== animation) return
          photoFade = null
          engineCovered = false
          cancelKenBurns()
          photo.setImageDrawable(null); photo.visibility = View.GONE
          photoBack.setImageDrawable(null); photoBack.visibility = View.GONE
        }
      })
    }
    photoFade = fade
    fade.start()
    if (!hostActive) fade.pause()
  }

  /** The engine is going away before it was shown: the photo in front of it stays. */
  private fun releaseEngineCover() {
    ui.removeCallbacks(engineCoverTimeout)
    ui.removeCallbacks(engineReveal)
    if (!engineCovered) return
    engineCovered = false
    engineTakesOver = true // A replacement engine starts behind the same photo.
    photoFade?.removeAllListeners()
    photoFade?.cancel()
    photoFade = null
    (if (photoBackIsFront) photoBack else photo).alpha = 1f
  }

  private fun applyRemoteManifest(urls: List<String>, headers: Map<String, String>) {
    if (urls == remoteUrls && headers == remoteHeaders) return
    val oldUrl = remoteUrls.getOrNull(remoteIndex)
    val keepVideo = videoView.visibility == View.VISIBLE && oldUrl != null && oldUrl in urls
    remoteUrls = urls
    remoteHeaders = headers
    if (ScreensaverConfig.isNativeStage(settings.mode)) {
      if (!keepVideo) cancelNativeRequest()
      nativeNavigation.refresh(urls.map(::remoteKey))
      remoteIndex = if (keepVideo) urls.indexOfFirst { it == oldUrl }
          else urls.indexOfFirst { remoteKey(it) == nativeNavigation.currentKey }
      if (!keepVideo && !paused && !viewerControls.isEditing)
        armHold(remoteTick, schedule.leftAfterManifest())
    } else remoteIndex = urls.indexOfFirst { it == oldUrl }
  }

  private fun advanceRemote(dir: Int, automatic: Boolean = true) {
    if (stopped) return
    if (deferNativeStartup { advanceRemote(dir, automatic) }) return
    if (viewerControls.isEditing) return
    ui.removeCallbacks(remoteTick)
    if (remoteUrls.isEmpty()) {
      startWeb(automatic)
      return
    }
    // One failure per URL = the whole album is unreachable. For a public-album share this
    // usually means its signed image URLs have simply expired, so try to re-mint fresh ones
    // before giving up to the built-in feed (see [reresolveOrFallback]).
    if (remoteFailStreak >= remoteUrls.size) {
      reresolveOrFallback(automatic)
      return
    }
    gen++
    if (ScreensaverConfig.isNativeStage(settings.mode)) {
      clearNativeHistory()
      remoteIndex = nativeNavigation.request(dir, remoteUrls.map(::remoteKey))
    } else remoteIndex = PhotoFrameDeck.step(remoteIndex, dir, remoteUrls.size)
    val url = remoteUrls[remoteIndex]
    val g = gen
    if (url in remoteVideos) {
      // Prefer a cached screen-sized derivative (plays from disk, no network). On a miss, stream
      // the original this once and warm the cache in the background for the next loop.
      val cached = mediaCache?.getIfPresent(url, isVideo = true)
      if (cached != null) {
        showRemoteVideo(android.net.Uri.fromFile(cached), emptyMap(), g, cachedFile = cached,
            automatic = automatic)
      } else {
        showRemoteVideo(android.net.Uri.parse(url), remoteHeaders, g, automatic = automatic)
        schedulePrefetch()
      }
      return
    }
    if (ScreensaverConfig.isNativeStage(settings.mode)) {
      photoPause.requested(automatic)
      val anchor = remoteIndex
      val deck = remoteUrls
      val partners = PhotoFrameDeck.partnerIndices(anchor, deck.size).map { deck[it] }
          .filterNot { it in remoteVideos }.map(::remoteAsset)
      val next = deck.getOrNull(PhotoFrameDeck.after(anchor, deck.size))?.takeUnless { it in remoteVideos }
          ?.let(::remoteAsset)
      nativeLoader.load(remoteAsset(url), partners, next,
          PhotoFrameStagePolicy.pairs(settings.mode), analyzePeople(),
          { photos, partner ->
            if (g != gen || stopped) return@load
            photoPause.deliver(photos) { ready ->
              stopVideo()
              remoteFailStreak = 0; remoteReresolveStreak = 0
              nativeNavigation.commit(ready.first().sourceKey, partner)
              presentNative(ready, automatic)
              val other = deck.firstOrNull { remoteKey(it) == partner }
              if (smbSource != null) loadCaptionForSmb(url, g, ready.size > 1, other)
              else captionForRemote(url, ready.size > 1, other)
              armHold(remoteTick)
            }
          }, { nativeNavigation.skipFailed(); remoteFailStreak++; advanceRemote(+1, automatic) }, nextAfterPartner = { key ->
            val at = deck.indexOfFirst { remoteKey(it) == key }
            deck.getOrNull(PhotoFrameDeck.after(at, deck.size))?.takeUnless { it in remoteVideos }?.let(::remoteAsset)
          }, pairing = nativePairing(), compact = ScreensaverLayout.of(context).compact)
      return
    }
    stopVideo()
    io.execute {
      if (g != gen || stopped) return@execute
      val bmp = runCatching { fetchRemoteImage(url) }.getOrNull()
      if (g != gen || stopped) { bmp?.recycle(); return@execute }
      ui.postOwned(Runnable {
        if (g != gen || stopped) { bmp?.recycle(); return@Runnable }
        if (!remoteMode) { bmp?.recycle(); return@Runnable } // raced with startWeb() flipping us off
        if (bmp == null) {
          remoteFailStreak++
          advanceRemote(+1)
          return@Runnable
        }
        remoteFailStreak = 0
        remoteReresolveStreak = 0
        photo.visibility = View.VISIBLE
        show(bmp)
        // EXIF caption only for SMB here — it reads the user's own files. The HTTP remote sources
        // (iCloud/Google/Immich/DAV) mostly serve EXIF-stripped images, so they carry no caption.
        if (smbSource != null) loadCaptionForSmb(url, g) else captionForRemote(url)
        ui.postDelayed(remoteTick, intervalMs())
      }, onDiscard = { bmp?.let { if (!it.isRecycled) it.recycle() } })
    }
  }

  /**
   * Play a remote video through the shared [videoView] from [uri]: either an Immich/WebDAV
   * playback URL (with [headers] carrying the server's auth) streamed live, or a `file://` URI
   * for a cached screen-sized derivative (empty headers, [cachedFile] set). Mirrors the local
   * [showVideo] — muted, advance on completion, skip on error.
   *
   * A playback error on a *cached* file deletes it: a truncated or codec-incompatible derivative
   * would otherwise fail every loop forever — and because the cache-hit lookup touches the file's
   * LRU stamp, eviction would actually protect the corrupt entry. Deleting it makes the next
   * encounter stream the original and re-transcode, so the slot self-heals like the image path.
   */
  private fun showRemoteVideo(
      uri: android.net.Uri,
      headers: Map<String, String>,
      g: Int,
      cachedFile: java.io.File? = null,
      automatic: Boolean = true,
  ) {
    beginVideo(g, remoteKey(remoteUrls[remoteIndex])) {
      remoteFailStreak = 0
      remoteReresolveStreak = 0
    }
    fun dropCorruptCache() {
      cachedFile?.let { f ->
        Log.w(TAG, "cached video failed to play; deleting for re-fetch: ${f.name}")
        runCatching { f.delete() }
        prefetchFull = false // space freed; let the prefetch worker re-warm this slot
      }
    }
    fun failed() {
      if (g != gen || stopped) return
      dropCorruptCache()
      restorePhotoAfterVideo()
      nativeNavigation.skipFailed()
      remoteFailStreak++
      advanceRemote(+1, automatic)
    }
    runCatching {
          videoView.setOnPreparedListener { width, height ->
            // Some streams only report their real dimensions after prepare.
            videoView.setOnVideoSizeChangedListener { w, h -> if (g == gen) applyVideoFit(w, h) }
            if (g == gen) {
              applyVideoFit(width, height)
              if (hostActive && !paused && !stopped) {
                videoView.start()
              }
            }
          }
          videoView.setOnCompletionListener {
            ui.post {
              if (g == gen && !stopped) {
                if (!videoReady) nativeNavigation.skipFailed()
                advanceRemote(+1)
              }
            }
          }
          videoView.setOnErrorListener { _, _ ->
            ui.post { failed() }
          }
          videoView.setVideoURI(uri, headers)
          // Safety net: advance even if a clip is very long or never reports done.
          armHold(remoteTick, PhotoFrameSchedule.videoHoldMs(intervalMs()))
        }
        .onFailure { failed() }
  }

  /**
   * A full loop of failed downloads on a public-album share almost always means its signed image
   * URLs have expired (iCloud/Google hand out short-lived links), not that the album is gone. So
   * re-fetch fresh URLs and keep playing rather than reverting to the built-in feed — the bug
   * where a "refresh" silently dropped a working shared album back to the stock screensaver.
   *
   * Only the public-album URL source mints expiring links; the others (Immich/DAV/SMB) use stable
   * endpoints, so a full failure loop there is a genuine outage and falls back as before.
   * [remoteReresolveStreak] caps consecutive re-resolves (reset on any successful photo) so a real,
   * sustained outage still settles on the fallback instead of re-fetching forever.
   */
  private fun reresolveOrFallback(automatic: Boolean = true) {
    if (stopped) return
    if (remoteReresolving) {
      remoteRecovery.request(automatic)
      return
    }
    val shareUrl = settings.albumUrl
    if (!settings.usesUrl || shareUrl.isNullOrBlank() || remoteReresolveStreak >= MAX_RERESOLVE) {
      startWeb(automatic)
      return
    }
    remoteRecovery.request(automatic)
    remoteReresolveStreak++
    val m = context.resources.displayMetrics
    albumIo.execute {
      val fresh = RemoteAlbum.fetch(shareUrl, m.widthPixels, m.heightPixels)
      val urls = fresh?.photoUrls.orEmpty()
      ui.post {
        val recoveredAutomatic = remoteRecovery.finish()
        if (!remoteMode || stopped) return@post // raced with a source change / exit
        if (urls.isNotEmpty()) {
          applyRemoteManifest(PhotoFrameDeck.ordered(urls, settings.shuffle), fresh?.headers.orEmpty())
          remoteFailStreak = 0
          advanceRemote(+1, recoveredAutomatic)
        } else {
          // Album genuinely unreachable / unshared → don't leave the frame spinning.
          startWeb(recoveredAutomatic)
        }
      }
    }
  }

  // --- web feed (default + fallback) ------------------------------------------
  private fun startWeb(automatic: Boolean = true) {
    if (stopped) return
    if (engineActive || legacyFaceStore != null) retireLegacyEngine()
    if (deferNativeStartup { startWeb(automatic) }) return
    if (ScreensaverConfig.isNativeStage(settings.mode)) {
      cancelNativeRequest()
      nativeNavigation.reset()
      if (localMode || remoteMode) clearNativeHistory()
    }
    localMode = false
    remoteMode = false
    remoteHeaders = emptyMap()
    remoteVideos = emptySet()
    remoteFetch = null
    smbSource?.let(::closeSmbSourceAsync)
    smbSource = null
    ui.removeCallbacks(localTick)
    ui.removeCallbacks(remoteTick)
    ui.removeCallbacks(remoteRefresh)
    engineDeck = null
    engineTakesOver = false
    webFeedActive = true
    restorePhotoAfterVideo()
    webNext(automatic)
    if (!ScreensaverConfig.isNativeStage(settings.mode)) {
      ui.removeCallbacks(rotate)
      ui.postDelayed(rotate, intervalMs())
    }
    awaitOwnPhotos()
  }

  /** Forward through history, loading a fresh photo when at the end. */
  private fun webNext(automatic: Boolean = true) {
    if (stopped || viewerControls.isEditing) return
    if (deferNativeStartup { webNext(automatic) }) return
    if (ScreensaverConfig.isNativeStage(settings.mode)) {
      ui.removeCallbacks(rotate)
      cancelNativeRequest()
      val forward = PhotoFrameDeck.historyForward(index, nativeHistory.size)
      if (forward != null) {
        index = forward
        presentNativeHistory(nativeHistory[index], automatic)
        armHold(rotate)
      } else loadFresh(automatic)
      return
    }
    val forward = PhotoFrameDeck.historyForward(index, history.size)
    if (forward != null) {
      index = forward
      show(history[index])
    } else {
      loadFresh(automatic)
    }
  }

  /** Back through history (no-op at the start). */
  private fun webPrev() {
    if (stopped || viewerControls.isEditing) return
    if (deferNativeStartup { webPrev() }) return
    if (ScreensaverConfig.isNativeStage(settings.mode)) {
      ui.removeCallbacks(rotate)
      cancelNativeRequest()
      if (index > 0) index--
      nativeHistory.getOrNull(index)?.let { presentNativeHistory(it, automatic = false) }
      armHold(rotate)
      return
    }
    if (index > 0) {
      index--
      show(history[index])
    }
  }

  /** The partner the native loader looks for on this window ([CompactStagePlan.pairing]). */
  private fun nativePairing(): CompactStagePlan.Pairing =
      CompactStagePlan.pairing(settings.mode, ScreensaverLayout.of(context), singleFeature = splitGlance || nightPhotoOn)

  private fun presentNativeHistory(photo: SlideshowPhoto, automatic: Boolean) {
    val regions = if (analyzePeople()) nativeLoader.cachedRegions(photo.key).orEmpty() else emptyList()
    presentNative(listOf(photo.copy(regions = regions)), automatic)
  }

  private fun loadFresh(automatic: Boolean = true) {
    if (ScreensaverConfig.isNativeStage(settings.mode)) {
      val g = ++gen
      trimNativeHistoryForFreshLoad()
      photoPause.requested(automatic)
      // The feed is a stream, so a compact pair takes its partner from the next feed photo (the
      // Portal+ never pairs the feed, exactly as before).
      val compact = ScreensaverLayout.of(context).compact
      // The Portal+ never pairs the feed (the shipped pair=false), whatever the style.
      val pairing = if (compact) nativePairing() else CompactStagePlan.Pairing.NONE
      val feedPartners = if (!compact || pairing == CompactStagePlan.Pairing.NONE) emptyList()
          else listOf(SlideshowAsset("feed-partner", { fetchWebPhoto() }, contentIdentity = true,
              identity = { bitmap -> synchronized(photoIdentities) { photoIdentities.remove(bitmap) } }))
      nativeLoader.load(SlideshowAsset("feed", { fetchWebPhoto() }, contentIdentity = true,
              identity = { bitmap -> synchronized(photoIdentities) { photoIdentities.remove(bitmap) } }),
          feedPartners, null, false, analyzePeople(),
          { photos, _ ->
            if (g != gen || stopped) return@load
            photoPause.deliver(photos) { ready ->
              stopVideo()
              rememberNativePhoto(ready.first())
              presentNative(ready, automatic)
              publishTestCaption(ready.first())
              armHold(rotate)
            }
          }, { if (g == gen && !stopped) { photoPause.cancel(); armHold(rotate) } },
          pairing = pairing, compact = compact)
      return
    }
    io.execute {
      val bmp = fetchWebPhoto() ?: return@execute
      ui.postOwned(Runnable {
        if (stopped || !webFeedActive) { bmp.recycle(); return@Runnable }
        photo.visibility = View.VISIBLE
        if (history.size >= PhotoFrameDeck.CLASSIC_HISTORY) history.removeAt(0) // cap memory; GC reclaims
        history.add(bmp)
        index = history.size - 1
        show(bmp)
      }, onDiscard = { if (!bmp.isRecycled) bmp.recycle() })
    }
  }

  /** The next generated verification scene, sized like a decoded photo for this panel. */
  private fun nextTestPhoto(): Bitmap {
    val index = testIndex.getAndIncrement()
    val bitmap = ScreensaverTestSource.photo(index, photoDecodeEdge)
    testScenes[bitmap] = ScreensaverTestSource.scene(index)
    return bitmap
  }

  /** WebView styles read URLs: write the generated scenes to app cache and hand over file URLs. */
  private fun startEngineOnTestScenes() {
    io.execute {
      val dir = java.io.File(context.cacheDir, "ss_test_scenes").apply { mkdirs() }
      val dims = HashMap<String, Pair<Int, Int>>()
      val urls = (0 until PhotoFrameDecodePlan.testSceneCount()).mapNotNull { i ->
        val file = java.io.File(dir, "scene_$i.jpg")
        runCatching {
          val bitmap = ScreensaverTestSource.photo(i, PhotoFrameDecodePlan.TEST_SCENE_EDGE)
          dims["file://" + file.path] = bitmap.width to bitmap.height
          file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
          bitmap.recycle()
          "file://" + file.path
        }.onFailure { Log.w(TAG, "test scene write failed", it) }.getOrNull()
      }
      ui.post { if (!stopped) startEngine(urls, dims = dims) }
    }
  }

  private fun publishTestCaption(photo: SlideshowPhoto) {
    if (photosOnly || !testSourceOn) return
    val scene = testScenes[photo.bitmap] ?: return
    faceRenderer.setCaption(scene.place?.takeIf { PhotoPlaces.allowed(context) }, scene.date,
        if (scene.memory) PhotoCaption.memoryLabel(2) else null)
  }

  private fun fetchWebPhoto(): Bitmap? {
    if (testSourceOn) return nextTestPhoto()
    val generation = transport.generation.get()
    return webChain.fetch(webFeed.sources.map { (name, fetch) -> name to { fetch(generation) } },
        current = { photoRequestCurrent(generation) }, discard = { it.recycle() })
  }

  private fun show(bmp: Bitmap) {
    // The caption belongs to whichever photo is incoming; hide it now and let the per-source
    // metadata load re-show it (web/CDN photos never re-show it — they carry no EXIF).
    faceRenderer.setCaption(null, null)

    // Determine which layer is currently front (outgoing) and which is back (incoming).
    // [photoBackIsFront] tracks whether photoBack is the currently visible layer:
    //   false → photo is front, photoBack is back (initial state)
    //   true  → photoBack is front, photo is back
    val frontView = if (photoBackIsFront) photoBack else photo
    val backView  = if (photoBackIsFront) photo     else photoBack
    // [storeFront] controls which AnimatorSet field receives the Ken Burns result:
    // it must match the incoming layer — photo ↔ kenBurns, photoBack ↔ kenBurnsBack.
    // When photoBackIsFront=false, backView=photoBack so storeFront=false (kenBurnsBack).
    // When photoBackIsFront=true,  backView=photo    so storeFront=true  (kenBurns).
    val storeFront = photoBackIsFront

    // Load the new bitmap into the back (incoming) layer and ensure it starts invisible.
    backView.setImageBitmap(bmp)
    backView.alpha = 0f
    backView.visibility = View.VISIBLE

    // Start Ken Burns on the incoming layer immediately so the motion is already underway
    // as the image fades in — matching the tvOS feel where zoom begins with the reveal.
    // startKenBurns cancels any previous animator for this slot internally.
    startKenBurns(backView, storeFront)

    // Crossfade: fade the incoming layer in while the outgoing layer fades out over 1 500 ms.
    val crossfadeDuration = 1_500L
    photoFade?.removeAllListeners()
    photoFade?.cancel()
    val fade = AnimatorSet().apply {
      playTogether(ObjectAnimator.ofFloat(backView, View.ALPHA, 1f),
          ObjectAnimator.ofFloat(frontView, View.ALPHA, 0f))
      duration = crossfadeDuration
      interpolator = AccelerateDecelerateInterpolator()
      addListener(object : AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: Animator) {
          if (stopped || photoFade !== animation) return
          frontView.setImageDrawable(null)
          photoBackIsFront = !photoBackIsFront
          photoFade = null
          markPhotoShown()
        }
      })
    }
    photoFade = fade
    fade.start()
    if (!hostActive) fade.pause()
  }

  /**
   * Apply a slow tvOS-style zoom/pan to [target] over the dwell time. Called on the *incoming*
   * photo layer at the start of each crossfade so the motion is already in progress as the image
   * fades in (matching the tvOS Ken Burns feel). [storeFront] controls which AnimatorSet field
   * receives the result: true → [kenBurns] (the "photo" layer), false → [kenBurnsBack].
   *
   * Only active in fill mode: in fit/letterbox mode the user wants to see the whole frame, and
   * zooming would crop into it. A little overscan (scale [BIG]) gives pan styles room to travel
   * without ever exposing the black background. Uses LinearInterpolator for constant-speed motion;
   * the AccelerateDecelerateInterpolator is reserved for the crossfade alpha animation.
   */
  private fun startKenBurns(target: ImageView = photo, storeFront: Boolean = true) {
    // Cancel the currently-running animator for this slot.
    if (storeFront) { kenBurns?.cancel(); kenBurns = null }
    else            { kenBurnsBack?.cancel(); kenBurnsBack = null }

    // Reset to identity so a cancelled mid-animation transform never lingers.
    target.scaleX = 1f
    target.scaleY = 1f
    target.translationX = 0f
    target.translationY = 0f
    if (compactClassic()) { startCompactPan(target, storeFront); return }
    if (settings.fit != ScreensaverConfig.FIT_FILL) return

    val w = (if (target.width > 0) target.width else context.resources.displayMetrics.widthPixels)
    val h = (if (target.height > 0) target.height else context.resources.displayMetrics.heightPixels)
    target.pivotX = w / 2f
    target.pivotY = h / 2f

    val pan = (BIG - 1f) / 2f // max translation fraction that stays within the overscan at scale BIG
    val set = AnimatorSet()
    when ((kenBurnsStyle++ % 4 + 4) % 4) {
      0 -> // slow zoom in from centre
      set.playTogether(
          ObjectAnimator.ofFloat(target, View.SCALE_X, 1f, BIG),
          ObjectAnimator.ofFloat(target, View.SCALE_Y, 1f, BIG))
      1 -> // slow zoom out from centre
      set.playTogether(
          ObjectAnimator.ofFloat(target, View.SCALE_X, BIG, 1f),
          ObjectAnimator.ofFloat(target, View.SCALE_Y, BIG, 1f))
      2 -> { // slow pan down (hold zoom so edges stay covered)
        target.scaleX = BIG
        target.scaleY = BIG
        set.playTogether(ObjectAnimator.ofFloat(target, View.TRANSLATION_Y, pan * h, -pan * h))
      }
      else -> { // slow pan up
        target.scaleX = BIG
        target.scaleY = BIG
        set.playTogether(ObjectAnimator.ofFloat(target, View.TRANSLATION_Y, -pan * h, pan * h))
      }
    }
    // Outlast the dwell so the motion never visibly stalls at the end; LinearInterpolator
    // gives constant-speed motion (the crossfade's AccelerateDecelerateInterpolator provides
    // the ease-in/ease-out feel during the reveal, so the Ken Burns itself should be linear).
    set.duration = intervalMs() + PhotoFrameSchedule.KEN_BURNS_TAIL_MS
    set.interpolator = LinearInterpolator()
    set.start()
    if (!hostActive) set.pause()
    if (storeFront) kenBurns = set else kenBurnsBack = set
  }

  /** Classic on a compact window (the Portal Mini): the long-axis pan instead of the 1.12 overscan. */
  private fun compactClassic(): Boolean =
      settings.mode == ScreensaverConfig.MODE_CLASSIC && ScreensaverLayout.of(context).compact

  /**
   * Compact Classic (mock): a landscape upright (a portrait turned) fills the short side and pans
   * along its long axis over the beat, so all of it is seen; a photo that already fits covers and
   * zooms gently. Under fit nothing moves: the photo rests whole. Only RenderNode scale/translation
   * animate; the view stays FIT_CENTER.
   */
  private fun startCompactPan(target: ImageView, storeFront: Boolean) {
    val drawable = target.drawable ?: return
    val w = if (target.width > 0) target.width else context.resources.displayMetrics.widthPixels
    val h = if (target.height > 0) target.height else context.resources.displayMetrics.heightPixels
    val pan = ScreensaverLayout.classicPan(drawable.intrinsicWidth, drawable.intrinsicHeight, w, h,
        kenBurnsStyle++, fill = settings.fit == ScreensaverConfig.FIT_FILL) ?: return
    target.pivotX = w / 2f
    target.pivotY = h / 2f
    target.scaleX = pan.scale0; target.scaleY = pan.scale0
    target.translationX = pan.x0; target.translationY = pan.y0
    val set = AnimatorSet()
    set.playTogether(
        ObjectAnimator.ofFloat(target, View.SCALE_X, pan.scale0, pan.scale1),
        ObjectAnimator.ofFloat(target, View.SCALE_Y, pan.scale0, pan.scale1),
        ObjectAnimator.ofFloat(target, View.TRANSLATION_X, pan.x0, pan.x1),
        ObjectAnimator.ofFloat(target, View.TRANSLATION_Y, pan.y0, pan.y1))
    set.duration = intervalMs() + PhotoFrameSchedule.KEN_BURNS_TAIL_MS
    set.interpolator = if (pan.pan) HearthEasing.SINE_IN_OUT else LinearInterpolator()
    set.start()
    if (!hostActive) set.pause()
    if (storeFront) kenBurns = set else kenBurnsBack = set
  }

  /** A turned Mini re-lays Classic's pan for the new screen (the old pivot and travel are stale). */
  private fun relayCompactClassic() {
    if (stopped || !compactClassic() || !this::photo.isInitialized) return
    if (photo.drawable != null) startKenBurns(photo, storeFront = true)
    if (photoBack.drawable != null) startKenBurns(photoBack, storeFront = false)
  }

  private fun cancelKenBurns() {
    kenBurns?.cancel()
    kenBurns = null
    kenBurnsBack?.cancel()
    kenBurnsBack = null
    if (this::photo.isInitialized) {
      photo.scaleX = 1f
      photo.scaleY = 1f
      photo.translationX = 0f
      photo.translationY = 0f
    }
    if (this::photoBack.isInitialized) {
      photoBack.scaleX = 1f
      photoBack.scaleY = 1f
      photoBack.translationX = 0f
      photoBack.translationY = 0f
    }
  }

  /** Keyless Picsum URLs with varied aspects for the engine on the built-in feed ([PhotoFrameFeedUrls]). */
  private fun defaultFeedUrls(): List<String> {
    val m = context.resources.displayMetrics
    return PhotoFrameFeedUrls.engineBatch(m.widthPixels, m.heightPixels)
  }

  // --- data -------------------------------------------------------------------
  /** A rejected/retired callback must close even after the decode executor has shut down. */
  private fun closeSmbSourceAsync(source: SmbSource) {
    Thread({ runCatching { source.close() } }, "slideshow-close-smb").apply {
      isDaemon = true
    }.start()
  }

  private fun photoRequestCurrent(generation: Long): Boolean = transport.current(generation)

  /** SMB retains its custom transport while sharing encoded storage and bounded decoding. */
  private fun fetchSmbImage(source: SmbSource, path: String, maxEdge: Int): Bitmap? {
    val generation = transport.generation.get()
    val current = { photoRequestCurrent(generation) }
    return fetchCachedSmbPhoto(mediaCache, source.photoCacheKey(path), current,
        read = {
          readSmbPhotoEncoded({ source.openStream(path) }, current,
              register = { input -> transport.register(input, current) },
              unregister = transport::unregister)
        },
        decodeFile = { decodeBoundedFile(it.path, maxEdge) },
        decodeBytes = { decodeBoundedBytes(it, maxEdge) },
        discard = { if (!it.isRecycled) it.recycle() })
  }

  private fun cancelPhotoTransports() = transport.cancelAll()

  private fun downloadBitmap(
      spec: String, headers: Map<String, String> = emptyMap(), maxEdge: Int = PhotoFrameDecodePlan.DEFAULT_EDGE,
      generation: Long = transport.generation.get(),
  ): Bitmap? = transport.download(spec, headers, generation, { decodeBoundedStream(it, maxEdge) }, { it.recycle() })

  // --- on-device media cache (Immich / WebDAV) --------------------------------

  /**
   * Spin up the cache + transcoder for a stable-URL HTTP source, if the user has enabled it. The
   * budget is the user's chosen GB cap, still bounded by free space so a small Portal is never
   * pushed over. No-op (leaves [mediaCache] null → direct fetch) when the setting is off, or when
   * the disk is so full the budget is negligible — enabling then would just churn (every write
   * immediately evicted) without ever helping.
   */
  private fun enableMediaCache() {
    if (stopped || mediaCache != null || !settings.cacheEnabled) return
    val ceiling = settings.cacheBudgetGb.toLong() * 1024L * 1024L * 1024L
    val disk = MediaCache.diskBudget(context.filesDir, ceiling)
    val budget = disk.bytes
    val measured = "free=${disk.freeBytes / MB}MB, cached=${disk.ownBytes / MB}MB"
    if (budget < MIN_CACHE_BUDGET_BYTES) {
      Log.w(TAG, "media cache enabled but disk too full ($measured -> budget=${budget / MB}MB); not caching")
      return
    }
    val cache = MediaCache(context, budget).also { it.enforceBudget() } // worker-only scan/eviction
    if (stopped) return
    mediaCache = cache
    transcoder = VideoTranscoder(context)
    Log.i(TAG, "media cache on: budget=${budget / MB}MB (cap=${settings.cacheBudgetGb}GB, $measured)")
  }

  /** Inspect encoded content once, on the worker, without changing any other slideshow mode. */
  private fun decodeNativeFilmstrip(
      url: String, maxEdge: Int, headers: Map<String, String>,
      fetch: ((String, Int) -> Bitmap?)?, links: AlbumLinks? = null,
  ): Bitmap? {
    if (url.startsWith("file://")) {
      return SlideshowDecoder.nativeFilmstripFile(android.net.Uri.parse(url).path ?: "", maxEdge)
    }
    // SMB's bitmap-only transport cannot prove that its original was static. Keep its legacy path.
    if (fetch != null) throw NativeFilmstripUnsupportedFormat()
    val generation = transport.generation.get()
    if (!photoRequestCurrent(generation)) return null
    val cache = mediaCache
    cache?.getIfPresent(url, isVideo = false)?.let { file ->
      // Cache filenames may end in .jpg even when the stored bytes are GIF or WebP.
      SlideshowDecoder.nativeFilmstripFile(file.path, maxEdge)?.let { bitmap ->
        if (photoRequestCurrent(generation)) return bitmap
        bitmap.recycle()
        return null
      }
    }
    val encoded = runCatching { downloadBytes(links?.newest(url) ?: url, headers, generation) }.getOrNull() ?: return null
    links?.downloaded(encoded.size.toLong())
    if (!photoRequestCurrent(generation)) return null
    cache?.putImage(url, encoded)
    if (!photoRequestCurrent(generation)) return null
    val bitmap = SlideshowDecoder.nativeFilmstripBytes(encoded, maxEdge)
    if (photoRequestCurrent(generation)) return bitmap
    bitmap?.recycle()
    return null
  }

  /**
   * Fetch a remote image, going through [mediaCache] when one is active (Immich/WebDAV): a hit
   * decodes straight from disk with no network; a miss downloads the bytes, caches them, and
   * decodes. SMB (a custom [remoteFetch]) and the uncached sources fall back to the direct path.
   */
  private fun fetchRemoteImage(
      url: String, maxEdge: Int = 2400, headers: Map<String, String> = remoteHeaders,
      fetch: ((String, Int) -> Bitmap?)? = remoteFetch,
  ): Bitmap? {
    val generation = transport.generation.get()
    if (!photoRequestCurrent(generation)) return null
    val cache = mediaCache
    if (cache != null && fetch == null) {
      cache.getIfPresent(url, isVideo = false)?.let { f ->
        if (showsPhotoDate) captureDates.readFile(url, f.path)
        runCatching { decodeBoundedFile(f.path, maxEdge) }.getOrNull()?.let { return it }
      }
      val bytes = runCatching { downloadBytes(url, headers, generation) }.getOrNull() ?: return null
      if (!photoRequestCurrent(generation)) return null
      if (showsPhotoDate) captureDates.readStream(url) { bytes.inputStream() }
      cache.putImage(url, bytes)
      if (!photoRequestCurrent(generation)) return null
      return decodeBoundedBytes(bytes, maxEdge)
    }
    // An SMB miss is not an HTTP URL; let the source fail rather than retrying another transport.
    return if (fetch != null) fetch(url, maxEdge) else downloadBitmap(url, headers, maxEdge, generation)
  }

  private fun downloadBytes(spec: String, headers: Map<String, String>, generation: Long): ByteArray? =
      transport.downloadBytes(spec, headers, generation)

  /** Stream an authed HTTP GET straight to [dst] (for the video prefetch source). */
  private fun downloadToFile(spec: String, headers: Map<String, String>, dst: java.io.File): Boolean =
      transport.downloadToFile(spec, headers, dst) { hostActive && !stopped }

  /**
   * Background-warm the video cache: for each not-yet-cached video, pull the source once,
   * transcode it to a screen-sized derivative, and commit it. One clip at a time (single-thread
   * [transcodeIo]) so a wall of Portals doesn't thrash — the first loop still streams originals;
   * every loop after is local. Guarded by [prefetchRunning] so overlapping advances don't stack
   * workers.
   *
   * Warms in *playlist order from the current position* ([prefetchOrder]) so the clips about to
   * be shown are cached first, and **stops when the cache runs out of room** ([MediaCache.hasRoom])
   * — on an album bigger than the budget, pressing on would evict warm entries to add cold ones,
   * turning the cache into a treadmill that re-hits the server forever.
   */
  private fun schedulePrefetch() {
    val cache = mediaCache ?: return
    val tc = transcoder ?: return
    if (stopped || !hostActive || prefetchRunning || prefetchFull || !tc.isIdle) return
    // Snapshot playlist order + headers on the UI thread (both are mutated here only).
    val queue = PhotoFrameDeck.prefetchOrder(remoteUrls, remoteVideos, remoteIndex)
    if (queue.isEmpty()) return
    val headers = remoteHeaders
    prefetchRunning = true
    // execute can only reject after stop() shut the executor down; reset the guard and move on.
    runCatching {
          transcodeIo.execute {
            var built = 0
            var failed = 0
            try {
              for (url in queue) {
                if (stopped || !hostActive || !remoteMode || !tc.isIdle ||
                    Thread.currentThread().isInterrupted) break
                if (!cache.hasRoom()) {
                  prefetchFull = true
                  Log.i(TAG, "prefetch: cache full at ${cache.sizeBytes() / MB}MB; stopping (album larger than budget)")
                  break
                }
                if (cache.isCached(url, isVideo = true)) continue
                val target = cache.videoFile(url)
                val srcTmp = cache.uniqueTempFor(java.io.File(target.path + ".src"))
                val outTmp = cache.uniqueTempFor(target)
                try {
                  if (!downloadToFile(url, headers, srcTmp)) {
                    if (!hostActive || stopped) break
                    failed++
                    Log.w(TAG, "prefetch: download failed for ${Http.logSafeUrl(url)}")
                    continue
                  }
                  if (runCatching { tc.transcode(srcTmp, outTmp) { hostActive && !stopped } }.getOrDefault(false) &&
                      hostActive && !stopped &&
                      cache.commit(outTmp, target)) {
                    built++
                    Log.i(
                        TAG,
                        "prefetch: cached ${target.name} (${srcTmp.length() / MB}MB -> ${target.length() / MB}MB)")
                  } else {
                    failed++ // transcode already logged its own reason under ImmortalTranscode
                  }
                } finally {
                  // A pending native cancel retains file ownership until its worker acknowledges.
                  if (!VideoExportOwnership.owns(srcTmp)) runCatching { srcTmp.delete() }
                  if (!VideoExportOwnership.owns(outTmp)) runCatching { outTmp.delete() }
                }
              }
            } finally {
              prefetchRunning = false
              if (built + failed > 0) {
                Log.i(TAG, "prefetch pass done: $built cached, $failed failed, cache=${cache.sizeBytes() / MB}MB")
              }
            }
          }
        }
        .onFailure { prefetchRunning = false }
  }

  // Ken Burns overscan: the photo is scaled to this at the zoomed end / throughout a pan, giving
  // pan styles room to travel without exposing the black background behind the image.
  private val BIG = 1.12f
  // Cap on consecutive shared-album re-resolves before yielding to the built-in feed (a real
  // sustained outage), reset on any successful photo. See [reresolveOrFallback].
  private val MAX_RERESOLVE = 3
  /** The engine page fades its first photo in over 0.7 s (styles.css .ss-entry); shown after that. */
  private val ENGINE_ENTRY_MS = 900L
  private val SWIPE_BACK_MS = 220L
  private val MAX_SHOWN_IDS = 64
  private val ENGINE_REVEAL_MS = 1_500L
  private val ENGINE_COVER_TIMEOUT_MS = 60_000L
  private fun dp(v: Int): Int = views.dp(v)

  internal companion object {
    /** A web-page source that failed to load is tried again after this. */
    const val WEB_PAGE_RETRY_MS = 60_000L
    /**
     * The view size (w × h) that makes a [videoW]×[videoH] clip cover a [screenW]×[screenH]
     * screen with its aspect preserved — the geometry behind [applyVideoFit]'s fill mode. Null
     * when any dimension is unknown (callers fall back to match-parent letterboxing). Clamped to
     * at least the screen so rounding never leaves a hairline of background showing. Pure.
     */
    internal fun videoCoverSize(videoW: Int, videoH: Int, screenW: Int, screenH: Int): Pair<Int, Int>? {
      if (videoW <= 0 || videoH <= 0 || screenW <= 0 || screenH <= 0) return null
      val scale = maxOf(screenW.toDouble() / videoW, screenH.toDouble() / videoH)
      return Pair(
          Math.round(videoW * scale).toInt().coerceAtLeast(screenW),
          Math.round(videoH * scale).toInt().coerceAtLeast(screenH))
    }

    const val TAG = "ImmortalPhotoFrame"
    /** The turns of a big library are read this long after the start, or later while no photo is up yet. */
    const val TURNS_DELAY_MS = 30_000L
    const val TURNS_TRIES = 10
    const val MB = 1024L * 1024L
    // Below this computed budget the cache isn't worth enabling: every write would evict
    // something at least as warm, so it would only add churn. See [enableMediaCache].
    const val MIN_CACHE_BUDGET_BYTES = 256L * 1024L * 1024L

    // Delay before the engine's scaled-copy cache starts warming (lets Chromium cold-start first).
    const val ENGINE_WARM_DELAY_MS = 20_000L
    // Descriptive UA — Wikimedia's API policy asks for an identifiable agent + contact.
    const val USER_AGENT = "Immortal/1.0 (+https://github.com/starbrightlab/immortal)"
  }
}
