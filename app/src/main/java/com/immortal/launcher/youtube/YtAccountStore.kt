/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.youtube

import com.immortal.launcher.SealedRead
import com.immortal.launcher.readSealed
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/**
 * Encrypted persistence seam for the account file. The Android implementation
 * ([YtKeystoreSecureStore]) is an AES-GCM file under `noBackupFilesDir` keyed by the Android
 * Keystore — deliberately NOT SharedPreferences, which fleet backups copy. Implementations must
 * not log or echo [save]'s text.
 */
interface YtSecureStore {
  /** The stored plaintext, or null when nothing is stored. May throw if the key is gone. */
  fun load(): String?
  fun save(text: String)
  /** Throws when what is stored couldn't be deleted. */
  fun clear()
  /** The ids given to [saveRemoved], kept apart from the text and readable without a key. */
  fun loadRemoved(): Set<String> = emptySet()
  /** Remembers which accounts are gone although the stored text may still have them. Ids only, never a token. */
  fun saveRemoved(ids: Set<String>) = Unit
}

/** An account plus its refresh token. [toString] is redacted. */
internal data class YtStoredAccount(val account: YtAccount, val refreshToken: String) {
  override fun toString(): String = "YtStoredAccount(${account.id})"
}

/** Everything the secure store holds: the accounts and which one is active. */
internal data class YtAccountsSnapshot(val accounts: List<YtStoredAccount>, val activeId: String?) {
  val active: YtStoredAccount? get() = accounts.firstOrNull { it.account.id == activeId }

  override fun toString(): String = "YtAccountsSnapshot(${accounts.size} accounts, active=$activeId)"

  companion object {
    val EMPTY = YtAccountsSnapshot(emptyList(), null)
  }
}

/** JSON codec for [YtAccountsSnapshot]. Never throws; undecodable input → null. */
internal object YtAccountCodec {
  private const val VERSION = 1

  fun encode(snapshot: YtAccountsSnapshot): String {
    val list = JSONArray()
    snapshot.accounts.forEach { stored ->
      list.put(JSONObject()
          .put("id", stored.account.id)
          .put("title", stored.account.title)
          .put("thumb", stored.account.thumbnailUrl ?: JSONObject.NULL)
          .put("needsSignIn", stored.account.needsSignIn)
          .put("rt", stored.refreshToken))
    }
    return JSONObject().put("v", VERSION).put("active", snapshot.activeId ?: JSONObject.NULL)
        .put("accounts", list).toString()
  }

  fun decode(text: String): YtAccountsSnapshot? {
    val json = parseJson(text) ?: return null
    val list = json.optJSONArray("accounts") ?: return null
    val accounts = (0 until list.length()).mapNotNull { i -> list.optJSONObject(i)?.let(::decodeAccount) }
    val active = json.optString("active").takeIf { id -> accounts.any { it.account.id == id } }
    return YtAccountsSnapshot(accounts, active ?: accounts.firstOrNull()?.account?.id)
  }

  private fun decodeAccount(json: JSONObject): YtStoredAccount? {
    val id = json.optString("id").ifEmpty { return null }
    val token = json.optString("rt").ifEmpty { return null }
    val thumb = if (json.isNull("thumb")) null else json.optString("thumb").ifEmpty { null }
    val account = YtAccount(id, json.optString("title"), thumb, json.optBoolean("needsSignIn"))
    return YtStoredAccount(account, token)
  }
}

/**
 * Multi-account token store: one refresh token per account plus the persisted active account.
 * Every change replaces the immutable snapshot, then persists it, then publishes it.
 *
 * Without a readable file there are no accounts. When it may only be out of reach, the next change reads it again first,
 * and it is never written over; when it is lost for good, signing in again starts a new one. Until everything is read and
 * stored it is also tried again by itself through [later] (a delay in ms and what to do then). Who was signed out before
 * that worked is remembered in a small file of its own, so a restart doesn't bring them back.
 */
internal class YtAccountStore(
    private val secure: YtSecureStore,
    private val later: (Long, suspend () -> Unit) -> Unit = { _, _ -> },
) {
  private val mutex = Mutex()
  /** The file is there but couldn't be read when it was last needed. */
  @Volatile private var unread = false
  /** The removed ids on disk; null when that isn't known. Used under [mutex]. */
  private var removedOnDisk: Set<String>? = runCatching { secure.loadRemoved() }.getOrNull()
  /** Signed out, but maybe still in the file: left out of it when it is read. Used under [mutex]. */
  private var removed: Set<String> = removedOnDisk.orEmpty()
  /** The last write failed: the change is only in memory. Or an earlier run left a sign-out to be stored. */
  private var unsaved = removed.isNotEmpty()
  /** A next try is planned. This and [unsaved] are used under [mutex]. */
  private var trying = false
  private val state = MutableStateFlow(withStored(YtAccountsSnapshot.EMPTY))

  private val accountsState = MutableStateFlow(state.value.accounts.map { it.account })
  private val activeState = MutableStateFlow(state.value.active?.account)

  val snapshot: StateFlow<YtAccountsSnapshot> = state.asStateFlow()
  val accounts: StateFlow<List<YtAccount>> = accountsState.asStateFlow()
  val active: StateFlow<YtAccount?> = activeState.asStateFlow()

  init {
    planTry()
  }

  fun refreshTokenFor(accountId: String): String? =
      state.value.accounts.firstOrNull { it.account.id == accountId }?.refreshToken

  /** Adds or replaces [account] (clearing needsSignIn) and makes it active. */
  suspend fun upsert(account: YtAccount, refreshToken: String) = update { current ->
    removed = removed - account.id
    keepRemoved() // before the account is stored: a restart in between must not drop it
    val stored = YtStoredAccount(account.copy(needsSignIn = false), refreshToken)
    val exists = current.accounts.any { it.account.id == account.id }
    val accounts = if (exists) current.accounts.map { if (it.account.id == account.id) stored else it }
    else current.accounts + stored
    YtAccountsSnapshot(accounts, account.id)
  }

  suspend fun markNeedsSignIn(accountId: String) = update { current ->
    current.copy(accounts = current.accounts.map {
      if (it.account.id == accountId) it.copy(account = it.account.copy(needsSignIn = true)) else it
    })
  }

  /** Returns false when [accountId] is unknown. */
  suspend fun setActive(accountId: String): Boolean = mutex.withLock {
    if (state.value.accounts.none { it.account.id == accountId }) return@withLock false
    change { current -> current.copy(activeId = accountId) }
    true
  }

  /** Removes [accountId]; the next remaining account (if any) becomes active. Returns the removed entry. */
  suspend fun remove(accountId: String): YtStoredAccount? {
    val entry = state.value.accounts.firstOrNull { it.account.id == accountId } ?: return null
    update { current ->
      removed = removed + accountId
      val remaining = current.accounts.filterNot { it.account.id == accountId }
      val active = current.activeId.takeIf { id -> remaining.any { it.account.id == id } }
      YtAccountsSnapshot(remaining, active ?: remaining.firstOrNull()?.account?.id)
    }
    return entry
  }

  private suspend fun update(edit: (YtAccountsSnapshot) -> YtAccountsSnapshot) = mutex.withLock { change(edit) }

  /** Under [mutex]. */
  private fun change(edit: (YtAccountsSnapshot) -> YtAccountsSnapshot) {
    val next = edit(if (unread) withStored(state.value) else state.value)
    persist(next)
    publish(next)
    planTry()
  }

  private fun publish(next: YtAccountsSnapshot) {
    state.value = next
    accountsState.value = next.accounts.map { it.account }
    activeState.value = next.active?.account
  }

  private fun planTry() {
    if (trying || !(unread || unsaved)) return
    trying = true
    tryLater(RETRY_FIRST_MS)
  }

  private fun tryLater(delayMs: Long): Unit = later(delayMs) {
    if (!settle()) tryLater(minOf(delayMs * 2, RETRY_MAX_MS))
  }

  /** Reads what couldn't be read and stores what couldn't be stored. True when nothing is left to do. */
  private suspend fun settle(): Boolean = mutex.withLock {
    if (unread) {
      val all = withStored(state.value)
      if (!unread) {
        // With nothing to store the file stays, also one that is lost: only a change may delete it.
        if (unsaved || all.accounts.isNotEmpty()) persist(all)
        publish(all)
      } else keepRemoved()
    } else if (unsaved) persist(state.value)
    trying = unread || unsaved
    !trying
  }

  /**
   * A failed write (disk full, Keystore unavailable) keeps the change in memory for this process
   * rather than crashing the player; the exception is dropped because its message is unvetted.
   */
  private fun persist(snapshot: YtAccountsSnapshot) {
    if (unread) {
      unsaved = true
      persistFailures++
      keepRemoved()
      return
    }
    try {
      if (snapshot.accounts.isEmpty()) secure.clear() else secure.save(YtAccountCodec.encode(snapshot))
      unsaved = false
      removed = emptySet() // the file no longer has them
    } catch (e: Exception) {
      unsaved = true
      persistFailures++
    }
    keepRemoved()
  }

  /** Puts [removed] on disk if something else is there. A failure is repeated with the next try. */
  private fun keepRemoved() {
    if (removed == removedOnDisk) return
    try {
      secure.saveRemoved(removed)
      removedOnDisk = removed
    } catch (e: Exception) {
      unsaved = true
    }
  }

  /** Count of writes that failed to reach disk (diagnostics only). */
  @Volatile var persistFailures = 0
    private set

  /** [now] with the stored accounts it lacks, except those signed out, if the file can be read by now. */
  private fun withStored(now: YtAccountsSnapshot): YtAccountsSnapshot {
    val stored = read() ?: return now
    val left = now.accounts.map { it.account.id }.toSet() + removed
    val all = stored.accounts.filterNot { it.account.id in left } + now.accounts
    val active = (now.activeId ?: stored.activeId).takeIf { id -> all.any { it.account.id == id } }
    return YtAccountsSnapshot(all, active ?: all.firstOrNull()?.account?.id)
  }

  /** A missing, corrupt or lost file means "no accounts"; null when it can't be read just now ([unread]). */
  private fun read(): YtAccountsSnapshot? {
    val result = when (val file = secure.readSealed()) {
      is SealedRead.Text -> file.text?.let(YtAccountCodec::decode) ?: YtAccountsSnapshot.EMPTY
      SealedRead.Gone -> YtAccountsSnapshot.EMPTY
      SealedRead.Later -> null
    }
    unread = result == null
    return result
  }

  companion object {
    const val RETRY_FIRST_MS = 6_000L // after a Keystore that was away is waited for again
    const val RETRY_MAX_MS = 5 * 60_000L
  }
}
