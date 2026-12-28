/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.immortal.launcher.youtube.YtKeystoreSecureStore
import com.immortal.launcher.youtube.YtSecureStore
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * Where pictures go: Home Assistant's push-camera webhook, HTTPS only. Its own copy of the address, because the saved
 * Home Assistant connection can be replaced from outside (`ha_adopt`). The webhook id is a secret; [toString] is redacted.
 */
internal class RoomLookTarget private constructor(val base: String, val webhookId: String) {
  fun url(): HttpUrl? = api(WEBHOOK_PATH)?.newBuilder()?.addPathSegment(webhookId)?.build()

  /** Another address of the same Home Assistant, such as "api/states". */
  fun api(path: String): HttpUrl? = parse(base)?.newBuilder()?.addPathSegments(path)?.build()

  override fun equals(other: Any?): Boolean = other is RoomLookTarget && other.base == base && other.webhookId == webhookId
  override fun hashCode(): Int = 31 * base.hashCode() + webhookId.hashCode()
  override fun toString(): String = "RoomLookTarget(hidden)"

  companion object {
    private const val WEBHOOK_PATH = "api/webhook"
    private const val ID_BYTES = 32
    private val ID = Regex("[A-Za-z0-9_-]{32,128}")

    /** Null for anything but a plain https address (no sign-in, query or fragment in it) and a long random id. */
    fun of(base: String, webhookId: String): RoomLookTarget? =
        if (parse(base) != null && ID.matches(webhookId)) RoomLookTarget(base, webhookId) else null

    fun newWebhookId(random: SecureRandom = SecureRandom()): String = hex(ByteArray(ID_BYTES).also(random::nextBytes))

    private fun parse(base: String): HttpUrl? = base.toHttpUrlOrNull()?.takeIf {
      it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null
    }

    internal fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
  }
}

/** The one Home Assistant user who may ask, the [button] they press, and where the picture goes. [toString] is redacted. */
internal data class RoomLookPairing(val target: RoomLookTarget, val userId: String, val haMark: String, val button: String) {
  override fun toString(): String = "RoomLookPairing(hidden)"

  companion object {
    private val USER = Regex("[0-9a-f]{32}")
    private val MARK = Regex("[0-9a-f]{64}")
    private val BUTTON = Regex("(input_button|button)\\.[a-z0-9_]{1,128}")

    fun of(target: RoomLookTarget?, userId: String, haMark: String, button: String): RoomLookPairing? =
        if (target != null && isUser(userId) && MARK.matches(haMark) && isButton(button)) RoomLookPairing(target, userId, haMark, button)
        else null

    fun isUser(id: String): Boolean = USER.matches(id)

    fun isButton(id: String): Boolean = BUTTON.matches(id)

    /** A fingerprint of the saved connection: tells that it changed without keeping it. Null when there is none. */
    fun mark(url: String, token: String): String? {
      if (url.isBlank() || token.isBlank()) return null
      return RoomLookTarget.hex(MessageDigest.getInstance("SHA-256").digest("$url\n$token".toByteArray(Charsets.UTF_8)))
    }
  }
}

/** Everything kept on disk. A running permission is deliberately not here ([RoomLookGate]). */
internal data class RoomLookState(
    val pairing: RoomLookPairing? = null,
    /** Requests of the last day, for [RoomLookLimits]. */
    val asked: List<RoomLookMoment> = emptyList(),
    /** Where a picture may still be showing: each gets a "No current picture" card, also after a restart or a new pairing. */
    val owedCards: List<RoomLookTarget> = emptyList(),
)

/** Strict codec: anything unexpected reads as not paired, so a damaged file can only turn the feature off. */
internal object RoomLookCodec {
  private const val VERSION = 1
  private const val MOMENT_FIELDS = 3
  private const val TARGET_FIELDS = 2

  fun encode(s: RoomLookState): String {
    val o = JSONObject().put("v", VERSION)
        .put("cards", JSONArray().also { a -> s.owedCards.forEach { t -> a.put(JSONArray().put(t.base).put(t.webhookId)) } })
        .put("asked", JSONArray().also { a -> s.asked.forEach { m -> a.put(JSONArray().put(m.wallMs).put(m.elapsedMs).put(m.boot)) } })
    s.pairing?.let { p ->
      o.put("pair", JSONObject().put("base", p.target.base).put("hook", p.target.webhookId).put("user", p.userId).put("mark", p.haMark)
          .put("button", p.button))
    }
    return o.toString()
  }

  fun decode(raw: String?): RoomLookState {
    if (raw.isNullOrBlank()) return RoomLookState()
    return runCatching { read(JSONObject(raw)) }.getOrNull() ?: RoomLookState()
  }

  private fun read(o: JSONObject): RoomLookState? {
    if (o.opt("v") != VERSION) return null
    val cards = o.opt("cards") as? JSONArray ?: return null
    if (cards.length() > RoomLookRepository.MAX_OWED) return null
    val owed = (0 until cards.length()).map { owedCard(cards.opt(it)) ?: return null }
    val asked = o.opt("asked") as? JSONArray ?: return null
    if (asked.length() > RoomLookLimits.PER_DAY) return null
    val moments = (0 until asked.length()).map { moment(asked.opt(it)) ?: return null }
    if (!o.has("pair")) return RoomLookState(null, moments, owed)
    val pairing = pairing(o.opt("pair") as? JSONObject ?: return null) ?: return null
    return RoomLookState(pairing, moments, owed)
  }

  private fun moment(raw: Any?): RoomLookMoment? {
    val a = raw as? JSONArray ?: return null
    if (a.length() != MOMENT_FIELDS) return null
    return RoomLookMoment(whole(a.opt(0)) ?: return null, whole(a.opt(1)) ?: return null, a.opt(2) as? Int ?: return null)
  }

  private fun owedCard(raw: Any?): RoomLookTarget? {
    val a = raw as? JSONArray ?: return null
    if (a.length() != TARGET_FIELDS) return null
    return RoomLookTarget.of(a.opt(0) as? String ?: return null, a.opt(1) as? String ?: return null)
  }

  private fun pairing(o: JSONObject): RoomLookPairing? {
    val target = RoomLookTarget.of(o.opt("base") as? String ?: return null, o.opt("hook") as? String ?: return null)
    return RoomLookPairing.of(target, o.opt("user") as? String ?: return null, o.opt("mark") as? String ?: return null,
        o.opt("button") as? String ?: return null)
  }

  private fun whole(raw: Any?): Long? = when (raw) {
    is Int -> raw.toLong()
    is Long -> raw
    else -> null
  }
}

/**
 * The state in an AES-GCM file sealed with a non-exportable Keystore key, under `no_backup/` [DIR]: outside
 * SharedPreferences and the settings registry, blocked from the fleet file routes by [FleetSecretPaths], and in no
 * backup or sync. Only [RoomLookGate] and [RoomLookSender] use it.
 *
 * A file that can't be read (the Keystore does fail now and then) isn't an empty one: until a later read works, [state]
 * shows nothing, [readable] is false and nothing is written, so the good file isn't replaced. Every use reads again.
 */
internal class RoomLookRepository(private val secure: YtSecureStore, private val warn: (String) -> Unit = { Log.w(TAG, it) }) {
  /** Null while the file can't be read. */
  private var known: RoomLookState? = null
  private var warned = false

  init { read() }

  /** What is stored, or nothing while that can't be read. */
  val state: RoomLookState get() = read() ?: RoomLookState()

  /** Once true, it stays true. */
  val readable: Boolean get() = read() != null

  @Synchronized
  private fun read(): RoomLookState? = known ?: load().also { known = it }

  private fun load(): RoomLookState? = runCatching { RoomLookCodec.decode(secure.load()) }.onFailure {
    if (!warned) warn("room picture store unreadable, off: ${it.javaClass.simpleName}")
    warned = true
  }.getOrNull()

  /**
   * For "Forget Home Assistant" only: throws away a file that can't be read, as its key may be gone for good. True when
   * it did; false when the file can be read after all, or couldn't be removed.
   */
  @Synchronized
  fun dropUnreadable(): Boolean {
    if (readable) return false
    runCatching { secure.clear() }.onFailure { warn("room picture store not removed: ${it.javaClass.simpleName}") }
    return readable
  }

  /** Applies [edit]. False when it couldn't be stored, or the old state couldn't be read; that one then stays. */
  @Synchronized
  fun update(edit: (RoomLookState) -> RoomLookState): Boolean {
    val before = read() ?: return false
    val after = edit(before)
    if (after == before) return true
    val stored = runCatching { secure.save(RoomLookCodec.encode(after)) }.onFailure { warn("room picture store not written") }.isSuccess
    if (stored) known = after
    return stored
  }

  /** [target] may be about to show a picture. False when that couldn't be stored: then no picture may be sent. */
  @Synchronized
  fun oweCard(target: RoomLookTarget): Boolean = when {
    target in state.owedCards -> true
    state.owedCards.size >= MAX_OWED -> false
    else -> update { it.copy(owedCards = it.owedCards + target) }
  }

  /** [target] shows no picture. The others stay owed. */
  fun cardSettled(target: RoomLookTarget): Boolean = update { it.copy(owedCards = it.owedCards - target) }

  companion object {
    private const val TAG = "HearthpaneRoomLook"
    /** Pairings that never got their card. Past this no picture is sent rather than one forgotten. */
    const val MAX_OWED = 5
    const val DIR = "hearthpane_room_look"
  }
}

/** This Portal's store and clock. [RoomLookPortal] opens it. */
internal object RoomLookStore {
  private const val ALIAS = "hearthpane.room.look"
  private const val FILE = "look.bin"
  @Volatile private var repo: RoomLookRepository? = null

  fun repository(context: Context): RoomLookRepository = repo ?: synchronized(this) {
    repo ?: RoomLookRepository(YtKeystoreSecureStore(file(context), ALIAS)).also { repo = it }
  }

  /** Was anything ever stored here? Opens nothing. */
  fun exists(context: Context): Boolean = file(context).isFile

  private fun file(context: Context) = File(File(context.applicationContext.noBackupFilesDir, RoomLookRepository.DIR), FILE)

  fun now(context: Context): RoomLookMoment = RoomLookMoment(System.currentTimeMillis(), SystemClock.elapsedRealtime(),
      Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1))
}
