/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Tells when a camera counts as gone, once per outage. Before its first picture: after [tries] without one. Afterwards:
 * after [silentMs] without a new one, whatever the connection does meanwhile. A camera that is slower than that but does
 * deliver gets twice the longest of its last [GAPS] waits, so the page doesn't go back and forth. Any thread.
 */
internal class CameraOutage(private val tries: Int, private val silentMs: Long = SILENT_MS) {
  private var misses = 0
  private var lastMs: Long? = null
  private val gapsMs = ArrayDeque<Long>()
  private var told = false

  @Synchronized fun picture(nowMs: Long) {
    lastMs?.let { gapsMs.addLast(nowMs - it); if (gapsMs.size > GAPS) gapsMs.removeFirst() }
    lastMs = nowMs
    misses = 0
    told = false
  }

  /** A try brought no picture. True when that begins the outage of a camera that never showed one. */
  @Synchronized fun missed(): Boolean {
    misses++
    if (lastMs != null || told || misses < tries) return false
    told = true
    return true
  }

  /** Asked every second or so. True when the picture on the screen has just become too old to be called live. */
  @Synchronized fun silent(nowMs: Long): Boolean {
    val last = lastMs ?: return false
    if (told || nowMs - last < (2 * (gapsMs.maxOrNull() ?: 0L)).coerceIn(silentMs, MAX_SILENT_MS)) return false
    told = true
    return true
  }

  companion object {
    const val SILENT_MS = 11_000L
    /** A camera that sends now and then in a hurry is still a slow one. */
    const val GAPS = 5
    /** Also for the slowest camera, and after an outage, whose length looks like a pace. */
    const val MAX_SILENT_MS = 40_000L
  }
}

/**
 * Live pictures of a Home Assistant camera for the doorbell card and the full camera view.
 * First HA's MJPEG proxy (`/api/camera_proxy_stream/<camera>`); if that gives no frame within
 * [FIRST_FRAME_MS] or breaks, a snapshot loop (`/api/camera_proxy/<camera>`) about once a second.
 * Frames are downsampled to at most [MAX_WIDTH] wide and delivered on the main thread. [stop]
 * ends everything; a stopped feed never delivers again. Never logs the address or the token.
 *
 * With [onPicture] every frame is reported with a hash of its bytes, and a frame identical to the
 * last one is not decoded again (the bitmap is null): the Control Center judges "live" on that.
 * Without [snapshotFallback] the feed ends (via [onUnavailable]) when the stream does.
 */
internal class HaCameraFeed(
    context: Context,
    private val camera: String,
    private val onFrame: (Bitmap) -> Unit,
    private val onUnavailable: () -> Unit,
    private val snapshotFallback: Boolean = true,
    private val onPicture: ((Bitmap?, Long) -> Unit)? = null,
) {
  private val app = context.applicationContext
  private val main = Handler(Looper.getMainLooper())
  @Volatile private var stopped = false
  @Volatile private var call: Call? = null
  @Volatile private var lastFrameAt = 0L
  private val outage = CameraOutage(MAX_SNAPSHOT_FAILURES)
  private val silence = object : Runnable {
    override fun run() {
      if (stopped) return
      // The last picture would stay on the screen as if it were live.
      if (outage.silent(SystemClock.elapsedRealtime())) onUnavailable()
      main.postDelayed(this, SILENCE_CHECK_MS)
    }
  }
  private var sampleSize = 0
  private var lastHash = 0L
  private var statsFrom = 0L
  private var statsFrames = 0
  private var statsDistinct = 0

  fun start() {
    if (!HaConfig.isConfigured(app) || !DoorbellEntities.isCamera(camera)) { main.post { if (!stopped) onUnavailable() }; return }
    if (snapshotFallback) main.postDelayed(silence, SILENCE_CHECK_MS) // without it the owner judges the age itself
    thread(name = "hearthpane-camera", isDaemon = true) { run() }
  }

  fun stop() {
    stopped = true
    main.removeCallbacks(silence)
    runCatching { call?.cancel() }
  }

  private fun run() {
    val base = HaConfig.baseUrl(app)
    val headers = HaConfig.authHeaders(app)
    val streamed = runCatching { stream(DoorbellUrls.stream(base, camera), headers) }
        .onFailure { if (!stopped) Log.i(TAG, "camera stream ended (${it.javaClass.simpleName})${if (snapshotFallback) "; using snapshots" else ""}") }
    if (stopped) return
    if (!snapshotFallback) { Log.i(TAG, "camera stream ended"); main.post { if (!stopped) onUnavailable() }; return }
    if (streamed.isSuccess) Log.i(TAG, "camera stream closed; using snapshots")
    snapshots(DoorbellUrls.snapshot(base, camera), headers)
  }

  private fun stream(url: String, headers: Map<String, String>) {
    val request = Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
    val c = (if (snapshotFallback) fallbackStreamClient else streamClient).newCall(request).also { call = it }
    val started = System.currentTimeMillis()
    val watchdog = Runnable { if (lastFrameAt == 0L) runCatching { c.cancel() } }
    main.postDelayed(watchdog, FIRST_FRAME_MS)
    try {
      c.execute().use { response ->
        if (!response.isSuccessful) throw IllegalStateException("HTTP ${response.code}")
        val input = response.body?.byteStream() ?: return
        val scanner = MjpegScanner()
        val buffer = ByteArray(READ_BUFFER)
        while (!stopped) {
          val n = input.read(buffer)
          if (n < 0) return
          val frame = scanner.feed(buffer, n).lastOrNull()
          if (frame != null && System.currentTimeMillis() - lastFrameAt >= MIN_FRAME_GAP_MS) deliver(frame)
          if (lastFrameAt == 0L && System.currentTimeMillis() - started > FIRST_FRAME_MS) return
        }
      }
    } finally {
      main.removeCallbacks(watchdog)
    }
  }

  private fun snapshots(url: String, headers: Map<String, String>) {
    while (!stopped) {
      val bytes = runCatching {
        val request = Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        snapshotClient.newCall(request).also { call = it }.execute().use { r -> if (r.isSuccessful) r.body?.bytes() else null }
      }.getOrNull()
      if (!(bytes != null && deliver(bytes)) && outage.missed()) main.post { if (!stopped) onUnavailable() }
      runCatching { Thread.sleep(SNAPSHOT_INTERVAL_MS) }
    }
  }

  private fun deliver(jpeg: ByteArray): Boolean {
    val picture = onPicture
    if (picture != null) {
      val hash = CcCamLiveness.hash(jpeg)
      count(hash != lastHash)
      if (hash == lastHash && lastFrameAt > 0) { lastFrameAt = System.currentTimeMillis(); main.post { if (!stopped) picture(null, hash) }; return true }
      val bitmap = decode(jpeg) ?: return false
      lastHash = hash
      lastFrameAt = System.currentTimeMillis()
      main.post { if (!stopped) picture(bitmap, hash) }
      return true
    }
    val bitmap = decode(jpeg) ?: return false
    lastFrameAt = System.currentTimeMillis()
    outage.picture(SystemClock.elapsedRealtime())
    main.post { if (!stopped) onFrame(bitmap) }
    return true
  }

  /** Frame rate for the logs, every [STATS_MS]: how many frames, how many actually new. */
  private fun count(distinct: Boolean) {
    val now = System.currentTimeMillis()
    if (statsFrom == 0L) statsFrom = now
    statsFrames++
    if (distinct) statsDistinct++
    if (now - statsFrom >= STATS_MS) {
      val s = (now - statsFrom) / 1000.0
      Log.i(TAG, "camera mjpeg: %.1f fps, %.1f new/s".format(statsFrames / s, statsDistinct / s))
      statsFrom = now; statsFrames = 0; statsDistinct = 0
    }
  }

  private fun decode(jpeg: ByteArray): Bitmap? {
    if (sampleSize == 0) {
      val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
      BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
      if (bounds.outWidth <= 0) return null
      var s = 1
      while (bounds.outWidth / (s * 2) >= MAX_WIDTH) s *= 2
      sampleSize = s
    }
    return BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = sampleSize })
  }

  companion object {
    private const val TAG = "HearthpaneCamera"
    const val FIRST_FRAME_MS = 6_000L
    const val SNAPSHOT_INTERVAL_MS = 1_000L
    /** At most ~8 decoded frames a second: plenty for a door, light on a Portal. */
    private const val MIN_FRAME_GAP_MS = 120L
    private const val MAX_SNAPSHOT_FAILURES = 3
    private const val STATS_MS = 10_000L
    private const val MAX_WIDTH = 1280
    private const val READ_BUFFER = 16 * 1024
    private const val CONNECT_S = 8L
    private const val STREAM_READ_S = 15L
    /** Home Assistant streams only changed pictures. One that stands still is asked for before it counts as stopped. */
    private const val FALLBACK_STREAM_READ_S = 6L
    private const val SILENCE_CHECK_MS = 1_000L
    private const val SNAPSHOT_READ_S = 8L

    private val streamClient by lazy {
      OkHttpClient.Builder().connectTimeout(CONNECT_S, TimeUnit.SECONDS).readTimeout(STREAM_READ_S, TimeUnit.SECONDS).build()
    }
    private val fallbackStreamClient by lazy {
      streamClient.newBuilder().readTimeout(FALLBACK_STREAM_READ_S, TimeUnit.SECONDS).build()
    }
    private val snapshotClient by lazy {
      streamClient.newBuilder().readTimeout(SNAPSHOT_READ_S, TimeUnit.SECONDS).build()
    }
  }
}
