package com.immortal.launcher.photosync

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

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
    val a = photo(album, "a.jpg", "one"); val b = photo(album, "b.jpg", "two")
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
}
