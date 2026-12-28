/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.util.Log
import com.immortal.launcher.youtube.YtSecureStore
import java.io.File
import java.util.concurrent.Executor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Everything on disk that holds faces: the encrypted file, one moved aside as unreadable, and their key. */
internal class WhosThereFaceFiles(private val sealed: YtSecureStore, private val unreadable: File, private val dropKey: () -> Unit) {
  /**
   * Stores [household], which no longer has somebody who asked to be deleted. A file moved aside as unreadable holds
   * everybody set up before it broke, possibly them too, and its key is still here. Nothing reads it back and the page
   * asked everybody in it to set up again, so all of it goes. First, so a failure leaves the person listed and stored.
   */
  fun saveWithout(household: WhosThereHousehold) {
    unreadable.delete()
    check(!unreadable.exists()) { "unreadable file still there" }
    save(household)
  }

  /** Throws when [household] couldn't be stored. With nobody left there is no file at all. */
  fun save(household: WhosThereHousehold) {
    if (household.people.isNotEmpty()) return sealed.save(WhosThereCodec.encode(household))
    deleteFiles()
    // The key goes last: while a file is left the person stays on the page, and must stay readable after a restart.
    check(gone()) { "file still there" }
    dropKey()
  }

  /** "Delete all": the key goes whatever happens, so a file that can't be deleted can never be read again. */
  fun wipe(): Boolean {
    deleteFiles()
    dropKey()
    return gone()
  }

  private fun deleteFiles() {
    runCatching { sealed.clear() } // whether it worked is asked of [gone]
    unreadable.delete()
  }

  private fun gone(): Boolean = sealed.load() == null && !unreadable.exists()
}

/**
 * The people Who's there? knows, kept the same in memory (the page) and on disk. All disk work runs in order on [io];
 * callbacks run there too.
 */
internal class WhosTherePeople(private val io: Executor) {
  private val household = MutableStateFlow(WhosThereHousehold())
  val state: StateFlow<WhosThereHousehold> = household.asStateFlow()

  /** Reads the file once more; null while it still can't be read. Set only while nobody knows what is in it. */
  @Volatile private var reread: (() -> WhosThereHousehold?)? = null

  fun loaded(from: WhosThereHousehold) {
    reread = null
    household.value = from
  }

  /**
   * Nobody is left: on the page now, and once more on [io] with [wipe]. A load or a change queued before this may bring
   * people back in between.
   */
  fun deleteAll(wipe: () -> Unit) {
    loaded(WhosThereHousehold())
    io.execute {
      loaded(WhosThereHousehold())
      wipe()
    }
  }

  /** The file couldn't be read, but may be later: [again] is tried before anything is written over it. */
  fun unread(again: () -> WhosThereHousehold?) { reread = again }

  /** Adds whoever is in the file to the people set up meanwhile. Throws while it can't be read, so nothing is written. */
  private fun recover() {
    val again = reread ?: return
    val stored = checkNotNull(again()) { "the saved people can't be read yet" }
    reread = null
    household.update { now -> stored.plus(now) }
  }

  fun update(files: WhosThereFaceFiles, edit: (WhosThereHousehold) -> WhosThereHousehold, onSaved: (Boolean) -> Unit) {
    household.update(edit)
    // The latest household, not this edit's: an older one could bring back a person deleted meanwhile ([delete]).
    io.execute { onSaved(stored { recover(); files.save(household.value) }) }
  }

  /**
   * A person leaves the page only once the file without them is really stored and no older file can hold them:
   * otherwise nobody showed, and the faces came back at the next start.
   */
  fun delete(files: WhosThereFaceFiles, id: String, onDone: (Boolean) -> Unit) = io.execute {
    val ok = stored { recover(); files.saveWithout(household.value.without(id)) }
    if (ok) household.update { it.without(id) }
    onDone(ok)
  }

  private fun stored(write: () -> Unit): Boolean = runCatching(write)
      .onFailure { Log.w("HearthpaneWhosThere", "household save failed (${it.javaClass.simpleName})") }.isSuccess
}
