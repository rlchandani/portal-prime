/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.photosync

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.immortal.launcher.BoundedRead
import com.immortal.launcher.CallMessageCrypto
import com.immortal.launcher.ClockTrust
import com.immortal.launcher.FleetConfig
import com.immortal.launcher.HouseholdBus
import com.immortal.launcher.HouseholdKey
import com.immortal.launcher.HouseholdListPeerAuth
import com.immortal.launcher.HouseholdListSync
import com.immortal.launcher.HouseholdMessage
import com.immortal.launcher.RemoteCompanionPhotoPolicy
import com.immortal.launcher.RemoteCompanionPhotos
import com.immortal.launcher.RemoteCompanionStore
import com.immortal.launcher.ScreensaverConfig
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Keeps the shared album ([ALBUM]) the same on every Portal of the household that has photo sync
 * on (Settings › Photo Frame, a household setting). Pull-based: a Portal fetches the photos it
 * lacks from a peer and never writes another Portal's disk.
 *
 * Cadence: a scan + signal every [TICK_MS] and soon after a phone upload/delete; a peer whose
 * signalled digest differs gets an index exchange, less and less often while that changes nothing ([PhotoSyncPace]);
 * missing photos are fetched one at a time on the single worker. Every network call is bounded.
 */
internal object PhotoSync {
  private const val TAG = "HearthpanePhotoSync"
  const val ALBUM = "/sdcard/Pictures/Immortal"
  private const val TICK_MS = 60_000L
  private const val CHANGE_DEBOUNCE_MS = 3_000L
  private const val FETCH_DEADLINE_MS = 120_000L
  private const val MIN_FREE_BYTES = 512L * 1024 * 1024
  private const val MAX_EXCHANGE_REPLY = 1_536 * 1024
  private const val PEER_FRESH_MS = 5 * 60_000L

  data class Peer(val id: String, val host: String, val port: Int, val name: String, val seenAt: Long)
  data class Status(
      val enabled: Boolean = false, val deletes: Boolean = false, val photos: Int = 0,
      val peers: List<Peer> = emptyList(), val received: Int = 0, val trashed: Int = 0,
      val lastSyncAt: Long = 0, val lastError: String? = null, val pending: Int = 0,
      /** When this Portal last looked at its album and told the others (every [TICK_MS]). */
      val lastCheckAt: Long = 0,
  )

  private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "hearthpane-photosync").apply { isDaemon = true } }
  private val main = Handler(Looper.getMainLooper())
  private val random = SecureRandom()
  private val peers = ConcurrentHashMap<String, Peer>()
  private val pace = PhotoSyncPace()
  private val inFlight = ConcurrentHashMap.newKeySet<String>()
  /** Peers without [PhotoSyncIndex.MARK], so each is logged once. */
  private val notBelieved = ConcurrentHashMap.newKeySet<String>()
  @Volatile private var app: Context? = null
  @Volatile private var library: PhotoSyncLibrary? = null
  private val statusFlow = kotlinx.coroutines.flow.MutableStateFlow(Status())
  /** Live status for Settings › Photo Frame › Sharing and the fleet debug action. */
  val status: kotlinx.coroutines.flow.StateFlow<Status> = statusFlow

  private val tick = object : Runnable {
    override fun run() { worker.execute { runCatching { cycle() }.onFailure { fail("cycle", it) } }; main.postDelayed(this, TICK_MS) }
  }
  private val changed = Runnable { worker.execute { runCatching { cycle() }.onFailure { fail("change", it) } } }

  /** Called once from process start: registers the bus handler and starts the periodic cycle. */
  fun start(context: Context) {
    if (app != null) return
    app = context.applicationContext
    HouseholdBus.register(PhotoSyncWire.SIGNAL_TYPE, HouseholdBus.Handler { c, m -> onSignal(c, m) })
    main.postDelayed(tick, 20_000L) // after start-up settles
  }

  fun enabled(context: Context): Boolean = ScreensaverConfig.load(context).photoSync
  private fun deletesOn(context: Context): Boolean = ScreensaverConfig.load(context).photoSyncDeletes

  /** The phone uploaded or deleted a photo, or a setting changed: rescan and signal soon. */
  fun noteLocalChange() { main.removeCallbacks(changed); main.postDelayed(changed, CHANGE_DEBOUNCE_MS) }

  /** The file a peer may fetch for [hash], or null. */
  fun fileFor(context: Context, hash: String): File? = try {
    lib(context)?.fileFor(hash)
  } catch (e: IOException) {
    Log.w(TAG, "photo not served (${e.javaClass.simpleName})")
    null
  }

  // ---- Cycle: scan, signal ------------------------------------------------------------------------

  private fun cycle() {
    val c = app ?: return
    val on = enabled(c)
    if (!on) { statusFlow.value = Status(); return }
    val lib = lib(c) ?: return
    if (!clockSure()) { publish { it.copy(enabled = true, deletes = deletesOn(c)) }; return }
    File(ALBUM).mkdirs()
    scan(c, lib)
    val index = lib.index()
    publish { it.copy(enabled = true, deletes = deletesOn(c), photos = index.entries.size, lastCheckAt = System.currentTimeMillis()) }
    val host = HouseholdListSync.lanAddress() ?: return
    HouseholdBus.send(c, PhotoSyncWire.SIGNAL_TYPE, PhotoSyncWire.signalBody(
        PhotoSyncWire.Signal(PhotoSyncIndex.digest(index), host, FleetConfig.port(c), index.entries.size)))
  }

  /** Until then no photo gets a time, no deletion is made or followed, and the trash stays. The next cycle asks again. */
  private fun clockSure(): Boolean = PhotoSyncClock.sure(System.currentTimeMillis(), ClockTrust.waiting)

  private fun scan(context: Context, lib: PhotoSyncLibrary): Boolean =
      lib.scan(System.currentTimeMillis(), deletesShared = deletesOn(context), steadyMs = SystemClock.elapsedRealtime())

  private fun onSignal(context: Context, message: HouseholdMessage) {
    if (!enabled(context)) return
    val signal = PhotoSyncWire.parseSignal(message.body) ?: return
    val peer = Peer(message.from, signal.host, signal.port, peers[message.from]?.name ?: "", System.currentTimeMillis())
    peers[message.from] = peer
    worker.execute {
      if (!clockSure()) return@execute
      val lib = lib(context) ?: return@execute
      val index = try { lib.index() } catch (e: IOException) { fail("signal", e); return@execute }
      val digest = PhotoSyncIndex.digest(index)
      if (digest == signal.digest) {
        // Same album as that Portal: in sync now, so an older problem is no longer current.
        publish { it.copy(lastSyncAt = System.currentTimeMillis(), lastError = null) }
        return@execute
      }
      val state = "$digest|${signal.digest}|${deletesOn(context)}"
      val startMs = SystemClock.elapsedRealtime()
      if (!pace.due(peer.id, state, startMs)) return@execute
      val done = runCatching { exchange(context, peer) }.onFailure { fail("exchange with ${peer.host}", it) }
      pace.tried(peer.id, state, startMs, completed = done.getOrDefault(false))
    }
  }

  // ---- Exchange --------------------------------------------------------------------------------

  /** Our side of an exchange we started: send our index, act on theirs. True as [act]. */
  private fun exchange(context: Context, peer: Peer): Boolean {
    val key = HouseholdKey.get(context) ?: return false
    val lib = lib(context) ?: return false
    val self = RemoteCompanionStore.id(context)
    val host = HouseholdListSync.lanAddress() ?: return false
    scan(context, lib) // send the album as it is now
    val nonce = PhotoSyncWire.newNonce(random)
    val plain = exchangeBody(context, lib, host)
    val body = JSONObject().put("sealed", PhotoSyncWire.SEAL.seal(key, nonce, com.immortal.launcher.HouseholdSeal.REQUEST, plain.toString())).toString()
    val header = PhotoSyncWire.requestHeader(key, PhotoSyncWire.EXCHANGE_TYPE, self, nonce, System.currentTimeMillis(), body) ?: return false
    val conn = open(peer, PhotoSyncWire.EXCHANGE_PATH, header, body)
    try {
      if (conn.responseCode != 200) throw IOException("exchange HTTP ${conn.responseCode}")
      val envelope = JSONObject(BoundedRead.reply(conn, MAX_EXCHANGE_REPLY) ?: throw IOException("reply too large"))
      val payload = envelope.optString("payload")
      if (!PhotoSyncWire.verifyReply(key, nonce, payload, envelope.optString("sig"))) throw IOException("bad reply signature")
      val opened = PhotoSyncWire.SEAL.open(key, nonce, com.immortal.launcher.HouseholdSeal.RESPONSE, JSONObject(payload).optString("sealed"))
          ?: throw IOException("bad reply seal")
      return act(context, peer.copy(name = JSONObject(opened).optString("name").take(64)), JSONObject(opened))
    } finally { conn.disconnect() }
  }

  /** The peer's side of an exchange (route thread): reply with our index, act on theirs on the worker. */
  fun onExchange(context: Context, from: String, theirs: JSONObject): JSONObject? {
    if (!enabled(context)) return null
    val lib = lib(context) ?: return null
    // Until our first scan our index would read as empty: the peer would conclude we hold nothing.
    // Decline (the peer retries on the next signal) and scan now.
    if (!clockSure()) return null
    if (!lib.scanned) { noteLocalChange(); return null }
    val host = theirs.optString("h").takeIf(HouseholdListPeerAuth::isPrivateLan)
    val port = theirs.optInt("p", -1).takeIf { it in 1..65535 }
    if (host != null && port != null) {
      val peer = Peer(from, host, port, theirs.optString("name").take(64), System.currentTimeMillis())
      peers[from] = peer
      worker.execute { runCatching { act(context, peer, theirs) }.onFailure { fail("act on ${peer.host}", it) } }
    }
    val myHost = HouseholdListSync.lanAddress() ?: ""
    return exchangeBody(context, lib, myHost)
  }

  private fun exchangeBody(context: Context, lib: PhotoSyncLibrary, host: String): JSONObject =
      PhotoSyncIndex.body(lib.index()).put("name", FleetConfig.name(context).take(64)).put("h", host)
          .put("p", FleetConfig.port(context))

  /** Applies a peer's index: keep its shared deletions, trash what they cover (if on), fetch what we lack. True when all of that came. */
  private fun act(context: Context, peer: Peer, theirsJson: JSONObject): Boolean {
    val lib = lib(context) ?: return false
    val theirs = PhotoSyncIndex.received(theirsJson, System.currentTimeMillis()) ?: throw IOException("bad index from ${peer.host}")
    if (!PhotoSyncIndex.judged(theirsJson.opt(PhotoSyncIndex.MARK)) && notBelieved.add(peer.id)) {
      Log.i(TAG, "a Portal has an older version: its deletions are not followed")
    }
    // Decide on the album as it is now (a cheap rescan: hashes are cached), never on a stale or
    // not-yet-built index, or we would fetch photos we already hold.
    scan(context, lib)
    if (peer.name.isNotBlank()) peers[peer.id] = peer
    val now = System.currentTimeMillis()
    val self = RemoteCompanionStore.id(context)
    lib.mergeReceived(theirs.tombstones, now)
    val trash = PhotoSyncIndex.toTrash(lib.index(), theirs.tombstones, self, deletesOn(context), now)
    if (trash.isNotEmpty()) {
      val moved = lib.trash(trash.map { it.hash }, now)
      Log.i(TAG, "shared deletion from ${peer.name.ifBlank { peer.host }}: moved $moved photo(s) to the trash")
      publish { it.copy(trashed = it.trashed + moved) }
    }
    val lacking = PhotoSyncIndex.toFetch(lib.index(), theirs, self, now)
    val wanted = lacking.filter { inFlight.add(it.hash) }
    publish { it.copy(pending = it.pending + wanted.size) }
    lib.receiving {
      for (entry in wanted) {
        try { if (fetch(context, lib, peer, entry)) publish { it.copy(received = it.received + 1) } }
        catch (e: Exception) { fail("fetch ${entry.name} from ${peer.host}", e) }
        finally { inFlight.remove(entry.hash); publish { it.copy(pending = (it.pending - 1).coerceAtLeast(0)) } }
      }
    }
    publish { it.copy(lastSyncAt = System.currentTimeMillis(), photos = lib.index().entries.size, lastError = null) }
    return lib.arrived(lacking)
  }

  // ---- Fetch -----------------------------------------------------------------------------------

  /** Fetches one photo from [peer] into the album. True when it was stored. */
  private fun fetch(context: Context, lib: PhotoSyncLibrary, peer: Peer, entry: PhotoSyncIndex.Entry): Boolean {
    if (lib.holds(entry.hash)) return false
    val folder = lib.folder
    if (folder.usableSpace < entry.size + MIN_FREE_BYTES) throw IOException("low storage")
    val name = PhotoSyncIndex.freeName(entry.name, lib::nameTaken) ?: throw IOException("no free name for ${entry.name}")
    val key = HouseholdKey.get(context) ?: return false
    val nonce = PhotoSyncWire.newNonce(random)
    val body = JSONObject().put("h", entry.hash).toString()
    val header = PhotoSyncWire.requestHeader(key, PhotoSyncWire.FETCH_TYPE, RemoteCompanionStore.id(context), nonce,
        System.currentTimeMillis(), body) ?: return false
    val conn = open(peer, PhotoSyncWire.FETCH_PATH, header, body, readTimeoutMs = 15_000)
    try {
      if (conn.responseCode != 200) throw IOException("fetch HTTP ${conn.responseCode}")
      val sealed = conn.contentLengthLong
      val plain = runCatching { CallMessageCrypto.plainLength(sealed) }.getOrDefault(-1L)
      if (plain != entry.size || plain !in 1..RemoteCompanionPhotoPolicy.MAX_BYTES.toLong()) throw IOException("size mismatch")
      val md = MessageDigest.getInstance("SHA-256")
      val deadline = System.nanoTime() + FETCH_DEADLINE_MS * 1_000_000
      val result = RemoteCompanionPhotoPolicy.store(folder, name, plain.toInt(),
          write = { out ->
            var written = 0L
            val opener = CallMessageCrypto.Opener(PhotoSyncWire.transferKey(key, entry.hash, nonce), entry.hash, sealed) { _, _, bytes, len ->
              out.write(bytes, 0, len); md.update(bytes, 0, len); written += len
            }
            conn.inputStream.use { input ->
              val buf = ByteArray(64 * 1024)
              while (true) {
                if (System.nanoTime() > deadline) throw IOException("fetch took too long")
                val n = input.read(buf); if (n < 0) break
                opener.write(buf, 0, n)
              }
            }
            opener.finish()
            written
          },
          verify = { file -> hex(md.digest()) == entry.hash && RemoteCompanionPhotos.validImage(file, name) })
      if (result != "stored") throw IOException("store: $result")
      lib.noteStored(entry.hash, name, System.currentTimeMillis())
      Log.i(TAG, "received $name (${entry.size} B) from ${peer.name.ifBlank { peer.host }}")
      return true
    } finally { conn.disconnect() }
  }

  // ---- Helpers ---------------------------------------------------------------------------------

  private fun open(peer: Peer, path: String, header: String, body: String, readTimeoutMs: Int = 8_000): HttpURLConnection {
    if (!HouseholdListPeerAuth.isPrivateLan(peer.host)) throw IOException("peer not on the LAN")
    val conn = URL("http", peer.host, peer.port, path).openConnection() as HttpURLConnection
    conn.connectTimeout = 3_000
    conn.readTimeout = readTimeoutMs
    conn.requestMethod = "POST"
    conn.doOutput = true
    conn.instanceFollowRedirects = false
    conn.setRequestProperty("Content-Type", "application/json")
    conn.setRequestProperty(PhotoSyncWire.HEADER, header)
    val bytes = body.toByteArray(Charsets.UTF_8)
    conn.setFixedLengthStreamingMode(bytes.size)
    conn.outputStream.use { it.write(bytes) }
    return conn
  }

  private fun lib(context: Context): PhotoSyncLibrary? {
    library?.let { return it }
    val self = RemoteCompanionStore.cachedId(context) ?: return null
    return PhotoSyncLibrary(File(ALBUM), File(context.filesDir, "photo_sync/state.json"), self).also { library = it }
  }

  private fun publish(change: (Status) -> Status) {
    synchronized(this) {
      val now = System.currentTimeMillis()
      statusFlow.value = change(statusFlow.value).copy(peers = peers.values.filter { now - it.seenAt < PEER_FRESH_MS }.sortedBy { it.name })
    }
  }

  private fun fail(what: String, e: Throwable) {
    Log.w(TAG, "$what failed: ${e.javaClass.simpleName}: ${e.message}")
    publish { it.copy(lastError = "$what: ${e.message ?: e.javaClass.simpleName}".take(160)) }
  }

  private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

  /** A plain status snapshot for Settings and the fleet debug action. */
  fun statusJson(): JSONObject = status.value.let { s ->
    JSONObject().put("enabled", s.enabled).put("deletes", s.deletes).put("photos", s.photos)
        .put("received", s.received).put("trashed", s.trashed).put("pending", s.pending)
        .put("lastSyncAt", s.lastSyncAt).put("lastCheckAt", s.lastCheckAt).put("lastError", s.lastError ?: JSONObject.NULL)
        .put("peers", org.json.JSONArray().apply { s.peers.forEach { put(JSONObject().put("name", it.name).put("host", it.host)) } })
  }
}
