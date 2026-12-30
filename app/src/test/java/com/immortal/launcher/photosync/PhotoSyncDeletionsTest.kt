package com.immortal.launcher.photosync

import android.util.Log
import com.immortal.launcher.photosync.PhotoSyncIndex.Entry
import com.immortal.launcher.photosync.PhotoSyncIndex.Index
import com.immortal.launcher.photosync.PhotoSyncIndex.Tombstone
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito
import java.io.File
import java.io.IOException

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

  // --- storage that is missing ---

  /** An album of [count] photos, scanned at 1 000, and an old Portal with the same. */
  private fun sharedAlbum(count: Int): Triple<File, PhotoSyncLibrary, OldPortal> {
    val album = tmp.newFolder("album$count")
    names(1..count).forEach { photo(album, it) }
    val lib = library(album, "state$count.json").apply { scan(1_000, true) }
    return Triple(album, lib, OldPortal().apply { scan(names(1..count).map { entry(it) }, 1_000) })
  }

  private fun PhotoSyncLibrary.scanLogged(nowMs: Long) {
    Mockito.mockStatic(Log::class.java).use { scan(nowMs, true) }
  }

  @Test fun anAlbumThatCannotBeListedChangesNothing() {
    val (album, lib, old) = sharedAlbum(3)
    val state = File(tmp.root, "state3.json")
    val before = lib.index()
    val saved = state.readText()
    val away = File(tmp.root, "away")
    assertTrue(album.renameTo(away))
    assertThrows(IOException::class.java) { lib.scan(2_000, true) }
    assertEquals(before, lib.index())
    assertEquals(saved, state.readText())
    assertTrue(old.trashes(sent(lib.index()), 2_000).isEmpty())
    val restarted = library(album, "state3.json")
    assertThrows(IOException::class.java) { restarted.scan(2_000, true) }
    assertFalse("no exchange with other Portals yet", restarted.scanned)
    assertTrue(away.renameTo(album))
    assertFalse("all as it was", lib.scan(3_000, true))
  }

  @Test fun anAlbumThatIsSuddenlyEmptyIsNotEmptiedElsewhere() {
    for (count in listOf(1, 3, 25)) {
      val (album, lib, old) = sharedAlbum(count)
      val away = File(tmp.root, "away$count")
      assertTrue(album.renameTo(away) && album.mkdirs()) // the empty folder under a card that is out
      lib.scanLogged(2_000)
      assertTrue(old.trashes(sent(lib.index()), 2_000).isEmpty())
      lib.scan(2_000 + 3 * 86_400_000L, true)
      assertTrue("nor days later", lib.index().tombstones.none { it.shared })
      assertTrue(album.deleteRecursively() && away.renameTo(album))
      lib.scan(4 * 86_400_000L, true)
      assertEquals(count, lib.index().entries.size)
      assertTrue(lib.index().tombstones.isEmpty())
    }
  }

  @Test fun moreThanHalfOfTwentyGoneAtOnceIsNotShared() {
    val (album, lib, old) = sharedAlbum(20)
    names(1..11).forEach { File(album, it).delete() }
    lib.scanLogged(2_000)
    assertEquals(11, lib.index().tombstones.size)
    assertTrue(old.trashes(sent(lib.index()), 2_000).isEmpty())
    val theirs = Index(names(1..11).map { entry(it) }, emptyList())
    assertTrue("nor do they come back here", PhotoSyncIndex.toFetch(lib.index(), theirs, "me", 3_000).isEmpty())
  }

  @Test fun halfOfTwentyOrMostOfAFewAreShared() {
    for ((count, gone) in listOf(20 to 10, 19 to 18)) {
      val (album, lib, old) = sharedAlbum(count)
      names(1..gone).forEach { File(album, it).delete() }
      lib.scan(2_000, true)
      assertEquals(names(1..gone), old.trashes(sent(lib.index()), 2_000))
      assertEquals("and believed", names(1..gone),
          trashedHere(Index(names(1..count).map { entry(it) }, emptyList()), lib.index(), 2_000))
    }
  }

  @Test fun anOldPortalWithoutItsStorageEmptiesNothingHere() {
    val shared = names(1..30).map { entry(it) }
    val mine = Index(shared + names(31..100).map { entry(it) }, emptyList())
    for (left in listOf(null, emptyList(), shared.take(14))) {
      val old = OldPortal().apply { scan(shared, 1_000); scan(left, 2_000) }
      assertTrue(PhotoSyncIndex.toTrash(mine, old.index.tombstones, "me", true, 3_000).size >= 16)
      assertTrue(trashedHere(mine, old.index, 3_000).isEmpty())
    }
  }

  @Test fun deletionsOfDifferentScansAreJudgedApart() {
    val shared = names(1..30).map { entry(it) }
    val old = OldPortal().apply {
      scan(shared, 1_000)
      scan(shared.drop(1), 2_000) // one deleted
      scan(shared.drop(20), 3_000) // then most of them missing
    }
    assertEquals(listOf("p0001.jpg"), trashedHere(Index(shared, emptyList()), old.index, 4_000))
  }
}
