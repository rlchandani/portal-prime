package com.immortal.launcher.photosync

import android.util.Log
import com.immortal.launcher.SavedFiles
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito
import java.io.File
import java.io.IOException

class PhotoSyncLibraryTest {
  @get:Rule val tmp = TemporaryFolder()
  private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
  private fun photo(dir: File, name: String, salt: String) = File(dir, name).apply { writeBytes(jpeg + salt.toByteArray()) }
  private fun library(dir: File, state: File = File(tmp.root, "state.json")) = PhotoSyncLibrary(dir, state, "me")

  @Test fun scanIndexesPhotosByContentAndCountsADuplicateOnce() {
    val album = tmp.newFolder("album")
    photo(album, "a.jpg", "one"); photo(album, "copy.jpg", "one"); photo(album, "b.jpg", "two")
    File(album, ".hidden.jpg").writeBytes(jpeg); File(album, "notes.txt").writeText("x")
    val lib = library(album)
    assertTrue(lib.scan(1_000, deletesShared = false))
    val index = lib.index()
    assertEquals(2, index.entries.size)
    assertTrue(index.entries.all { PhotoSyncIndex.validHash(it.hash) && it.seen == 1_000L })
    assertFalse("an unchanged folder is not a change", lib.scan(2_000, deletesShared = false))
  }

  @Test fun aDeletedPhotoBecomesOurTombstoneSharedOnlyWhenDeletesAreOn() {
    val album = tmp.newFolder("album")
    val a = photo(album, "a.jpg", "one"); val b = photo(album, "b.jpg", "two"); photo(album, "c.jpg", "three")
    val lib = library(album)
    lib.scan(1_000, deletesShared = false)
    val hashA = lib.index().entries.first { it.name == "a.jpg" }.hash
    a.delete()
    assertTrue(lib.scan(2_000, deletesShared = false))
    assertEquals(listOf(PhotoSyncIndex.Tombstone(hashA, 2_000, "me", false)), lib.index().tombstones)
    b.delete()
    lib.scan(3_000, deletesShared = true)
    assertTrue(lib.index().tombstones.any { it.by == "me" && it.shared && it.at == 3_000L })
  }

  @Test fun reAddingADeletedPhotoSupersedesOurTombstone() {
    val album = tmp.newFolder("album")
    val a = photo(album, "a.jpg", "one")
    val lib = library(album)
    lib.scan(1_000, false); a.delete(); lib.scan(2_000, false)
    assertEquals(1, lib.index().tombstones.size)
    photo(album, "again.jpg", "one")
    lib.scan(3_000, false)
    assertTrue(lib.index().tombstones.isEmpty())
    assertEquals(3_000L, lib.index().entries.single().seen)
  }

  @Test fun trashMovesCopiesIntoTheHiddenBinWithoutMakingNewTombstones() {
    val album = tmp.newFolder("album")
    photo(album, "a.jpg", "one")
    val lib = library(album)
    lib.scan(1_000, false)
    val hash = lib.index().entries.single().hash
    assertEquals(1, lib.trash(listOf(hash), 5_000))
    assertFalse(File(album, "a.jpg").exists())
    assertEquals(1, File(album, PhotoSyncLibrary.TRASH_DIR).listFiles()!!.size)
    lib.scan(6_000, true)
    assertTrue("a synced deletion is not this Portal's own deletion", lib.index().tombstones.none { it.by == "me" })
  }

  @Test fun theTrashIsPurgedAfterTheTombstoneLifetime() {
    val album = tmp.newFolder("album")
    photo(album, "a.jpg", "one")
    val lib = library(album)
    lib.scan(1_000, false)
    lib.trash(listOf(lib.index().entries.single().hash), 1_000)
    lib.scan(1_000 + PhotoSyncIndex.TOMBSTONE_TTL_MS + 1, false)
    assertTrue(File(album, PhotoSyncLibrary.TRASH_DIR).listFiles()!!.isEmpty())
  }

  @Test fun stateSurvivesARestartSoFirstSeenTimesAndTombstonesPersist() {
    val album = tmp.newFolder("album")
    val state = File(tmp.root, "persist.json")
    val a = photo(album, "a.jpg", "one"); photo(album, "b.jpg", "two")
    library(album, state).apply { scan(1_000, false); a.delete(); scan(2_000, true) }
    val reborn = library(album, state)
    assertEquals(1_000L, reborn.index().entries.single().seen)
    assertEquals(1, reborn.index().tombstones.size)
    assertFalse(reborn.scan(3_000, true))
  }

  @Test fun anUnscannedLibraryIsNotReadyEvenWhenItsFolderHoldsPhotos() {
    // Regression (2026-12-02): an exchange answered before the first scan advertised an empty album,
    // and the peer's reply made this Portal fetch duplicates of photos it already held.
    val album = tmp.newFolder("album")
    photo(album, "a.jpg", "one")
    val lib = library(album)
    assertFalse(lib.scanned)
    assertTrue(lib.index().entries.isEmpty())
    lib.scan(1_000, false)
    assertTrue(lib.scanned)
    assertEquals(1, lib.index().entries.size)
  }

  @Test fun anIdenticalClashCopyMovesToTheTrashButADifferentOrOrphanedOneStays() {
    val album = tmp.newFolder("album")
    photo(album, "beach.jpg", "sea"); photo(album, "beach (2).jpg", "sea")      // exact duplicate: trashed
    photo(album, "cat.jpg", "cat"); photo(album, "cat (2).jpg", "another cat")  // a different photo: kept
    photo(album, "solo (3).jpg", "solo")                                         // no base file: kept
    val lib = library(album)
    lib.scan(1_000, deletesShared = true)
    assertFalse(File(album, "beach (2).jpg").exists())
    assertTrue(File(album, "beach.jpg").exists())
    assertTrue(File(album, "cat (2).jpg").exists())
    assertTrue(File(album, "solo (3).jpg").exists())
    assertEquals(1, File(album, PhotoSyncLibrary.TRASH_DIR).listFiles()!!.size)
    assertEquals(4, lib.index().entries.size)
    assertTrue("removing a duplicate is not a deletion", lib.index().tombstones.isEmpty())
  }

  @Test fun fileForServesOnlyAHeldUnchangedPhoto() {
    val album = tmp.newFolder("album")
    val a = photo(album, "a.jpg", "one")
    val lib = library(album)
    lib.scan(1_000, false)
    val hash = lib.index().entries.single().hash
    assertEquals(a.canonicalPath, lib.fileFor(hash)!!.canonicalPath)
    a.appendBytes(byteArrayOf(1))
    assertNull("a file that changed since the scan is not served", lib.fileFor(hash))
    assertNull(lib.fileFor("f".repeat(64)))
  }

  @Test fun aDamagedRecordKeepsWhatWasDeletedHereAndTheOldText() {
    val album = tmp.newFolder("album")
    val state = File(tmp.root, "damaged.json")
    val gone = "a".repeat(64)
    val row = "[\"$gone\",2000,\"me\",0]"
    for (raw in listOf("{\"tombs\":[$row],\"known\":[[\"b", "{\"tombs\":[$row,[\"bad\"],7],\"known\":[],\"cache\":{}}")) {
      state.writeText(raw)
      Mockito.mockStatic(Log::class.java).use {
        library(album, state).scan(3_000, false)
        assertEquals(raw, SavedFiles.aside(state).readText())
        // Saved whole again, though the album itself didn't change.
        assertEquals(listOf(PhotoSyncIndex.Tombstone(gone, 2_000, "me", false)), library(album, state).index().tombstones)
        assertEquals(raw, SavedFiles.aside(state).readText())
      }
    }
  }

  @Test fun aRecordThatCannotBeReadIsNotSavedOver() {
    val album = tmp.newFolder("album")
    photo(album, "a.jpg", "one")
    val state = File(tmp.root, "busy.json").apply { mkdirs() } // a folder: there, but reading it fails
    val lib = library(album, state)
    assertThrows(IOException::class.java) { lib.scan(1_000, false) }
    assertFalse("No exchange with other Portals yet", lib.scanned)
    state.delete()
    assertTrue("Tried again", lib.scan(2_000, false))
    assertTrue(state.isFile)
  }

  @Test fun aRecordThatCouldNotBeSavedIsSavedByTheNextScan() {
    val album = tmp.newFolder("album")
    photo(album, "a.jpg", "one")
    val state = File(tmp.root, "full.json")
    val inTheWay = File(tmp.root, "full.json.tmp").apply { mkdirs() }
    val lib = library(album, state)
    Mockito.mockStatic(Log::class.java).use { lib.scan(1_000, false) }
    assertFalse(state.exists())
    inTheWay.delete()
    assertFalse("Nothing changed in the album", lib.scan(2_000, false))
    assertEquals(1_000L, library(album, state).index().entries.single().seen)
  }

  @Test fun aPhotoThatCannotBeReadAfterTheCacheWasLostIsNotDeleted() {
    val album = tmp.newFolder("album")
    val state = File(tmp.root, "cache.json")
    photo(album, "a.jpg", "one"); photo(album, "b.jpg", "two")
    library(album, state).scan(1_000, true)
    val before = library(album, state).index().entries.toSet()
    state.writeText(org.json.JSONObject(state.readText()).put("cache", org.json.JSONObject()).toString())
    var busy = true
    val lib = PhotoSyncLibrary(album, state, "me") { file ->
      if (busy && file.name == "a.jpg") throw IOException("busy")
      file.inputStream().use { PhotoSyncLibrary.sha256(it) }
    }
    lib.scan(2_000, true)
    assertTrue(lib.index().tombstones.isEmpty())
    assertEquals(before, lib.index().entries.toSet())
    busy = false
    File(album, "b.jpg").delete()
    lib.scan(3_000, true)
    assertEquals("One that is gone still is", 1, lib.index().tombstones.size)
    assertEquals(listOf("a.jpg"), lib.index().entries.map { it.name })
  }

  // --- photos received in an exchange ---

  private fun hashOf(file: File): String = file.inputStream().use { PhotoSyncLibrary.sha256(it) }

  private fun PhotoSyncLibrary.receive(name: String, nowMs: Long = 1_000) {
    noteStored(hashOf(photo(folder, name, name)), name, nowMs)
  }

  /** What a restarted app would read. */
  private fun recorded(album: File, state: File): Int = library(album, state).index().entries.size

  @Test fun receivedPhotosAreRecordedEveryTwentyAndAtTheEnd() {
    val album = tmp.newFolder("album")
    val state = File(tmp.root, "received.json")
    val lib = library(album, state)
    lib.scan(1_000, false)
    val seen = mutableListOf<Int>()
    lib.receiving { for (i in 1..45) { lib.receive("p$i.jpg"); seen += recorded(album, state) } }
    assertEquals(List(19) { 0 } + List(20) { 20 } + List(6) { 40 }, seen)
    assertEquals(45, recorded(album, state))
    assertEquals(45, lib.index().entries.size)
  }

  @Test fun anExchangeThatFailsOrIsStoppedStillRecordsWhatCame() {
    for ((i, end) in listOf(IOException("gone"), InterruptedException(), java.util.concurrent.CancellationException()).withIndex()) {
      val album = tmp.newFolder("album$i")
      val state = File(tmp.root, "stopped$i.json")
      val lib = library(album, state)
      lib.scan(1_000, false)
      assertSame(end, assertThrows(Exception::class.java) { lib.receiving { lib.receive("a.jpg"); throw end } })
      assertEquals(1, recorded(album, state))
    }
  }

  @Test fun anExchangeIsOnlyDoneWhenEveryWantedPhotoArrived() {
    val album = tmp.newFolder("album")
    val lib = library(album)
    lib.scan(1_000, false)
    val wanted = listOf("a.jpg", "b.jpg").map { PhotoSyncIndex.Entry(PhotoSyncLibrary.sha256((jpeg + it.toByteArray()).inputStream()), it, 9, 1_000) }
    assertTrue(lib.arrived(emptyList()))
    lib.receiving { lib.receive("a.jpg") }
    assertFalse(lib.arrived(wanted))
    lib.receiving { lib.receive("b.jpg") }
    assertTrue(lib.arrived(wanted))
  }

  @Test fun anExchangeWithoutNewPhotosWritesNothing() {
    val album = tmp.newFolder("album")
    val state = File(tmp.root, "quiet.json")
    val lib = library(album, state)
    lib.scan(1_000, false)
    state.delete()
    lib.receiving { }
    assertFalse(state.exists())
  }

  @Test fun aPhotoWhoseEntryWasLostIsOnlyHashedAgain() {
    val album = tmp.newFolder("album")
    val state = File(tmp.root, "lost.json")
    val start = System.currentTimeMillis()
    photo(album, "old.jpg", "old")
    library(album, state).scan(start, true)
    // Received, and the app died before the record was written.
    val file = photo(album, "new.jpg", "new")
    val receivedAt = file.lastModified()
    val hash = hashOf(file)
    val hashed = mutableListOf<String>()
    val reborn = PhotoSyncLibrary(album, state, "me") { hashed += it.name; hashOf(it) }
    val restart = receivedAt + 3_600_000
    reborn.scan(restart, true)
    assertEquals(listOf("new.jpg"), hashed)
    assertTrue("not fetched a second time", reborn.holds(hash))
    assertTrue("nor taken for deleted here", reborn.index().tombstones.isEmpty())
    assertTrue(file.exists())
    assertEquals(restart, reborn.index().entries.first { it.hash == hash }.seen)
  }

  @Test fun aPhotoCopiedBackWithItsOldDateIsNotTakenByItsFormerDeletion() {
    val album = tmp.newFolder("album")
    val state = File(tmp.root, "back.json")
    val day = 86_400_000L
    val monday = System.currentTimeMillis() - 10 * day
    photo(album, "other.jpg", "other")
    library(album, state).scan(monday - day, true)
    state.setLastModified(monday - day)
    // Deleted elsewhere on Wednesday, copied back on Friday; the app restarts before it scans.
    val file = photo(album, "a.jpg", "one").apply { setLastModified(monday) }
    val wednesday = listOf(PhotoSyncIndex.Tombstone(hashOf(file), monday + 2 * day, "other", true))
    val friday = monday + 4 * day
    val reborn = library(album, state)
    reborn.scan(friday, true)
    assertTrue(PhotoSyncIndex.toTrash(reborn.index(), wednesday, "me", true, friday).isEmpty())
  }

  @Test fun aPhotoIsNotDeletedWhenItsFirstSeenTimeWasLost() {
    for ((i, record) in listOf("{\"tombs\":[],\"known\":[[\"b", "").withIndex()) staysWithSeenLost("album$i", record)
  }

  private fun staysWithSeenLost(name: String, record: String) {
    val album = tmp.newFolder(name)
    val state = File(tmp.root, "$name.json").apply { writeText(record) }
    photo(album, "a.jpg", "one").setLastModified(1_000)
    val lib = library(album, state)
    Mockito.mockStatic(Log::class.java).use { lib.scan(5_000, true) }
    val entry = lib.index().entries.single()
    assertEquals(5_000L, entry.seen)
    // It may have been copied back after this deletion, with its old date.
    val deleted = listOf(PhotoSyncIndex.Tombstone(entry.hash, 3_000, "other", true))
    assertTrue(PhotoSyncIndex.toTrash(lib.index(), deleted, "me", true, 5_000).isEmpty())
    // The other Portal, whatever its version, takes it back.
    val other = PhotoSyncIndex.Index(emptyList(), deleted)
    assertEquals(listOf(entry.hash), PhotoSyncIndex.toFetch(other, lib.index(), "other", 5_000).map { it.hash })
  }
}
