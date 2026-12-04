package com.immortal.launcher.photosync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoSyncStatusTextTest {
  private val peer = PhotoSync.Peer("p1", "192.168.4.90", 8723, "Living Area", 0)
  private val on = PhotoSync.Status(enabled = true, photos = 19, peers = listOf(peer))

  @Test fun headlineSaysWhatIsHappeningInPriorityOrder() {
    assertEquals("Off", PhotoSyncStatusText.headline(PhotoSync.Status()))
    assertEquals("In sync", PhotoSyncStatusText.headline(on))
    assertEquals("Looking for your other Portals", PhotoSyncStatusText.headline(on.copy(peers = emptyList())))
    assertEquals("Trying again", PhotoSyncStatusText.headline(on.copy(lastError = "x")))
    assertEquals("Copying 3 photos…", PhotoSyncStatusText.headline(on.copy(pending = 3, lastError = "x")))
    assertEquals("Copying 1 photo…", PhotoSyncStatusText.headline(on.copy(pending = 1)))
  }

  @Test fun agoReadsNaturallyAndNotYetBeforeTheFirstCheck() {
    val now = 1_000_000_000L
    assertEquals("Not yet", PhotoSyncStatusText.ago(0, now))
    assertEquals("just now", PhotoSyncStatusText.ago(now - 30_000, now))
    assertEquals("4 min ago", PhotoSyncStatusText.ago(now - 4 * 60_000, now))
    assertEquals("2 h ago", PhotoSyncStatusText.ago(now - 2 * 3_600_000, now))
    assertEquals("3 d ago", PhotoSyncStatusText.ago(now - 3 * 86_400_000L, now))
    assertEquals("just now", PhotoSyncStatusText.ago(now + 5_000, now))
  }

  @Test fun footerAlwaysExplainsTheScheduleAndAddsActivityAndProblems() {
    assertEquals(PhotoSyncStatusText.SCHEDULE, PhotoSyncStatusText.footer(on))
    val busy = PhotoSyncStatusText.footer(on.copy(received = 11, trashed = 1, lastError = "fetch timed out"))
    assertTrue(busy.startsWith(PhotoSyncStatusText.SCHEDULE))
    assertTrue(busy.contains("11 photos copied here, 1 moved to the trash."))
    assertTrue(busy.contains("Last problem: fetch timed out. It retries on its own."))
    assertEquals("19 photos", PhotoSyncStatusText.photos(on))
    assertEquals("1 photo", PhotoSyncStatusText.photos(on.copy(photos = 1)))
  }
}
