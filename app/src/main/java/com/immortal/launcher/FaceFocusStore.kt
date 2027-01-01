/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * Legacy engine focal points and people weights. Detection runs on a bounded, shared worker;
 * each frame owns a cancellable handle. Initial snapshots and incoming preparations read
 * the shared cache. face_focus.json retains photo ([FaceFocusKeys]) -> comma-separated metadata / ""; new face results
 * append the raw normalized bounds to the existing "fx,fy,weight" fields.
 */
class FaceFocusStore(context: Context) : AutoCloseable {
  // A stalled SDK task may retain this store, but must never retain its Activity/Dream host.
  private val cacheFile = File(context.filesDir, FILE)
  private val cache by lazy { FaceFocusCache(cacheFile) }
  private val work = FaceFocusWork()

  /** One atomic in-memory entry after photosJson has hydrated this store off Main. */
  internal fun cachedMetadata(url: String): String = cache.entry(url).orEmpty()

  /** The cached focal point for [url], or null if unanalyzed / no faces found. */
  fun focusFor(url: String): FaceFocus.Focus? {
    val v = cache.entry(url) ?: return null
    if (v.isEmpty()) return null
    val parts = v.split(",")
    if (parts.size < 2) return null
    val fx = parts[0].toFloatOrNull() ?: return null
    val fy = parts[1].toFloatOrNull() ?: return null
    return FaceFocus.Focus(fx, fy, cachedFaceBounds(parts))
  }

  /** The cached people-weight (0..1) for [url]; 0 if unanalyzed / no faces. */
  fun weightFor(url: String): Float {
    val v = cache.entry(url) ?: return 0f
    if (v.isEmpty()) return 0f
    return v.split(",").getOrNull(2)?.toFloatOrNull() ?: 0f
  }

  /**
   * [link] gives the address to download a photo from now; its hints stay under its own URL. The answer is false when an
   * earlier warm-up hasn't ended yet, which then goes on. With nothing left to analyse no work starts, since that would
   * stop the analysis of another visible frame. Whether something is left is looked up off the caller's thread, which
   * is Main: an album has up to thousands of photos.
   */
  fun startWarmUp(urls: List<String>, authHeaders: Map<String, String> = emptyMap(), link: (String) -> String = { it }): Future<Boolean> {
    val photos = urls.toList()
    val headers = authHeaders.toMap()
    return checks.submit(Callable {
      cache.isComplete(photos) || work.start { request ->
        runCatching { warmUp(photos, headers, request, link) }
            .onFailure { Log.w(TAG, "face warm-up failed: ${it.javaClass.simpleName}") }
      }
    })
  }

  /** Suspend new analysis and reject late results while the retained photo host is covered. */
  fun setActive(active: Boolean) { work.setActive(active) }

  override fun close() { work.close() }

  /** Blocking worker entry point. Close/supersession rejects late results, including no-face. */
  fun warmUp(urls: List<String>, authHeaders: Map<String, String> = emptyMap(), link: (String) -> String = { it }) =
      warmUp(urls, authHeaders, work.request, link)

  private fun warmUp(
      urls: List<String>, authHeaders: Map<String, String>, request: FaceFocusRequest,
      link: (String) -> String,
  ) {
    if (!request.current()) return
    // Old focal/weighted entries get a bounded re-pass for face bounds. No-face stays final.
    val pending = urls.distinct().filter { cache.needsAnalysis(it) }
    if (pending.isEmpty() || !request.current()) return
    val detector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setMinFaceSize(0.06f)
            .build())
    var failStreak = 0
    var dirty = 0
    try {
      for (url in pending) {
        if (!request.current()) break
        if (!cache.needsAnalysis(url)) continue
        val entry = runCatching { detect(detector, link(url), authHeaders, request) }.getOrNull()
        if (!request.current()) break
        if (entry == null) {
          if (++failStreak >= MAX_FAIL_STREAK) break
          continue // Failed work remains retryable and does not rewrite JSON.
        }
        failStreak = 0
        // Only the short in-memory insertion shares the cancellation lock. Disk I/O does not.
        if (request.commit { cache.record(url, entry) } && ++dirty >= FLUSH_EVERY) {
          cache.persist()
          dirty = 0
        }
      }
    } finally {
      // detect() retains unfinished SDK inputs until Task completion, before closing the client.
      runCatching { detector.close() }
      cache.persist() // Flush only results accepted before cancellation; merge the latest state.
    }
  }

  private fun detect(
      detector: com.google.mlkit.vision.face.FaceDetector,
      url: String,
      authHeaders: Map<String, String>,
      request: FaceFocusRequest,
  ): String? {
    val bmp = decodeSmall(url, authHeaders, request) ?: return null
    var task: Task<List<Face>>? = null
    try {
      if (!request.current()) return null
      task = detector.process(InputImage.fromBitmap(bmp, 0)) // SlideshowDecoder makes it upright.
      val faces = try {
        Tasks.await(task, DETECT_TIMEOUT_S, TimeUnit.SECONDS)
      } catch (interrupted: InterruptedException) {
        Thread.currentThread().interrupt()
        throw interrupted
      }
      if (!request.current()) return null
      val boxes = faces.map {
        FaceFocus.Box(it.boundingBox.left, it.boundingBox.top, it.boundingBox.right, it.boundingBox.bottom)
      }
      val focus = FaceFocus.focalPoint(boxes, bmp.width, bmp.height) ?: return ""
      val weight = FaceFocus.peopleWeight(boxes, bmp.width, bmp.height)
      val point = "${focus.fx},${focus.fy},$weight"
      val bounds = FaceFocus.boundsFor(boxes, bmp.width, bmp.height) ?: return ""
      return "$point,${bounds.left},${bounds.top},${bounds.right},${bounds.bottom}"
    } finally {
      // Timeout/interruption does not cancel ML Kit. Park this one worker for safe disposal;
      // a stuck Task retains one bounded bitmap/client and at most one latest pending frame.
      task?.let { awaitFaceFocusTask(it) }
      bmp.recycle()
    }
  }

  /** Shared decode caps encoded input/pixels and honors EXIF, with interruption checkpoints. */
  private fun decodeSmall(
      url: String, authHeaders: Map<String, String>, request: FaceFocusRequest,
  ): Bitmap? {
    if (!request.current()) return null
    val bitmap = when {
      url.startsWith("file://") -> SlideshowDecoder.file(url.removePrefix("file://"), TARGET_PX)
      url.startsWith("http://") || url.startsWith("https://") -> {
        var transport: AutoCloseable? = null
        val connection = PhotoSourceRedirects.open(url, authHeaders,
            configure = { it.setRequestProperty("User-Agent", Http.DEFAULT_UA) },
            opened = {
              val owner = AutoCloseable { it.disconnect() }
              transport = owner
              request.own(owner) // Track each hop before its blocking connect/read.
            },
            closed = {
              transport?.let(request::release)
              transport = null
            })
        var input: java.io.InputStream? = null
        try {
          val stream = connection.inputStream
          input = stream
          request.own(stream)
          SlideshowDecoder.stream(stream, TARGET_PX)
        } finally {
          transport?.let(request::release)
          input?.let { request.release(it) }
        }
      }
      else -> null
    }
    return if (request.current()) bitmap else { bitmap?.recycle(); null }
  }

  companion object {
    /** At each start, off the main thread: a file from before [FaceFocusKeys] has whole links, and has no limit. */
    fun tidy(filesDir: File) {
      val file = File(filesDir, FILE)
      if (file.isFile) FaceFocusCache(file).tidy()
    }

    private val checks by lazy {
      Executors.newSingleThreadExecutor { task -> Thread(task, "legacy-faces-check").apply { isDaemon = true } }
    }
    private const val FILE = "face_focus.json"
    private const val TAG = "FaceFocusStore"
    private const val TARGET_PX = 320
    private const val DETECT_TIMEOUT_S = 10L
    private const val MAX_FAIL_STREAK = 8
    private const val FLUSH_EVERY = 8
  }
}

/**
 * What a photo is called in face_focus.json. A shared album's link is signed, differs at every read and opens the
 * photo for whoever has it: no link is ever stored, only a hash of the photo it stands for ([AlbumPhotoIdentity]), or
 * of the link where that can't be told. A file on this Portal keeps its path.
 */
internal object FaceFocusKeys {
  private const val HASH_BYTES = 16
  private const val HEX = "0123456789abcdef"

  /** Not for a whole album on Main. */
  fun of(url: String): String {
    if (!isLink(url)) return url
    val photo = AlbumPhotoIdentity.of(url) ?: url
    val hash = MessageDigest.getInstance("SHA-256").digest(photo.toByteArray(Charsets.UTF_8))
    val key = StringBuilder("photo:")
    for (i in 0 until HASH_BYTES) {
      val byte = hash[i].toInt()
      key.append(HEX[(byte shr 4) and 0xF]).append(HEX[byte and 0xF])
    }
    return key.toString()
  }

  private fun isLink(url: String) = url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)
}

/** Shared by file: a new frame cannot hydrate or later persist an independent stale snapshot. */
internal class FaceFocusCache(file: File) {
  private val state = states.computeIfAbsent(file.absoluteFile.normalize().path) { State(file) }
  fun entry(url: String): String? = state.entry(FaceFocusKeys.of(url))
  fun needsAnalysis(url: String): Boolean = state.needsAnalysis(FaceFocusKeys.of(url))
  /** Whether none of [urls] needs analysis. False while the file isn't loaded yet: this never reads it. */
  fun isComplete(urls: List<String>): Boolean = state.isComplete(urls)
  fun record(url: String, entry: String): Boolean = state.record(FaceFocusKeys.of(url), entry)
  fun persist() { state.persist() }
  /** Reads the file and writes it again if it has links or too much, and clears copies a killed process left. */
  fun tidy() { state.tidy() }

  private class State(private val file: File) {
    // A successful no-region re-pass must not erase legacy framing or repeat every warm-up.
    // Shared for this process lifetime; decode/SDK failures remain retryable.
    private val noRegionAttempts = HashSet<String>()
    /** By [FaceFocusKeys], least recently used first; guarded by this. */
    private val entries = object : LinkedHashMap<String, String>(16, .75f, true) {
      override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>): Boolean {
        if (size <= MAX_ENTRIES) return false
        noRegionAttempts.remove(eldest.key)
        return true
      }
    }
    @Volatile private var loaded = false
    private var version = 0L
    private var written = 0L
    private val diskLock = Any()

    @Synchronized private fun load() {
      if (loaded) return
      var changed = false
      runCatching {
        // Only a file from before the limit is so large. Its results are for links that have expired.
        if (file.length() > MAX_READ_BYTES) changed = true
        else {
          val json = JSONObject(file.readText())
          json.keys().forEach { name ->
            val key = FaceFocusKeys.of(name)
            val value = json.optString(name)
            val other = entries[key]
            if (other == null || rank(value) >= rank(other)) entries[key] = value
            if (key != name) changed = true
          }
          if (entries.size != json.length()) changed = true
        }
      }.onFailure { if (it is JSONException) changed = true } // Unreadable, but it may have links.
      if (changed) version++
      loaded = true
    }

    @Synchronized fun entry(key: String): String? {
      if (!loaded) load()
      return entries[key]
    }

    @Synchronized fun needsAnalysis(key: String): Boolean {
      if (!loaded) load()
      return key !in noRegionAttempts && incomplete(entries[key])
    }

    fun isComplete(urls: List<String>): Boolean = loaded && urls.none { needsAnalysis(FaceFocusKeys.of(it)) }

    fun tidy() {
      if (!loaded) load()
      synchronized(diskLock) {
        file.parentFile?.listFiles { _, name -> name.startsWith("${file.name}.") && name.endsWith(".tmp") }?.forEach { it.delete() }
      }
      persist()
    }

    @Synchronized fun record(key: String, entry: String): Boolean {
      if (!loaded) load()
      val previous = entries[key]
      if (previous != null && (previous.isEmpty() || previous.split(",").size >= 3)) {
        val previousParts = previous.split(",")
        val parts = entry.split(",")
        val repairable = previousParts.size == 3 ||
            (previousParts.size == 7 && !validFaceEntry(previousParts))
        // Valid regions always win. Only another valid region may upgrade/repair metadata.
        if (!repairable) return false
        if (!validFaceEntry(parts)) {
          if (entry.isEmpty()) noRegionAttempts.add(key)
          return false // Preserve the point/weight, including against stale three-field work.
        }
      }
      entries[key] = entry
      noRegionAttempts.remove(key)
      version++
      return true
    }

    fun persist() = synchronized(diskLock) {
      val snapshot = synchronized(this) {
        if (version == written) return
        version to LinkedHashMap(entries)
      }
      // Encoding/writing never holds the state or frame-cancellation lock.
      runCatching {
        val json = JSONObject()
        snapshot.second.forEach { (key, value) -> json.put(key, value) }
        val temp = File.createTempFile("${file.name}.", ".tmp", file.parentFile)
        try {
          temp.writeText(json.toString())
          if (!temp.renameTo(file)) throw IOException("face cache replacement failed")
          synchronized(this) { written = snapshot.first }
        } finally { temp.delete() }
      }
      Unit
    }
  }

  private companion object {
    /** More than the largest shared album; about 0.7 MB in the file. */
    const val MAX_ENTRIES = 6_000
    const val MAX_READ_BYTES = 8L * 1024 * 1024
    val states = ConcurrentHashMap<String, State>()
    /** Of two results for one photo: faces with their place, a point, none. */
    fun rank(entry: String): Int = when { entry.isEmpty() -> 0; validFaceEntry(entry.split(",")) -> 2; else -> 1 }
    fun incomplete(entry: String?): Boolean {
      if (entry == null) return true
      if (entry.isEmpty()) return false
      val parts = entry.split(",")
      return parts.size <= 3 || (parts.size == 7 && !validFaceEntry(parts))
    }
  }
}

private fun validFacePoint(parts: List<String>): Boolean =
    parts.size >= 3 && parts.take(3).all { field ->
      field.toFloatOrNull()?.let { it.isFinite() && it in 0f..1f } == true
    }

private fun validFaceEntry(parts: List<String>): Boolean =
    validFacePoint(parts) && cachedFaceBounds(parts) != null

/** Invalid region fields never invalidate the separately persisted legacy point/weight. */
private fun cachedFaceBounds(parts: List<String>): FaceFocus.Bounds? {
  if (parts.size != 7) return null
  val left = parts[3].toFloatOrNull() ?: return null
  val top = parts[4].toFloatOrNull() ?: return null
  val right = parts[5].toFloatOrNull() ?: return null
  val bottom = parts[6].toFloatOrNull() ?: return null
  return FaceFocus.Bounds(left, top, right, bottom).takeIf { it.isValid() }
}

/** Logical cancellation is synchronous. Physical transport cleanup is exclusively off-thread. */
internal class FaceFocusRequest {
  @Volatile var cancelled = false
    private set
  private val resources = LinkedHashSet<AutoCloseable>()
  private var cleanupComplete = CountDownLatch(0)
  fun current(): Boolean = !cancelled && !Thread.currentThread().isInterrupted

  /** [update] must only update memory; it cannot run disk/network I/O under this lock. */
  @Synchronized fun commit(update: () -> Boolean): Boolean = current() && update()

  fun own(resource: AutoCloseable) {
    val accepted = synchronized(this) { if (current()) resources.add(resource) else false }
    if (!accepted) {
      runCatching { resource.close() } // Called by the worker, including late-opened streams.
      throw InterruptedIOException("face request canceled")
    }
  }

  fun release(resource: AutoCloseable) {
    val owned = synchronized(this) { resources.remove(resource) }
    if (owned) runCatching { resource.close() }
  }

  fun cancel() {
    val (closing, complete) = synchronized(this) {
      if (cancelled) return
      cancelled = true
      val closing = resources.toList().also { resources.clear() }
      cleanupComplete = CountDownLatch(if (closing.isEmpty()) 0 else 1)
      closing to cleanupComplete
    }
    if (closing.isNotEmpty()) cleanup.execute {
      try { closing.forEach { runCatching { it.close() } } }
      finally { complete.countDown() }
    }
  }

  /** The worker may wait for cleanup; screen exit only invalidates and enqueues it. */
  fun awaitCleanup() {
    val complete = synchronized(this) { cleanupComplete }
    awaitFaceFocusCompletion(complete) { complete.count == 0L }
  }

  private companion object {
    val cleanup = Executors.newSingleThreadExecutor { runnable ->
      Thread(runnable, "legacy-faces-close").apply { isDaemon = true }
    }
  }
}

/** Worker-only safe SDK disposal. Cancellation never means the Task surrendered its bitmap. */
internal fun awaitFaceFocusTask(task: Task<*>) {
  if (task.isComplete) return
  val completed = CountDownLatch(1)
  runCatching { task.addOnCompleteListener(Executor { it.run() }) { completed.countDown() } }
  awaitFaceFocusCompletion(completed) { task.isComplete }
}

private fun awaitFaceFocusCompletion(completed: CountDownLatch, complete: () -> Boolean) {
  var interrupted = Thread.interrupted()
  try {
    while (!complete()) {
      try { completed.await(100, TimeUnit.MILLISECONDS) }
      catch (_: InterruptedException) { interrupted = true }
    }
  } finally {
    if (interrupted) Thread.currentThread().interrupt()
  }
}
