package com.immortal.launcher.photosync

import com.immortal.launcher.photosync.PhotoSyncIndex.Entry
import com.immortal.launcher.photosync.PhotoSyncIndex.Index
import com.immortal.launcher.photosync.PhotoSyncIndex.Tombstone
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Only what the owner deleted may count as deleted: anything else takes the photo from every Portal. */
class PhotoSyncDeletionsTest {
  @get:Rule val tmp = TemporaryFolder()
  private fun photo(dir: File, name: String): File = File(dir, name).apply { writeText("photo $name") }
  private fun library(dir: File, state: String = "state.json"): PhotoSyncLibrary =
      PhotoSyncLibrary(dir, File(tmp.root, state), "me")
  private fun entry(name: String, seen: Long = 1_000): Entry = Entry(PhotoSyncIndex.sha256("photo $name"), name, 10, seen)
  private fun names(range: IntRange): List<String> = range.map { "p%04d.jpg".format(it) }

  /** [index] as another Portal gets it. */
  private fun sent(index: Index): Index = checkNotNull(PhotoSyncIndex.decode(PhotoSyncIndex.encode(index)))

  /** What a Portal with this code moves to the trash on getting [theirs]. */
  private fun trashedHere(mine: Index, theirs: Index, nowMs: Long): List<String> =
      PhotoSyncIndex.toTrash(mine, PhotoSyncIndex.believed(sent(theirs)).tombstones, "third", true, nowMs).map { it.name }

  /** A Portal with version 1.391, "share deletions" on: how it scanned its album and took a list it was sent. */
  private class OldPortal {
    var index = Index(emptyList(), emptyList())

    /** [files] null: the folder can't be listed. */
    fun scan(files: List<Entry>?, nowMs: Long) {
      val seen = index.entries.associate { it.hash to it.seen }
      val present = files.orEmpty().sortedBy { it.name }.take(2_000).map { it.copy(seen = seen[it.hash] ?: nowMs) }
      val gone = seen.keys - present.map { it.hash }.toSet()
      val tombs = index.tombstones + gone.map { Tombstone(it, nowMs, "old", true) }
      index = Index(present, PhotoSyncIndex.mergeTombstones(Index(present, tombs), emptyList(), nowMs))
    }

    fun trashes(theirs: Index, nowMs: Long): List<String> =
        PhotoSyncIndex.toTrash(index, theirs.tombstones, "old", true, nowMs).map { it.name }
  }

  // --- more photos than a list holds ---

  @Test fun photosBeyondTwoThousandAreNotDeleted() {
    val album = tmp.newFolder("album")
    names(1..2_000).forEach { photo(album, it) }
    val lib = library(album)
    lib.scan(1_000, true)
    val old = OldPortal().apply { scan(names(1..2_000).map { entry(it) }, 1_000) }
    listOf("a1.jpg", "a2.jpg", "a3.jpg").forEach { photo(album, it) } // sorted before all others
    lib.scan(2_000, true)
    assertTrue(lib.index().tombstones.isEmpty())
    assertEquals(2_003, lib.index().entries.size)
    assertEquals("a list stays as long as others can read", 2_000, sent(lib.index()).entries.size)
    assertTrue(old.trashes(sent(lib.index()), 2_000).isEmpty())
    File(album, "p2000.jpg").delete()
    lib.scan(3_000, true)
    assertEquals("one that is gone still counts", listOf(Tombstone(entry("p2000.jpg").hash, 3_000, "me", true)), lib.index().tombstones)
    assertEquals(listOf("p2000.jpg"), old.trashes(sent(lib.index()), 3_000))
  }

  @Test fun whatAnOldPortalDroppedFromItsFullListIsNotDeletedHere() {
    val shared = names(1..1_999).map { entry(it) }
    val old = OldPortal().apply { scan(shared, 1_000); scan(shared + (1..5).map { entry("a$it.jpg") }, 2_000) }
    val mine = Index(shared, emptyList())
    assertEquals("it does call them deleted", 4, PhotoSyncIndex.toTrash(mine, old.index.tombstones, "me", true, 3_000).size)
    assertTrue(trashedHere(mine, old.index, 3_000).isEmpty())
  }

  @Test fun aDeletionOnAPortalWithRoomInItsListStillCounts() {
    val shared = names(1..30).map { entry(it) }
    val old = OldPortal().apply { scan(shared, 1_000); scan(shared.drop(1), 2_000) }
    assertEquals(listOf("p0001.jpg"), trashedHere(Index(shared, emptyList()), old.index, 3_000))
  }

  @Test fun aPhotoWhoseFileIsThereButBrokenIsNotDeleted() {
    val album = tmp.newFolder("album")
    names(1..3).forEach { photo(album, it) }
    val old = OldPortal().apply { scan(names(1..3).map { entry(it) }, 1_000) }
    val lib = library(album)
    lib.scan(1_000, true)
    File(album, "p0001.jpg").writeText("")
    File(album, "p0002.jpg").writeText("cut off")
    lib.scan(2_000, true)
    assertTrue(lib.index().tombstones.isEmpty())
    assertTrue("the good copies stay", old.trashes(sent(lib.index()), 2_000).isEmpty())
  }
}
