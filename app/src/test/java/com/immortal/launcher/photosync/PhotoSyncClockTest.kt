package com.immortal.launcher.photosync

import com.immortal.launcher.SavedRows
import com.immortal.launcher.photosync.PhotoSyncIndex.Index
import com.immortal.launcher.photosync.PhotoSyncIndex.Tombstone
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** A clock that is wrong for a while must cost no photo. */
class PhotoSyncClockTest {
  @get:Rule val tmp = TemporaryFolder()
  private val minute = 60_000L
  private val day = 24 * 60 * minute
  private val monday = SavedRows.CLOCK_SET_MS + 10 * day
  private fun photo(dir: File, name: String): File = File(dir, name).apply { writeText("photo $name") }
  private fun hash(name: String): String = PhotoSyncIndex.sha256("photo $name")
  private fun library(dir: File): PhotoSyncLibrary = PhotoSyncLibrary(dir, File(tmp.root, "state.json"), "me")
  private fun trashed(album: File): List<File> = File(album, PhotoSyncLibrary.TRASH_DIR).listFiles().orEmpty().toList()

  /** What another Portal that deleted [names] at [atMs] makes [lib] move to the trash. */
  private fun taken(lib: PhotoSyncLibrary, names: List<String>, atMs: Long, nowMs: Long): List<String> {
    val body = PhotoSyncIndex.body(Index(emptyList(), names.map { Tombstone(hash(it), atMs, "other", true) }))
    val theirs = checkNotNull(PhotoSyncIndex.received(body, nowMs))
    return PhotoSyncIndex.toTrash(lib.index(), theirs.tombstones, "me", true, nowMs).map { it.name }
  }

  @Test fun aPhotoAddedAgainWhileThisClockWasBehindIsNotTaken() {
    for (restart in listOf(false, true)) {
      val album = tmp.newFolder("album$restart")
      File(tmp.root, "state.json").delete()
      photo(album, "old.jpg")
      var lib = library(album)
      lib.scan(monday - day, true, steadyMs = 3 * day)
      // Switched off until Friday; the clock still says Monday.
      lib.scan(monday, true, steadyMs = 5 * minute)
      photo(album, "again.jpg")
      lib.scan(monday + minute, true, steadyMs = 6 * minute)
      val both = listOf("again.jpg", "old.jpg")
      val wednesday = monday + 2 * day
      assertTrue("a deletion from the future", taken(lib, both, wednesday, monday + minute).isEmpty())
      if (restart) lib = library(album)
      val friday = monday + 4 * day
      lib.scan(friday, true, steadyMs = 7 * minute)
      assertEquals("only the one from before", listOf("old.jpg"), taken(lib, both, wednesday, friday))
      assertEquals(friday, lib.index().entries.first { it.name == "again.jpg" }.seen)
    }
  }

  @Test fun aClockAYearAheadEmptiesNoTrashAndSharesNoDeletionFromTheFuture() {
    val album = tmp.newFolder("album")
    listOf("a.jpg", "b.jpg", "c.jpg", "d.jpg").forEach { photo(album, it) }
    val lib = library(album)
    lib.scan(monday, true, steadyMs = day)
    assertEquals(1, lib.trash(listOf(hash("a.jpg")), monday))
    File(album, "b.jpg").delete()
    lib.scan(monday + 365 * day, true, steadyMs = day + minute)
    assertEquals(1, trashed(album).size)
    val now = monday + 2 * minute
    lib.scan(now, true, steadyMs = day + 2 * minute)
    assertEquals("one added later would go too", listOf(Tombstone(hash("b.jpg"), now, "me", false)), lib.index().tombstones)
    assertTrue(lib.index().entries.all { it.seen == now })
    lib.scan(now + 29 * day, true, steadyMs = 30 * day)
    assertEquals(1, trashed(album).size)
    lib.scan(now + 31 * day, true, steadyMs = 32 * day)
    assertTrue("thirty days that really passed", trashed(album).isEmpty())
  }

  @Test fun timeSwitchedOffDoesNotAgeTheTrash() {
    val album = tmp.newFolder("album")
    photo(album, "a.jpg"); photo(album, "b.jpg")
    library(album).apply { scan(monday, true, steadyMs = day); trash(listOf(hash("a.jpg")), monday) }
    val later = library(album)
    later.scan(monday + 365 * day, true, steadyMs = minute)
    assertEquals(1, trashed(album).size)
    later.scan(monday + 396 * day, true, steadyMs = 31 * day)
    assertTrue(trashed(album).isEmpty())
  }

  @Test fun theTrashOfAnOlderVersionCountsFromTheUpdate() {
    val album = tmp.newFolder("album")
    val bin = File(album, PhotoSyncLibrary.TRASH_DIR).apply { mkdirs() }
    File(bin, "${monday - 60 * day}-a.jpg").writeText("a")
    val lib = library(album)
    lib.scan(monday, true, steadyMs = minute)
    assertEquals(1, trashed(album).size)
    lib.scan(monday + 31 * day, true, steadyMs = 31 * day)
    assertTrue(trashed(album).isEmpty())
  }

  @Test fun aLostCountStartsAgain() {
    val album = tmp.newFolder("album")
    val name = "$monday-a.jpg"
    File(album, PhotoSyncLibrary.TRASH_DIR).apply { mkdirs() }.resolve(name).writeText("a")
    File(tmp.root, "state.json").writeText("""{"tombs":[],"known":[],"trash":{"$name":${400 * day}}}""")
    val lib = library(album)
    lib.scan(monday, true, steadyMs = minute)
    lib.scan(monday + 31 * day, true, steadyMs = 31 * day)
    assertTrue(trashed(album).isEmpty())
  }

  @Test fun aPortalThatIsNeverOnForLongEmptiesItsTrashToo() {
    val album = tmp.newFolder("album")
    photo(album, "a.jpg"); photo(album, "b.jpg")
    library(album).apply { scan(monday, true, steadyMs = 0L); trash(listOf(hash("a.jpg")), monday) }
    fun runs(range: IntRange) = range.forEach { run ->
      val lib = library(album) // on for two and a half hours, then off
      for (on in 2..152 step 30) lib.scan(monday + run * 180 * minute + on * minute, true, steadyMs = on * minute)
    }
    runs(1..300)
    assertEquals("not thirty days yet, by what was saved", 1, trashed(album).size)
    runs(301..400)
    assertTrue(trashed(album).isEmpty())
  }

  @Test fun aTimeLoweredByAClockThatIsBehindIsRenewedUntilTheClockIsRight() {
    val album = tmp.newFolder("album")
    photo(album, "again.jpg")
    val friday = monday + 4 * day
    val wednesday = monday + 2 * day // deleted elsewhere, added again on Friday
    fun seen(lib: PhotoSyncLibrary): Long = lib.index().entries.single().seen
    library(album).scan(friday, true, steadyMs = day)
    // Two power cuts without a network: the clock says Monday. Less time switched on is what tells a restart.
    library(album).apply { scan(monday, true, steadyMs = 5 * minute); assertEquals(monday, seen(this)) }
    library(album).apply { scan(monday + 60 * minute, true, steadyMs = 4 * minute); assertEquals(monday + 60 * minute, seen(this)) }
    val sunday = friday + 2 * day
    val lib = library(album)
    lib.scan(sunday, true, steadyMs = 3 * minute)
    assertTrue(taken(lib, listOf("again.jpg"), wednesday, sunday).isEmpty())
    val next = library(album)
    next.scan(sunday + day, true, steadyMs = 2 * minute)
    assertEquals("then it stays", sunday, seen(next))
    assertEquals("and a later deletion counts", listOf("again.jpg"), taken(next, listOf("again.jpg"), sunday + 60 * minute, sunday + day))
  }

  @Test fun theUsualSmallCorrectionChangesNoTime() {
    val album = tmp.newFolder("album")
    photo(album, "a.jpg")
    val lib = library(album)
    lib.scan(monday, true, steadyMs = day)
    lib.scan(monday + 2 * minute, true, steadyMs = day + minute)
    assertEquals(monday, lib.index().entries.single().seen)
  }

  @Test fun theClockIsSureOnceItIsSetAndTheWaitIsOver() {
    assertTrue(PhotoSyncClock.sure(monday, waiting = false))
    assertFalse(PhotoSyncClock.sure(monday, waiting = true))
    assertFalse(PhotoSyncClock.sure(SavedRows.CLOCK_SET_MS - 1, waiting = false))
  }
}
