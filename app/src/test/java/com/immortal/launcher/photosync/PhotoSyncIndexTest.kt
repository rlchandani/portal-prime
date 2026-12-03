package com.immortal.launcher.photosync

import com.immortal.launcher.photosync.PhotoSyncIndex.Entry
import com.immortal.launcher.photosync.PhotoSyncIndex.Index
import com.immortal.launcher.photosync.PhotoSyncIndex.Tombstone
import org.junit.Assert.*
import org.junit.Test

class PhotoSyncIndexTest {
  private fun h(c: Char) = c.toString().repeat(64)
  private val a = h('a'); private val b = h('b'); private val c = h('c')
  // Close to the fixture timestamps, so only the deliberately old tombstones are past the lifetime.
  private val now = 100_000L
  private fun entry(hash: String, seen: Long = 1_000L, name: String = "p-${hash[0]}.jpg") = Entry(hash, name, 1234, seen)

  @Test fun fetchesWhatThePeerHoldsAndWeDoNot() {
    val mine = Index(listOf(entry(a)), emptyList())
    val theirs = Index(listOf(entry(a), entry(b), entry(c)), emptyList())
    assertEquals(listOf(b, c), PhotoSyncIndex.toFetch(mine, theirs, "me", now).map { it.hash })
  }

  @Test fun neverRefetchesWhatThisPortalDeletedEvenWhenTheDeletionIsNotShared() {
    val mine = Index(emptyList(), listOf(Tombstone(b, at = 5_000, by = "me", shared = false)))
    val theirs = Index(listOf(entry(b, seen = 1_000)), emptyList())
    assertTrue(PhotoSyncIndex.toFetch(mine, theirs, "me", now).isEmpty())
  }

  @Test fun anUnsharedDeletionElsewhereDoesNotStopUsFetching() {
    val mine = Index(emptyList(), emptyList())
    val theirs = Index(listOf(entry(b, seen = 1_000)), listOf(Tombstone(b, at = 5_000, by = "other", shared = false)))
    assertEquals(listOf(b), PhotoSyncIndex.toFetch(mine, theirs, "me", now).map { it.hash })
  }

  @Test fun aSharedDeletionStopsFetchingButAPhotoReAddedAfterItIsFetched() {
    val tomb = Tombstone(b, at = 5_000, by = "other", shared = true)
    val stale = Index(listOf(entry(b, seen = 1_000)), listOf(tomb))
    assertTrue(PhotoSyncIndex.toFetch(Index(emptyList(), emptyList()), stale, "me", now).isEmpty())
    val readded = Index(listOf(entry(b, seen = 9_000)), listOf(tomb))
    assertEquals(listOf(b), PhotoSyncIndex.toFetch(Index(emptyList(), emptyList()), readded, "me", now).map { it.hash })
  }

  @Test fun sharedDeletionsTrashOnlyOlderCopiesAndOnlyWhenDeletesAreOn() {
    val mine = Index(listOf(entry(a, seen = 1_000), entry(b, seen = 9_000)), emptyList())
    val tombs = listOf(Tombstone(a, 5_000, "other", true), Tombstone(b, 5_000, "other", true))
    assertEquals(listOf(a), PhotoSyncIndex.toTrash(mine, tombs, "me", deletesOn = true, nowMs = now).map { it.hash })
    assertTrue(PhotoSyncIndex.toTrash(mine, tombs, "me", deletesOn = false, nowMs = now).isEmpty())
  }

  @Test fun unsharedOwnOrExpiredDeletionsNeverTrashAnything() {
    val mine = Index(listOf(entry(a, seen = 1_000)), emptyList())
    assertTrue(PhotoSyncIndex.toTrash(mine, listOf(Tombstone(a, 5_000, "other", false)), "me", true, now).isEmpty())
    assertTrue(PhotoSyncIndex.toTrash(mine, listOf(Tombstone(a, 5_000, "me", true)), "me", true, now).isEmpty())
    val expired = Tombstone(a, now - PhotoSyncIndex.TOMBSTONE_TTL_MS - 1, "other", true)
    assertTrue(PhotoSyncIndex.toTrash(mine, listOf(expired), "me", true, now).isEmpty())
  }

  @Test fun mergeKeepsOursAndOthersSharedNewestPerSenderDropsExpiredAndSuperseded() {
    val mine = Index(listOf(entry(c, seen = 9_000)), listOf(Tombstone(a, 4_000, "me", false)))
    val received = listOf(
        Tombstone(b, 3_000, "x", true), Tombstone(b, 6_000, "x", true), // newest per (hash, by) wins
        Tombstone(a, 7_000, "y", false),                                // unshared from others: dropped
        Tombstone(c, 5_000, "z", true),                                 // c re-added here at 9 000: dropped
        Tombstone(h('d'), now - PhotoSyncIndex.TOMBSTONE_TTL_MS - 1, "x", true)) // expired: dropped
    val merged = PhotoSyncIndex.mergeTombstones(mine, received, now)
    assertEquals(setOf(Tombstone(a, 4_000, "me", false), Tombstone(b, 6_000, "x", true)), merged.toSet())
  }

  @Test fun digestIgnoresFirstSeenTimesAndUnsharedDeletions() {
    val one = Index(listOf(entry(a, seen = 1), entry(b, seen = 2)), listOf(Tombstone(c, 1, "me", false)))
    val two = Index(listOf(entry(b, seen = 99), entry(a, seen = 50)), emptyList())
    assertEquals(PhotoSyncIndex.digest(one), PhotoSyncIndex.digest(two))
    val shared = two.copy(tombstones = listOf(Tombstone(c, 1, "me", true)))
    assertNotEquals(PhotoSyncIndex.digest(two), PhotoSyncIndex.digest(shared))
    assertTrue(Regex("^[0-9a-f]{12}$").matches(PhotoSyncIndex.digest(one)))
  }

  @Test fun aClashingNameGetsTheFirstFreeNumberedName() {
    val taken = setOf("beach.jpg", "beach (2).jpg")
    assertEquals("cat.jpg", PhotoSyncIndex.freeName("cat.jpg", taken::contains))
    assertEquals("beach (3).jpg", PhotoSyncIndex.freeName("beach.jpg", taken::contains))
    assertNull(PhotoSyncIndex.freeName("x.jpg", { true }, maxTries = 5))
  }

  @Test fun codecRoundTripsAndRejectsAnyBadRecord() {
    val index = Index(listOf(entry(a, seen = 7)), listOf(Tombstone(b, 9, "portal-1", true)))
    assertEquals(index, PhotoSyncIndex.decode(PhotoSyncIndex.encode(index)))
    val bad = listOf(
        """{"e":[["nothex","a.jpg",1,1]],"x":[]}""",
        """{"e":[["$a","../evil.jpg",1,1]],"x":[]}""",
        """{"e":[["$a","a.exe",1,1]],"x":[]}""",
        """{"e":[["$a","a.jpg",0,1]],"x":[]}""",
        """{"e":[["$a","a.jpg",${21L * 1024 * 1024},1]],"x":[]}""",
        """{"e":[],"x":[["$a",1,"bad id!",1]]}""",
        """{"e":[],"x":[["$a",1,"ok",2]]}""",
        """{"e":[]}""")
    bad.forEach { assertNull(it, PhotoSyncIndex.decode(org.json.JSONObject(it))) }
    assertNull(PhotoSyncIndex.decode(null))
  }
}
