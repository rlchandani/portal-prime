/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.youtube

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class YtAccountsTest {
  private val playlistsBody = """{"items":[{"id":"PL1","snippet":{"title":"Road"},"contentDetails":{"itemCount":3}}]}"""

  @Test fun refreshesAccessTokenOnceOn401AndRetries() = runBlocking {
    var tokenCalls = 0
    val transport = FakeTransport { req ->
      when {
        req.url.startsWith(YtEndpoints.TOKEN) -> ok(tokenGrant("AT-${++tokenCalls}"))
        req.headers["Authorization"] == "Bearer AT-1" -> YtHttpResponse(401, "{}")
        else -> ok(playlistsBody)
      }
    }
    val library = newLibrary(transport, secure = MemorySecureStore(storedAccounts("UC-A" to "RT-A")))
    val result = library.playlists().last()
    assertEquals("PL1", ((result as YtResult.Ok).value.value.single()).id)
    assertEquals(2, tokenCalls)
    val refresh = transport.requests.first()
    assertEquals("refresh_token", refresh.formValue("grant_type"))
    assertEquals("RT-A", refresh.formValue("refresh_token"))
  }

  @Test fun persistent401AfterRefreshIsNeedsSignInWithoutLooping() = runBlocking {
    val transport = FakeTransport { req ->
      if (req.url.startsWith(YtEndpoints.TOKEN)) ok(tokenGrant("AT")) else YtHttpResponse(401, "{}")
    }
    val library = newLibrary(transport, secure = MemorySecureStore(storedAccounts("UC-A" to "RT-A")))
    assertEquals(YtResult.NeedsSignIn, library.playlists().last())
    assertEquals(2, transport.count("/playlists"))
  }

  @Test fun accessTokenIsReusedUntilItExpires() = runBlocking {
    val clock = FakeClock()
    val transport = FakeTransport { req ->
      if (req.url.startsWith(YtEndpoints.TOKEN)) ok(tokenGrant("AT", expiresIn = 3600)) else ok(playlistsBody)
    }
    val library = newLibrary(transport, clock, MemorySecureStore(storedAccounts("UC-A" to "RT-A")))
    library.playlists().last()
    clock.now += 11 * 60_000L
    library.playlists().last()
    assertEquals(1, transport.count(YtEndpoints.TOKEN))
    clock.now += 60 * 60_000L
    library.playlists().last()
    assertEquals(2, transport.count(YtEndpoints.TOKEN))
  }

  @Test fun invalidGrantMarksAccountNeedsSignInAndPersistsIt() = runBlocking {
    val secure = MemorySecureStore(storedAccounts("UC-A" to "RT-A"))
    val transport = FakeTransport { oauthError(400, "invalid_grant") }
    val library = newLibrary(transport, secure = secure)
    assertEquals(YtResult.NeedsSignIn, library.playlists().last())
    assertTrue(library.accounts.value.single().needsSignIn)
    assertTrue(library.activeAccount.value!!.needsSignIn)
    val reloaded = newLibrary(FakeTransport(), secure = secure)
    assertTrue(reloaded.accounts.value.single().needsSignIn)
    // A marked account doesn't keep hammering /token.
    library.playlists().last()
    assertEquals(1, transport.count(YtEndpoints.TOKEN))
  }

  @Test fun offlineRefreshIsOfflineAndDoesNotMarkAccount() = runBlocking {
    val transport = FakeTransport().apply { offline = true }
    val library = newLibrary(transport, secure = MemorySecureStore(storedAccounts("UC-A" to "RT-A")))
    assertEquals(YtResult.Offline, library.playlists().last())
    assertFalse(library.accounts.value.single().needsSignIn)
  }

  @Test fun noAccountMeansNeedsSignIn() = runBlocking {
    assertEquals(YtResult.NeedsSignIn, newLibrary(FakeTransport()).playlists().last())
  }

  @Test fun signOutRevokesThenDeletesLocally() = runBlocking {
    val secure = MemorySecureStore(storedAccounts("UC-A" to "RT-A", "UC-B" to "RT-B"))
    val cache = MemoryCacheStore().apply { write("a.UC-A.playlists", "x"); write("a.UC-B.playlists", "y") }
    val transport = FakeTransport { ok("{}") }
    val library = newLibrary(transport, secure = secure, cache = cache)
    assertTrue(library.signOut("UC-A"))
    val revoke = transport.requests.single()
    assertTrue(revoke.url.startsWith(YtEndpoints.REVOKE))
    assertEquals("POST", revoke.method)
    assertEquals("RT-A", revoke.formValue("token"))
    assertFalse("token never in the URL", revoke.url.contains("RT-A"))
    assertEquals(listOf("UC-B"), library.accounts.value.map { it.id })
    assertEquals("UC-B", library.activeAccount.value?.id)
    assertFalse(secure.text!!.contains("RT-A"))
    assertNull(cache.read("a.UC-A.playlists"))
    assertEquals("y", cache.read("a.UC-B.playlists"))
  }

  @Test fun signOutWhileOfflineStillDeletesLocally() = runBlocking {
    val secure = MemorySecureStore(storedAccounts("UC-A" to "RT-A"))
    val library = newLibrary(FakeTransport().apply { offline = true }, secure = secure)
    assertFalse("revoke didn't reach Google", library.signOut("UC-A"))
    assertTrue(library.accounts.value.isEmpty())
    assertNull(library.activeAccount.value)
    assertFalse(secure.text.orEmpty().contains("RT-A"))
  }

  @Test fun switchingAccountIsPersistedAndUsedForRequests() = runBlocking {
    val secure = MemorySecureStore(storedAccounts("UC-A" to "RT-A", "UC-B" to "RT-B"))
    val transport = FakeTransport { req ->
      if (req.url.startsWith(YtEndpoints.TOKEN)) ok(tokenGrant("AT-for-" + req.formValue("refresh_token")))
      else ok(playlistsBody)
    }
    val library = newLibrary(transport, secure = secure)
    assertEquals("UC-A", library.activeAccount.value?.id)
    assertTrue(library.switchAccount("UC-B"))
    assertFalse(library.switchAccount("UC-NOPE"))
    assertEquals("UC-B", library.activeAccount.value?.id)
    assertEquals("UC-B", newLibrary(FakeTransport(), secure = secure).activeAccount.value?.id)
    library.playlists().last()
    assertEquals("Bearer AT-for-RT-B", transport.requests.last().headers["Authorization"])
  }

  /** The accounts file with a Keystore in front of it. [failure] is what reading it throws. */
  private class Guarded(var text: String?, var failure: Exception?) : YtSecureStore {
    var full = false
    /** The list of removed accounts, and what reading it throws. */
    var removed: String? = null
    var removedFailure: Exception? = null
    var removedFull = false
    /** Runs once, while the accounts are on their way to the disk. */
    var whileSaving: (() -> Unit)? = null
    override fun load(): String? { failure?.let { throw it }; return text }
    override fun save(text: String) {
      whileSaving?.also { whileSaving = null }?.invoke()
      if (full) throw java.io.IOException("full")
      this.text = text
      failure = null
    }
    override fun clear() { if (full) throw java.io.IOException("full"); text = null }
    override fun loadRemoved(): String? { removedFailure?.let { throw it }; return removed }
    override fun saveRemoved(text: String?) {
      if (removedFull) throw java.io.IOException("full")
      removed = text
      removedFailure = null
    }
    fun removedIds() = YtRemovedCodec.decode(removed).keys
  }

  private fun account(id: String) = YtAccount(id, id, null, false)

  @Test fun aFailedReadAtTheStartDoesNotCostTheOtherAccounts() = runBlocking {
    val file = Guarded(storedAccounts("UC-A" to "RT-A"), java.io.IOException("away"))
    val before = file.text
    val store = YtAccountStore(file)
    assertTrue(store.accounts.value.isEmpty())
    store.upsert(account("UC-B"), "RT-B")
    assertEquals("not written over", before, file.text)
    assertEquals("works meanwhile", "UC-B", store.active.value?.id)
    file.failure = null
    store.upsert(account("UC-C"), "RT-C")
    assertEquals(listOf("UC-A", "UC-B", "UC-C"), store.accounts.value.map { it.id })
    assertEquals(listOf("UC-A", "UC-B", "UC-C"), YtAccountStore(Guarded(file.text, null)).accounts.value.map { it.id })
  }

  @Test fun aFailedFirstReadIsRepeatedAndASignInMadeMeanwhileIsStored() = runBlocking {
    val file = Guarded(storedAccounts("UC-A" to "RT-A"), java.io.IOException("away"))
    val waiting = ArrayDeque<Pair<Long, suspend () -> Unit>>()
    val store = YtAccountStore(file) { ms, task -> waiting += ms to task }
    store.upsert(account("UC-B"), "RT-B")
    repeat(12) { waiting.removeFirst().second() }
    assertEquals("one try at a time, less and less often", YtAccountStore.RETRY_MAX_MS, waiting.single().first)
    file.failure = null
    waiting.removeFirst().second()
    assertEquals(listOf("UC-A", "UC-B"), store.accounts.value.map { it.id })
    assertEquals("UC-B", store.active.value?.id)
    assertEquals(listOf("UC-A", "UC-B"), YtAccountStore(Guarded(file.text, null)).accounts.value.map { it.id })
    assertTrue("and then it stops", waiting.isEmpty())
  }

  @Test fun anAccountSignedOutWhileTheFileCouldNotBeReadStaysOut() = runBlocking {
    val file = Guarded(storedAccounts("UC-A" to "RT-A", "UC-B" to "RT-B"), java.io.IOException("away"))
    val waiting = ArrayDeque<suspend () -> Unit>()
    val store = YtAccountStore(file) { _, task -> waiting += task }
    store.upsert(account("UC-A"), "RT-A2")
    store.remove("UC-A")
    file.failure = null
    waiting.removeFirst()()
    assertEquals(listOf("UC-B"), store.accounts.value.map { it.id })
    assertEquals("UC-B", store.active.value?.id)
    assertEquals(listOf("UC-B"), YtAccountStore(Guarded(file.text, null)).accounts.value.map { it.id })
  }

  @Test fun signingInAgainAfterThatSignOutCounts() = runBlocking {
    val file = Guarded(storedAccounts("UC-A" to "RT-A"), java.io.IOException("away"))
    val store = YtAccountStore(file)
    store.upsert(account("UC-A"), "RT-A2")
    store.remove("UC-A")
    store.upsert(account("UC-A"), "RT-A3")
    file.failure = null
    store.markNeedsSignIn("UC-X") // any change reads the file again
    assertEquals("RT-A3", store.refreshTokenFor("UC-A"))
    assertEquals(1, YtAccountStore(Guarded(file.text, null)).accounts.value.size)
  }

  @Test fun aSignOutWhileTheFileCouldNotBeReadSurvivesARestart() = runBlocking {
    val file = Guarded(storedAccounts("UC-A" to "RT-A", "UC-B" to "RT-B"), java.io.IOException("away"))
    val before = YtAccountStore(file)
    before.upsert(account("UC-A"), "RT-A2")
    before.remove("UC-A")
    assertEquals(setOf("UC-A"), file.removedIds())
    val waiting = ArrayDeque<suspend () -> Unit>()
    val store = YtAccountStore(file) { _, task -> waiting += task } // restarted, and it is still away
    file.failure = null
    file.full = true
    waiting.removeFirst()()
    assertEquals(listOf("UC-B"), store.accounts.value.map { it.id })
    assertEquals("kept until the accounts are stored", setOf("UC-A"), file.removedIds())
    file.full = false
    waiting.removeFirst()()
    assertFalse(file.text!!.contains("RT-A"))
    assertTrue(file.removed == null)
    assertTrue(waiting.isEmpty())
  }

  @Test fun afterARestartWithAReadableFileTheSignOutIsStoredByItself() = runBlocking {
    val file = Guarded(storedAccounts("UC-A" to "RT-A"), null).apply { removed = "t1 UC-A" }
    val waiting = ArrayDeque<suspend () -> Unit>()
    val store = YtAccountStore(file) { _, task -> waiting += task }
    assertTrue(store.accounts.value.isEmpty())
    waiting.removeFirst()()
    assertNull(file.text)
    assertTrue(file.removed == null && waiting.isEmpty())
  }

  @Test fun signingInAgainTakesTheAccountOffTheRemovedOnes() = runBlocking {
    val file = Guarded(storedAccounts("UC-A" to "RT-A"), java.io.IOException("away"))
    val store = YtAccountStore(file)
    store.upsert(account("UC-A"), "RT-A2")
    store.remove("UC-A")
    assertEquals(setOf("UC-A"), file.removedIds())
    store.upsert(account("UC-A"), "RT-A3")
    assertTrue(file.removed == null)
  }

  @Test fun removedOnesThatCouldNotBeWrittenAreWrittenLater() = runBlocking {
    val file = Guarded(storedAccounts("UC-A" to "RT-A"), java.io.IOException("away")).apply { removedFull = true }
    val waiting = ArrayDeque<suspend () -> Unit>()
    val store = YtAccountStore(file) { _, task -> waiting += task }
    store.upsert(account("UC-A"), "RT-A2")
    store.remove("UC-A")
    assertTrue(store.accounts.value.isEmpty())
    file.removedFull = false
    waiting.removeFirst()() // the accounts are still away
    assertEquals(setOf("UC-A"), file.removedIds())
  }

  @Test fun aFailedDeleteOfTheLastAccountIsTriedAgain() = runBlocking {
    val file = Guarded(storedAccounts("UC-A" to "RT-A"), null).apply { full = true }
    val waiting = ArrayDeque<suspend () -> Unit>()
    val store = YtAccountStore(file) { _, task -> waiting += task }
    store.remove("UC-A")
    assertTrue("not after a restart either", YtAccountStore(file).accounts.value.isEmpty())
    file.full = false
    waiting.removeFirst()()
    assertNull(file.text)
    assertTrue(file.removed == null && waiting.isEmpty())
  }

  @Test fun anOldListOfRemovedAccountsNeverDeletesALostOrDamagedFile() = runBlocking {
    val lost = Guarded(storedAccounts("UC-B" to "RT-B"), com.immortal.launcher.SealingKeyLostException())
    listOf(lost, Guarded("{not json", null)).forEach { file ->
      file.removed = "t1 UC-A"
      val before = file.text
      val waiting = ArrayDeque<suspend () -> Unit>()
      val store = YtAccountStore(file) { _, task -> waiting += task }
      waiting.removeFirst()()
      assertEquals(before, file.text)
      assertTrue("nothing left to do", waiting.isEmpty())
      store.upsert(account("UC-C"), "RT-C")
      assertEquals(listOf("UC-C"), YtAccountStore(Guarded(file.text, null)).accounts.value.map { it.id })
    }
  }

  @Test fun aListThatCannotBeReadOnceIsNotAnEmptyOne() = runBlocking {
    val file = Guarded(storedAccounts("UC-A" to "RT-A", "UC-B" to "RT-B"), null)
    file.removed = "t1 UC-A"
    file.removedFailure = java.io.IOException("away")
    val before = file.text
    val waiting = ArrayDeque<suspend () -> Unit>()
    val store = YtAccountStore(file) { _, task -> waiting += task }
    assertTrue(store.accounts.value.isEmpty())
    store.upsert(account("UC-C"), "RT-C")
    assertEquals(before, file.text)
    assertEquals(setOf("UC-A"), file.removedIds())
    file.removedFailure = null
    waiting.removeFirst()()
    assertEquals(listOf("UC-B", "UC-C"), store.accounts.value.map { it.id })
    assertEquals(listOf("UC-B", "UC-C"), YtAccountStore(Guarded(file.text, null)).accounts.value.map { it.id })
    assertTrue(file.removed == null && waiting.isEmpty())
  }

  @Test fun aListThatStaysUnreadableCountsAsEmptyInTheEnd() = runBlocking {
    val file = Guarded(storedAccounts("UC-A" to "RT-A", "UC-B" to "RT-B"), null)
    file.removedFailure = java.io.IOException("broken")
    file.removedFull = true // it can't be deleted either
    val waiting = ArrayDeque<suspend () -> Unit>()
    val store = YtAccountStore(file) { _, task -> waiting += task }
    repeat(YtAccountStore.LIST_TRIES - 1) { waiting.removeFirst()() }
    assertTrue(store.accounts.value.isEmpty())
    waiting.removeFirst()()
    assertEquals(listOf("UC-A", "UC-B"), store.accounts.value.map { it.id })
    assertTrue(waiting.isEmpty())
  }

  @Test fun aSignInWhileTheListStaysUnreadableCostsNoOtherAccount() = runBlocking {
    val file = Guarded(storedAccounts("UC-A" to "RT-A"), null).apply { removedFailure = java.io.IOException("broken") }
    val before = file.text
    val waiting = ArrayDeque<suspend () -> Unit>()
    val store = YtAccountStore(file) { _, task -> waiting += task }
    store.upsert(account("UC-B"), "RT-B")
    repeat(10) { store.markNeedsSignIn("UC-X") } // changes don't count as tries
    assertEquals(before, file.text)
    repeat(YtAccountStore.LIST_TRIES) { waiting.removeFirst()() }
    assertEquals(listOf("UC-A", "UC-B"), store.accounts.value.map { it.id })
    assertEquals("UC-B", store.active.value?.id)
    assertEquals(listOf("UC-A", "UC-B"), YtAccountStore(file).accounts.value.map { it.id })
    assertTrue(waiting.isEmpty())
  }

  @Test fun anAccountThatCouldNotBeTakenOffTheListStaysSignedIn() = runBlocking {
    val file = Guarded(storedAccounts("UC-A" to "RT-A"), null).apply { removed = "t1 UC-A" }
    val store = YtAccountStore(file)
    file.removedFull = true
    store.upsert(account("UC-A"), "RT-A2")
    assertEquals("still on it", setOf("UC-A"), file.removedIds())
    val restarted = YtAccountStore(file)
    assertEquals("RT-A2", restarted.refreshTokenFor("UC-A"))
    file.removedFull = false
    file.full = true
    restarted.remove("UC-A")
    assertTrue("a later sign-out counts again", YtAccountStore(file).accounts.value.isEmpty())
  }

  @Test fun switchingToAnAccountThatIsBeingRemovedSaysNo() = runBlocking {
    val file = Guarded(storedAccounts("UC-A" to "RT-A", "UC-B" to "RT-B"), null)
    val store = YtAccountStore(file)
    var switched: Deferred<Boolean>? = null
    file.whileSaving = { switched = async(start = CoroutineStart.UNDISPATCHED) { store.setActive("UC-A") } }
    store.remove("UC-A")
    assertEquals(false, switched!!.await())
    assertEquals("UC-B", store.active.value?.id)
  }

  @Test fun aRetryThatFindsTheKeyLostLeavesTheFileAlone() = runBlocking {
    val file = Guarded(storedAccounts("UC-A" to "RT-A"), java.io.IOException("away"))
    val before = file.text
    val waiting = ArrayDeque<suspend () -> Unit>()
    val store = YtAccountStore(file) { _, task -> waiting += task }
    file.failure = com.immortal.launcher.SealingKeyLostException()
    waiting.removeFirst()()
    assertEquals(before, file.text)
    assertTrue("nothing left to do", waiting.isEmpty())
    store.upsert(account("UC-B"), "RT-B")
    assertEquals(listOf("UC-B"), YtAccountStore(Guarded(file.text, null)).accounts.value.map { it.id })
  }

  @Test fun aSignInThatCouldNotBeWrittenIsWrittenLater() = runBlocking {
    val file = Guarded(null, null).apply { full = true }
    val waiting = ArrayDeque<suspend () -> Unit>()
    val store = YtAccountStore(file) { _, task -> waiting += task }
    assertTrue(waiting.isEmpty())
    store.upsert(account("UC-B"), "RT-B")
    file.full = false
    waiting.removeFirst()()
    assertEquals(listOf("UC-B"), YtAccountStore(Guarded(file.text, null)).accounts.value.map { it.id })
    assertTrue(waiting.isEmpty())
  }

  @Test fun afterARealKeyLossSigningInAgainIsStored() = runBlocking {
    val file = Guarded(storedAccounts("UC-A" to "RT-A"), com.immortal.launcher.SealingKeyLostException())
    val store = YtAccountStore(file)
    store.upsert(account("UC-B"), "RT-B")
    assertEquals(0, store.persistFailures)
    assertEquals(listOf("UC-B"), YtAccountStore(Guarded(file.text, null)).accounts.value.map { it.id })
  }

  @Test fun corruptOrUnreadableStoreStartsEmptyInsteadOfThrowing() {
    val library = newLibrary(FakeTransport(), secure = MemorySecureStore("{not json"))
    assertTrue(library.accounts.value.isEmpty())
    val throwing = object : YtSecureStore {
      override fun load(): String = throw IllegalStateException("keystore gone")
      override fun save(text: String) = Unit
      override fun clear() = Unit
    }
    val other = YouTubeMusicLibrary(testClient, FakeTransport(), throwing, MemoryCacheStore(), FakeClock())
    assertTrue(other.accounts.value.isEmpty())
  }
}
