/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.immortal.launcher.Calling
import com.immortal.launcher.FleetConfig
import com.immortal.launcher.HouseholdBus
import com.immortal.launcher.JarvisHandoff
import com.immortal.launcher.NogapHandoff
import com.immortal.launcher.RemoteCompanionJarvis
import com.immortal.launcher.RemoteCompanionStore
import com.immortal.launcher.RemoteDiscovery
import com.immortal.launcher.jarvis.wake.monitor.WakeMonitor
import com.immortal.launcher.jarvis.wake.monitor.WakeMonitorDebug
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.util.concurrent.Executors

/**
 * "Hey Jarvis" while a Hearthpane screen — the idle photo frame Activity included — is in front (D6). On these Android 10 Portals only the top app hears the
 * mic, so Jarvis can't listen behind Hearthpane; Hearthpane listens instead and, on a wake, opens Jarvis's floating
 * card straight into listening. The Android shell around [WakePolicy]: it gathers the facts, starts or stops the
 * [WakeMic] on every change, and hands a wake to [JarvisHandoff]. Main thread only (callbacks hop to it).
 *
 * Stops are immediate and starts wait [START_DELAY_MS], so moving between Hearthpane screens, or Jarvis's card
 * closing, never churns the mic or races Jarvis for it.
 */
internal object HearthpaneWake {
  private const val TAG = "HearthpaneWake"
  /** [WakeLog] engine label for an openWakeWord try that came close but didn't fire. */
  const val NEAR_MISS = "oww-near"
  /** [WakeLog] engine label for an openWakeWord fire the stage-2 verifier stopped. */
  const val VERIFIER_REJECT = "oww-rejected"
  /** How long after a wake under Jarvis's card the fresh turn may still open (the card closes in ~0.5 s). */
  private const val REOPEN_WINDOW_MS = 2_500L
  private const val START_DELAY_MS = 300L
  private const val RETRY_MS = 2_000L
  private const val MAX_RETRY_MS = 60_000L
  private const val MINUTE_MS = 60_000L
  // Give Jarvis well past its bounded read window to consume the handoff buffer, then delete it (privacy).
  private const val NOGAP_CLEANUP_MS = 12_000L

  private val main = Handler(Looper.getMainLooper())
  private val loader = Executors.newSingleThreadExecutor { Thread(it, "hearthpane-wake-load").apply { isDaemon = true } }
  private lateinit var app: Context
  private lateinit var signals: WakeSignals
  private lateinit var jarvisRecording: JarvisRecording
  private var resumed: WeakReference<Activity>? = null
  /**
   * A wake heard under Jarvis's closing card, waiting for the card to go: Jarvis treats a second card intent as "close",
   * so the fresh turn opens when the screen behind resumes ([REOPEN_WINDOW_MS]). Uptime of that wake, or 0.
   */
  private var reopenAfterCardMs = 0L
  /** The started (visible) Hearthpane screen, paused or not: what a wake under Jarvis's card opens Jarvis from. */
  private var visible: WeakReference<Activity>? = null
  @Volatile private var callActive = false
  private var handoff = WakeHandoff()
  private var model: WakeWordModel? = null
  private var modelState = ModelState.UNLOADED
  // The wake word the currently loaded [model] was loaded for, so a setting change can reload the matching model.
  private var loadedWakeWord: WakeWord? = null
  // The monitor-mode the current [mic] was built for, so toggling the dry-run switch rebuilds the mic in the new mode.
  private var loadedMonitorMode: Boolean? = null
  private var mic: WakeMic? = null
  // The opt-in openWakeWord engine ([OpenWakeWordWakeConfig], default OFF). When enabled it replaces [mic] as the sole
  // wake mic; when off it stays null and every path below behaves exactly as before. Either engine, never both.
  private var oww: OpenWakeWordWake? = null
  /** Listen-only room recording when [WakeEngineChoice.RECORD] is chosen; null otherwise. */
  private var roomCapture: RoomCapture? = null
  /** The threshold [oww] was built with; a fleet `wake_threshold` change rebuilds it ([reloadIfEngineChanged]). */
  private var owwBuiltThreshold: Float? = null
  /** The verifier mode + staged file [oww] was built with ([WakeVerifierMode.signature]). */
  private var owwBuiltVerifier: String? = null
  /** Whether [oww] was built with the livekit scorer; switching scorers rebuilds it. */
  private var owwBuiltLivekit: Boolean? = null
  // Written on the main thread, read by the fleet status thread ([decisionLabel]).
  private val decisionState = MutableStateFlow<WakePolicy.Decision?>(null)
  private var lastDecision: WakePolicy.Decision?
    get() = decisionState.value
    set(value) { decisionState.value = value }

  /** The live listen/pause decision, for the Settings row ([WakeStatusText]). */
  val decision: StateFlow<WakePolicy.Decision?> = decisionState.asStateFlow()

  /** The live listen/pause decision for the fleet `wake_engine` status, so "is it hearing the room?" is one call. */
  fun decisionLabel(): String = WakePolicy.label(lastDecision)
  private var jarvisWakeChecked = false
  private var retryMs = RETRY_MS
  private var startPending = false
  private val listeningState = MutableStateFlow(false)
  // True while a wake is waiting out the distributed-arbitration window: keeps the "heard you"
  // indicator lit for instant feedback even though the mic has paused to hand off (D-ESP).
  private var arbitrating = false
  // True only from when a wake word is actually heard until Jarvis opens (or a clearer Portal wins, or the
  // detector pauses). Drives the orb's breathing ring, which must NOT animate during the 24/7 passive-listening
  // session — [listening] stays true that whole time, so animating on it pegged a ~60fps redraw on an always-on
  // panel for a cue that, being permanently on, told the user nothing.
  private val engagedState = MutableStateFlow(false)
  /** Implicit enrollment: a clearly-passed wake waiting to prove itself a real Jarvis session ([SpeakerAdoptionGate]). */
  private var adoption = SpeakerAdoptionGate()
  private val adoptionCheck = Runnable { adoptIfDue() }
  private val startRunnable = Runnable { startPending = false; startNow() }
  private val minuteTick = Runnable { evaluate() }

  /**
   * Echo-Spatial-Perception across Portals: on a wake, claim it to the household and open Jarvis
   * only if this Portal heard it clearest. Thin glue over the pure [WakeArbiter]; built lazily so
   * [app] and friends are initialised. Delay runs on [main]; peer claims hop to [main] too.
   */
  private val arbitration: WakeArbitration by lazy {
    WakeArbitration(
        enabled = { JarvisWakeConfig.load(app).arbitrateAcrossPortals },
        // Wait only for peers that really wake: a discovered Portal with wake off never claims ([WakePeerLog]).
        peersKnown = {
          runCatching { RemoteDiscovery.peersJson().length() > 0 && WakePeerLog.anyRecent(app) }.getOrDefault(false)
        },
        selfId = { RemoteCompanionStore.cachedId(app).orEmpty() },
        selfRoom = { FleetConfig.name(app) },
        now = { SystemClock.uptimeMillis() },
        broadcast = { body -> HouseholdBus.send(app, WakeClaimCodec.TYPE, body) },
        delay = WakeArbitration.Delay { delayMs, block ->
          val runnable = Runnable(block)
          main.postDelayed(runnable, delayMs)
          val cancel: () -> Unit = { main.removeCallbacks(runnable) }
          cancel
        },
        onOpen = ::openJarvisFromWake,
        onYield = ::yieldToClearer,
        onWaiting = { arbitrating = true; publishListening() },
    )
  }

  private enum class ModelState { UNLOADED, LOADING, READY, FAILED }

  fun install(application: Application) {
    app = application.applicationContext
    WakeHere.migrate(app) // before the fleet agent or a peer can reach this Portal
    signals = WakeSignals(app, main) { evaluate() }
    signals.register()
    jarvisRecording = JarvisRecording(app, main)
    MicClaims.onChange = { main.post { evaluate() } }
    // A peer Portal's signed wake claim (bus verifies the household seal, freshness and self before us).
    HouseholdBus.register(WakeClaimCodec.TYPE) { _, message ->
      val fromId = message.from
      val body = message.body
      loader.execute { WakePeerLog.record(app, fromId) } // this peer wakes: arbitrate with it from now on
      main.post { arbitration.onPeerClaim(fromId, body) }
    }
    application.registerActivityLifecycleCallbacks(Lifecycle)
    WakeEarcon.preload(application)
    // Who else records decides whether a screen under Jarvis's card may listen ([WakePolicy.Facts.underCardIdle]):
    // re-decide the moment Jarvis lets go of the mic (its closing countdown) or takes it again (Ask more).
    application.getSystemService(android.media.AudioManager::class.java)?.registerAudioRecordingCallback(
        object : android.media.AudioManager.AudioRecordingCallback() {
          override fun onRecordingConfigChanged(configs: MutableList<android.media.AudioRecordingConfiguration>) = evaluate()
        }, main)
    com.immortal.launcher.jarvis.JarvisPrivacy.install(application)
    CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
      Calling.state.map { it.busy }.distinctUntilChanged().collect { busy ->
        callActive = busy
        evaluate()
      }
    }
  }

  /** The dream, a Hearthpane call and camera 0 as last seen, for [com.immortal.launcher.jarvis.JarvisPrivacy]. Any thread. */
  fun dreaming(): Boolean = ::signals.isInitialized && signals.dreaming

  fun cameraInUse(): Boolean = ::signals.isInitialized && signals.cameraInUse

  fun callActive(): Boolean = callActive

  /** True while the detector is really listening ([WakeIndicator]): drives the ember dot on Home and the frame. */
  val listening: StateFlow<Boolean> = listeningState.asStateFlow()

  /**
   * True only while actively engaging a heard wake (from the wake until Jarvis opens, a clearer Portal wins, or
   * the detector pauses). This — not [listening] — drives the Jarvis orb's breathing ring, so the ring stays
   * still through the always-on passive-listening session and breathes only when Jarvis has actually heard you.
   */
  val engaged: StateFlow<Boolean> = engagedState.asStateFlow()

  /**
   * Operator test (fleet `wake_simulate`): run the exact path a heard "Hey Jarvis" takes, at [score], without a voice.
   * Lets the under-card re-open be verified on a Portal. Any thread.
   */
  fun simulateWake(score: Float) {
    main.post { if (::app.isInitialized) handleWake(SystemClock.uptimeMillis(), score) }
  }

  /** A setting changed (Settings › Jarvis, or the phone remote): decide again. Any thread. */
  fun refresh(@Suppress("UNUSED_PARAMETER") context: Context) {
    main.post {
      if (::app.isInitialized) {
        jarvisWakeChecked = false // turned back on: check Jarvis's background wake again
        reloadModelIfWakeWordChanged()
        reloadMicIfMonitorModeChanged()
        reloadIfEngineChanged()
        evaluate()
      }
    }
  }

  /**
   * The wake word is loaded once per process; a setting change leaves the old word's model running. When the chosen
   * word no longer matches the loaded one, drop the model (and the mic that wraps it) so the next capture session
   * loads the newly-selected one. Main thread.
   */
  private fun reloadModelIfWakeWordChanged() {
    val loaded = loadedWakeWord ?: return // nothing loaded yet: loadModel() will read the current word
    if (WakeWord.current(app) == loaded) return
    Log.i(TAG, "wake word changed to '${WakeWord.current(app).setting}'; reloading its model")
    mic?.stop()
    mic = null
    model?.close()
    model = null
    loadedWakeWord = null
    modelState = ModelState.UNLOADED
  }

  /**
   * The dry-run measurement switch was flipped (operator Fleet action). The loaded model is fine; only the mic needs
   * rebuilding so it starts (or stops) suppressing handoffs and writing snippets. Drop the mic so the next capture
   * session builds one in the new mode. Main thread.
   */
  private fun reloadMicIfMonitorModeChanged() {
    val loaded = loadedMonitorMode ?: return // no mic built yet: startNow() reads the current mode
    if (WakeMonitorDebug.isOn(app) == loaded) return
    Log.i(TAG, "wake monitor mode changed to ${WakeMonitorDebug.isOn(app)}; rebuilding the detector")
    mic?.stop()
    mic = null
    oww?.delete()
    oww = null
    loadedMonitorMode = null
  }

  /**
   * The per-Portal engine choice changed ([WakeEngineChoice], fleet `wake_engine`): stop the engine that should no longer
   * run, so [evaluate] finds nothing capturing and [startNow] starts the chosen one. Main thread.
   */
  private fun reloadIfEngineChanged() {
    val record = WakeEngineChoice.recording(app)
    if (!record && roomCapture != null) { Log.i(TAG, "room capture off"); roomCapture?.stop(); roomCapture = null }
    if (record) { mic?.stop(); oww?.delete(); oww = null }
    val wantOww = OpenWakeWordWakeConfig.isEnabled(app)
    if (wantOww && mic?.active == true) {
      Log.i(TAG, "wake engine -> openWakeWord")
      mic?.stop()
    }
    if (!wantOww && oww != null) {
      Log.i(TAG, "wake engine -> microWakeWord")
      oww?.delete()
      oww = null
    }
    // The threshold is fixed when the engine is built: a live tune left it on the old value until a restart (2026-12-05).
    val built = owwBuiltThreshold
    val scorerChanged = owwBuiltLivekit != null && owwBuiltLivekit != WakeEngineChoice.livekit(app)
    if (wantOww && oww != null && scorerChanged) { Log.i(TAG, "wake scorer changed; rebuilding"); oww?.delete(); oww = null }
    val verifierChanged = owwBuiltVerifier != null && owwBuiltVerifier != WakeVerifierMode.signature(app)
    if (wantOww && oww != null && verifierChanged) {
      Log.i(TAG, "wake verifier changed; rebuilding")
      oww?.delete()
      oww = null
    }
    if (wantOww && oww != null && built != null && built != OpenWakeWordWakeConfig.threshold(app)) {
      Log.i(TAG, "wake threshold ${"%.2f".format(built)} -> ${"%.2f".format(OpenWakeWordWakeConfig.threshold(app))}; rebuilding")
      oww?.delete()
      oww = null
    }
  }

  private fun facts(now: Long): WakePolicy.Facts {
    val host = resumed?.get()
    val audio = signals.audio()
    return WakePolicy.Facts(
        // The person's switch on this Portal decides, whatever engine is chosen; room capture (`record`) needs it too.
        enabled = WakeHere.isOn(app),
        operatorOff = WakeEngineChoice.off(app),
        micPermission = app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED,
        jarvisInstalled = jarvisInstalled(),
        modelReady = modelState != ModelState.FAILED,
        screenInteractive = app.getSystemService(PowerManager::class.java)?.isInteractive != false,
        dreaming = signals.dreaming,
        hostResumed = host != null,
        underCardIdle = host == null && visible?.get()?.isFinishing == false && !othersRecording(),
        callActive = callActive,
        systemCall = audio.systemCall,
        micMuted = audio.micMuted,
        cameraInUse = signals.cameraInUse,
        micClaimed = MicClaims.active,
        handingOff = handoff.active(now),
        muted = WakeMute.isMuted(app, System.currentTimeMillis()),
    )
  }

  /** Another app is capturing: any active recording beyond our own engine's. */
  private fun othersRecording(): Boolean {
    val configs = app.getSystemService(android.media.AudioManager::class.java)?.activeRecordingConfigurations ?: return false
    return configs.size > if (detectorActive()) 1 else 0
  }

  private fun evaluate() {
    val now = SystemClock.uptimeMillis()
    val decision = WakePolicy.decide(facts(now))
    if (decision != lastDecision) {
      Log.i(TAG, if (decision is WakePolicy.Decision.Pause) "paused: ${decision.reason.log}" else "listening")
      lastDecision = decision
    }
    // While wake listens, keep Jarvis warm (at most every 10 min) so a wake after hours of idle opens a warm card.
    if (decision is WakePolicy.Decision.Listen) com.immortal.launcher.jarvis.JarvisKeepWarm.onListening(app)
    main.removeCallbacks(minuteTick)
    if (resumed?.get() != null) main.postDelayed(minuteTick, MINUTE_MS - System.currentTimeMillis() % MINUTE_MS)
    if (decision is WakePolicy.Decision.Pause) {
      cancelStart()
      val handingOff = decision.reason == WakePolicy.Reason.HANDING_OFF
      // Keep the orb breathing through the post-wake warm-mic handoff; rest it for any other pause.
      engagedState.value = OrbEngagement.afterPause(handingOff, engagedState.value)
      if (handingOff) {
        // The warm-mic bridge ends itself when Jarvis records ([JarvisRecording]) or after 1.5 s.
        main.postDelayed(minuteTick, WakeHandoff.EXPIRY_MS)
      } else {
        stopDetector()
      }
      publishListening()
      return
    }
    if (!detectorActive()) scheduleStart(START_DELAY_MS)
    publishListening()
  }

  private fun publishListening() {
    listeningState.value = arbitrating || WakeIndicator.shown(lastDecision, detectorActive())
  }

  /** True while either wake engine is capturing. [oww] is null unless the openWakeWord flag is on. */
  private fun detectorActive(): Boolean = mic?.active == true || oww?.active == true || roomCapture?.active == true

  /** Stop whichever wake engine is live. Null-safe, so it is a no-op for the engine that isn't running. */
  private fun stopDetector() {
    mic?.stop()
    oww?.stop()
    roomCapture?.stop()
  }

  private fun scheduleStart(delayMs: Long) {
    if (startPending) return
    startPending = true
    main.postDelayed(startRunnable, delayMs)
  }

  private fun cancelStart() {
    startPending = false
    main.removeCallbacks(startRunnable)
  }

  private fun startNow() {
    if (WakePolicy.decide(facts(SystemClock.uptimeMillis())) != WakePolicy.Decision.Listen) return
    if (!jarvisWakeChecked) {
      jarvisWakeChecked = true
      loader.execute(::turnOffJarvisBackgroundWake)
    }
    // Engine-selection seam: the opt-in openWakeWord engine when its flag is on and its models load, else the bundled
    // microWakeWord detector exactly as before (the fallback). A single branch; nothing below changes when the flag is off.
    if (WakeEngineChoice.recording(app)) {
      (roomCapture ?: RoomCapture(app).also { roomCapture = it }).start()
      publishListening()
      return
    }
    if (OpenWakeWordWakeConfig.isEnabled(app) && startOpenWakeWord()) return
    val loaded = model
    if (loaded == null) return loadModel()
    val current = mic ?: buildMic(loaded).also { mic = it }
    current.start()
    publishListening()
  }

  /**
   * Start the openWakeWord engine, building it lazily. Returns false when its models are not bundled so [startNow] falls
   * back to the microWakeWord detector. In the dry-run measurement mode the engine gets a [WakeMonitor] exactly like the
   * bundled mic, so near-misses are logged/snippetted and no wake opens Jarvis.
   */
  private fun startOpenWakeWord(): Boolean {
    val engine = oww ?: run {
      val monitorOn = WakeMonitorDebug.isOn(app)
      loadedMonitorMode = monitorOn
      val monitor = if (monitorOn) WakeMonitor.open(app) else null
      if (monitorOn) Log.i(TAG, "WAKE MONITOR: dry-run mode ON (openWakeWord) — handoffs suppressed; snippets to ${WakeMonitor.path(app)}")
      // Zero-gap handoff: wire the same warm-mic sink as the bundled mic ([buildMic]) so the command spoken in one
      // breath after the wake word reaches Jarvis; null in monitor mode, which must never hand off.
      val nogap = if (monitorOn) null else WakeMic.Nogap { pcm -> NogapHandoff.write(app, pcm) }
      val (verifier, enforce) = WakeVerifierMode.load(app)
      owwBuiltVerifier = WakeVerifierMode.signature(app)
      val livekit = if (WakeEngineChoice.livekit(app)) LiveKitScorer.create(app) else null
      // The livekit path never runs the legacy stage-2 verifier (passed as null below), so only log it when it is used.
      if (verifier != null && livekit == null) Log.i(TAG, "openWakeWord stage 2: verifier ${if (enforce) "enforcing" else "shadow"} " +
          "(threshold ${"%.3f".format(verifier.threshold)})")
      // Stage 3 rides the verifier mode (enforce / shadow / off) on the livekit scorer; built on the capture thread.
      val speakerMode = WakeVerifierMode.mode(app)
      val speakerFactory: (() -> SpeakerVerifier?)? =
          if (livekit != null && speakerMode != WakeVerifierMode.OFF) ({ SpeakerVerifier.create(app) }) else null
      owwBuiltLivekit = livekit != null
      if (livekit != null) Log.i(TAG, "wake scorer: livekit-wakeword hey_jarvis")
      OpenWakeWordWake.create(app, OpenWakeWordWakeConfig.threshold(app).also { owwBuiltThreshold = it }, monitor,
          WakeWord.current(app).label, nogap, OwwEvents, if (livekit != null) null else verifier, enforce, livekit,
          speakerFactory, speakerMode == WakeVerifierMode.ENFORCE)
          ?.also { oww = it }
    } ?: return false
    engine.start()
    publishListening()
    return true
  }

  /**
   * Build the capture mic for the loaded model. In the dry-run measurement mode ([JarvisWakeConfig.wakeMonitorMode])
   * the mic gets a [WakeMonitor] so it suppresses handoffs and records the score envelope and near-miss snippets; off,
   * it is exactly today's mic. The chosen wake word's label rides along for the snippet sidecars.
   */
  private fun buildMic(loaded: WakeWordModel): WakeMic {
    val monitorOn = WakeMonitorDebug.isOn(app)
    loadedMonitorMode = monitorOn
    val monitor = if (monitorOn) WakeMonitor.open(app) else null
    if (monitorOn) Log.i(TAG, "WAKE MONITOR: dry-run mode ON — handoffs suppressed; snippets to ${WakeMonitor.path(app)}")
    // Zero-gap handoff: capture the pre-roll + command for Jarvis, except in monitor mode (which never hands off).
    val nogap = if (monitorOn) null else WakeMic.Nogap { pcm -> NogapHandoff.write(app, pcm) }
    // Stage-2 verifier: the owner's side-loaded personal confirmer, if one is staged (else stage-1 only — no
    // regression). It runs in monitor mode too so its effect can be measured before trusting it to drop fires.
    val verifier = WakeVerifierStore.load(app)
    Log.i(TAG, if (verifier != null) "wake verifier: staged (threshold ${"%.3f".format(verifier.threshold)})"
        else "wake verifier: none staged, stage-1 only")
    return WakeMic(loaded, MicEvents, monitor, WakeWord.current(app).label, nogap, verifier)
  }

  private fun loadModel() {
    if (modelState == ModelState.LOADING) return
    modelState = ModelState.LOADING
    val word = WakeWord.current(app)
    loader.execute {
      val loaded = WakeWordModel.load(app, word)
      main.post {
        model = loaded
        loadedWakeWord = word
        modelState = if (loaded != null) ModelState.READY else ModelState.FAILED
        evaluate()
      }
    }
  }

  /** Loader thread, once per process: Jarvis's own background wake competes for the mic ([JarvisBackgroundWake]). */
  private fun turnOffJarvisBackgroundWake() {
    val body = JarvisBackgroundWake.configurationFor(JarvisWakeConfig.load(app).wakeOnScreens,
        RemoteCompanionJarvis.status(app)) ?: return
    val ok = RemoteCompanionJarvis.configure(app, body).optBoolean("ok")
    Log.i(TAG, if (ok) "turned Jarvis's background wake off (Hearthpane listens on its screens)"
        else "Jarvis's background wake could not be turned off")
  }

  private fun jarvisInstalled(): Boolean = runCatching {
    app.packageManager.getPackageInfo(JarvisHandoff.PACKAGE, 0)
    true
  }.getOrDefault(false)

  private fun handleWake(heardAtMs: Long, score: Float, tonePlayed: Boolean = false) {
    if (!WakeHere.allowed(app)) return // switched off while this wake was on its way here
    retryMs = RETRY_MS
    if (!tonePlayed) WakeEarcon.play(app) // instant "heard you", before arbitration and the card (~1 s)
    // Count it (moment, engine, score; never audio) for the per-Portal engine trial (2026-12-05).
    val engine = if (oww != null && OpenWakeWordWakeConfig.isEnabled(app)) WakeEngineChoice.OWW else WakeEngineChoice.MICRO
    loader.execute { WakeLog.record(app, WakeLog.Event(System.currentTimeMillis(), engine, score)) }
    handoff = handoff.woke(SystemClock.uptimeMillis())
    engagedState.value = OrbEngagement.afterWakeHeard() // start the orb's "heard you" breathing until it resolves.
    evaluate()
    // Let the household arbitrate (Echo Spatial Perception). When alone or the feature is off this
    // calls [openJarvisFromWake] synchronously, so the single-Portal path keeps its old latency.
    arbitration.onLocalWake(score, heardAtMs)
  }

  /** This Portal heard it clearest (or is alone): open Jarvis's card, as the direct handoff did. */
  private fun openJarvisFromWake(heardAtMs: Long) {
    arbitrating = false
    engagedState.value = OrbEngagement.afterResolved() // Jarvis's card takes over the feedback; the orb's ring rests.
    if (!WakeHere.allowed(app)) { // switched off during the arbitration wait: the wake dies with the switch
      adoption = adoption.dropped()
      handoff = WakeHandoff()
      evaluate()
      return
    }
    // Under Jarvis's card the screen is paused but still showing: Jarvis takes a card intent there as "close", so send
    // it (the card goes at once) and open the fresh turn when the screen resumes (Lifecycle.onActivityResumed).
    val underCard = resumed?.get() == null
    if (underCard) reopenAfterCardMs = heardAtMs
    val host = resumed?.get() ?: visible?.get()
    if (host == null || host.isFinishing) {
      Log.i(TAG, "heard ${(loadedWakeWord ?: WakeWord.DEFAULT).label} but no Hearthpane screen is in front any more")
      adoption = adoption.dropped()
      stopDetector()
      return
    }
    Log.i(TAG, "opening Jarvis ${SystemClock.uptimeMillis() - heardAtMs} ms after the wake")
    // Clear any previous wake's handoff buffer so Jarvis never reads a stale command while this one is still being
    // captured on the bridge; the capture thread writes the fresh one at the end of the bridge (NogapHandoff). The
    // delete runs off this launch-critical thread on NogapHandoff's serial IO worker — it is only stale cleanup, so it
    // need not block the launch — and that single worker also guarantees it finishes before the fresh write it queues.
    NogapHandoff.deleteAsync(app)
    // Both engines run a warm-mic bridge after a fire (keeping the mic hot so Jarvis attaches to a running HAL) and
    // self-stop the moment Jarvis's card is really recording — at which point the bridge writes its zero-gap handoff.
    // Whichever engine is live is the one running; the other is null.
    jarvisRecording.watch { mic?.stop(); oww?.stop() }
    if (!JarvisHandoff.launchFromWake(host, heardAtMs)) {
      Log.w(TAG, "Jarvis could not be opened from a wake")
      adoption = adoption.dropped()
      stopDetector()
    } else {
      main.postDelayed({ NogapHandoff.deleteAsync(app) }, NOGAP_CLEANUP_MS)
      // Under the card the screen resumes and re-opens at once: ambiguous, so never adopt from it.
      adoption = if (underCard) adoption.dropped() else adoption.opened(SystemClock.uptimeMillis())
      if (adoption.pending != null) {
        main.removeCallbacks(adoptionCheck)
        main.postDelayed(adoptionCheck, SpeakerAdoptionGate.CONFIRM_MS)
      }
    }
  }

  /** Jarvis stayed open for a clearly-passed wake: adopt it into that person's profile (off the main thread). */
  private fun adoptIfDue() {
    val candidate = adoption.due(SystemClock.uptimeMillis()) ?: return
    adoption = adoption.adopted()
    val engine = oww ?: return
    loader.execute {
      val updated = engine.adoptSpeaker(candidate.match.id, candidate.window) ?: return@execute
      val wakes = updated.person(candidate.match.id)?.implicitWakes ?: 0
      main.post {
        // The live engine already has the new profiles; record the new file so a refresh does not rebuild it.
        if (oww === engine) owwBuiltVerifier = WakeVerifierMode.signature(app)
        Log.i(TAG, "stage 3: adopted a wake (speaker ${"%.2f".format(candidate.match.score)}; " +
            "$wakes/${SpeakerProfiles.IMPLICIT_CAP} adopted)")
      }
    }
  }

  /** A clearer Portal won: suppress this wake, drop the indicator and resume listening. No person data. */
  private fun yieldToClearer(room: String) {
    arbitrating = false
    adoption = adoption.dropped()
    engagedState.value = OrbEngagement.afterResolved() // a clearer Portal won this wake: rest the orb's ring.
    Log.i(TAG, "yielded to a clearer Portal" + if (room.isNotBlank()) " ($room)" else "")
    handoff = WakeHandoff() // we are not handing off after all; let the mic resume for next time.
    evaluate()
  }

  private fun handleEnded(reason: String) {
    publishListening()
    if (reason == "stopped") return
    Log.w(TAG, "listening ended: $reason; retrying in ${retryMs / 1000} s")
    cancelStart()
    scheduleStart(retryMs)
    retryMs = (retryMs * 2).coerceAtMost(MAX_RETRY_MS)
  }

  private object MicEvents : WakeMic.Events {
    override fun onWake(uptimeMs: Long, score: Float) {
      main.post { handleWake(uptimeMs, score) }
    }

    override fun onEnded(reason: String) {
      main.post { handleEnded(reason) }
    }
  }

  /** The openWakeWord engine's detections, routed into the identical wake path as the bundled detector. */
  private object OwwEvents : OpenWakeWordWake.Listener {
    override fun onWake(uptimeMs: Long, score: Float) {
      // The tone plays here, on the capture thread, the instant stage 3 passes; the rest needs the main thread.
      val toned = ::app.isInitialized && runCatching { WakeEarcon.play(app) }.isSuccess
      main.post { handleWake(uptimeMs, score, tonePlayed = toned) }
    }

    override fun onNearMiss(peak: Float) {
      loader.execute { WakeLog.record(app, WakeLog.Event(System.currentTimeMillis(), NEAR_MISS, peak)) }
    }

    override fun onCandidate() {
      if (::app.isInitialized) com.immortal.launcher.jarvis.JarvisKeepWarm.onWakeCandidate(app)
    }

    override fun onVerifierReject(score: Float, verifierScore: Double) {
      loader.execute { WakeLog.record(app, WakeLog.Event(System.currentTimeMillis(), VERIFIER_REJECT, score)) }
    }

    override fun onSpeakerAdoptable(match: SpeakerMatch, window: FloatArray) {
      val heardAt = SystemClock.uptimeMillis()
      main.post { adoption = adoption.heard(SpeakerAdoptionGate.Candidate(match, window, heardAt)) }
    }

    override fun onEnded(reason: String) {
      main.post { handleEnded(reason) }
    }
  }

  private object Lifecycle : Application.ActivityLifecycleCallbacks {
    override fun onActivityResumed(activity: Activity) {
      com.immortal.launcher.jarvis.JarvisKeepWarm.onScreenResumed(activity)
      resumed = WeakReference(activity)
      handoff = handoff.hostResumed()
      adoption = adoption.hostResumed(SystemClock.uptimeMillis()) // Jarvis's card closed: early = a cancelled wake
      val pending = reopenAfterCardMs
      reopenAfterCardMs = 0L
      if (pending != 0L && SystemClock.uptimeMillis() - pending <= REOPEN_WINDOW_MS && WakeHere.allowed(app)) {
        Log.i(TAG, "Jarvis's card closed for the wake; opening a fresh turn")
        JarvisHandoff.launchFromWake(activity, SystemClock.uptimeMillis())
      }
      evaluate()
    }

    override fun onActivityPaused(activity: Activity) {
      if (resumed?.get() === activity) resumed = null
      handoff = handoff.hostPaused()
      evaluate()
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) {
      visible = WeakReference(activity)
      evaluate()
    }

    override fun onActivityStopped(activity: Activity) {
      if (visible?.get() === activity) visible = null
      evaluate()
    }
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
  }
}
