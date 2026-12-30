/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** A shared album whose links were only signed anew keeps its slideshow; a changed one starts over. */
class AlbumPhotoIdentityTest {
  private fun token(photo: String): String = "AXv${photo}Q1w2E3r4T5y6U7i8O9p0aSdF"

  private fun icloud(photo: String, read: Int, host: String = "cvws"): String =
      "https://$host.icloud-content.com/S/${token(photo)}/IMG_1.JPG?o=x$read&e=${1_700_000_000 + read * 3600}&s=sig$read"

  private fun google(photo: String, size: String = "=w1920-h1920-no"): String =
      "https://lh3.googleusercontent.com/pw/${token(photo)}$size"

  private fun same(current: List<String>, fresh: List<String>, sameHeaders: Boolean = true): Map<String, String>? =
      (AlbumPhotoIdentity.change(current, fresh, sameHeaders) as? AlbumPhotoIdentity.Change.SamePhotos)?.links

  @Test fun aNewSignatureOrServerIsTheSamePhoto() {
    assertNotNull(AlbumPhotoIdentity.of(icloud("a", 1)))
    assertEquals(AlbumPhotoIdentity.of(icloud("a", 1)), AlbumPhotoIdentity.of(icloud("a", 2, host = "p42")))
    assertNotEquals(AlbumPhotoIdentity.of(icloud("a", 1)), AlbumPhotoIdentity.of(icloud("b", 1)))
    // CloudKit leaves a placeholder for the name, which isn't a valid URI.
    val cloudKit = "https://cvws.icloud-content.com/B/${token("a")}/\${f}?o=1&e=2"
    assertEquals(AlbumPhotoIdentity.of(cloudKit), AlbumPhotoIdentity.of(cloudKit.replace("e=2", "e=3")))
  }

  @Test fun twoSizesOfAGooglePhotoAreOnePhoto() {
    assertNotNull(AlbumPhotoIdentity.of(google("a")))
    assertEquals(AlbumPhotoIdentity.of(google("a")), AlbumPhotoIdentity.of(google("a", "=w800-h800-no")))
    assertNotEquals(AlbumPhotoIdentity.of(google("a")), AlbumPhotoIdentity.of(google("b")))
  }

  @Test fun anythingElseIsUnknown() {
    for (link in listOf("https://nas.test/photo/${token("a")}?sig=1", "http://cvws.icloud-content.com/S/${token("a")}/a.jpg",
        "https://cvws.icloud-content.com/S/short/a.jpg?e=1", "https://cvws.icloud-content.com", "file:///a.jpg", "",
        "https://fake-icloud-content.com/S/${token("a")}/a.jpg"))
      assertNull(link, AlbumPhotoIdentity.of(link))
  }

  @Test fun newLinksForTheSamePhotosAreHandedOnInAnyOrder() {
    val links = same(listOf(icloud("a", 1), icloud("b", 1)), listOf(icloud("b", 2), icloud("a", 2)))
    assertEquals(mapOf(icloud("a", 1) to icloud("a", 2), icloud("b", 1) to icloud("b", 2)), links)
    assertEquals("the first links again", mapOf(icloud("a", 1) to icloud("a", 1)), same(listOf(icloud("a", 1)), listOf(icloud("a", 1))))
  }

  @Test fun aPhotoAddedOrGoneOrNewHeadersStartOver() {
    val album = listOf(icloud("a", 1), icloud("b", 1))
    val other = AlbumPhotoIdentity.Change.OtherPhotos
    assertEquals(other, AlbumPhotoIdentity.change(album, listOf(icloud("a", 2), icloud("b", 2), icloud("c", 2)), true))
    assertEquals(other, AlbumPhotoIdentity.change(album, listOf(icloud("a", 2)), true))
    assertEquals(other, AlbumPhotoIdentity.change(album, listOf(icloud("a", 2), icloud("c", 2)), true))
    assertEquals(other, AlbumPhotoIdentity.change(album, album, sameHeaders = false))
    assertEquals(AlbumPhotoIdentity.Change.Unread, AlbumPhotoIdentity.change(album, emptyList(), false))
  }

  @Test fun anUnknownProviderAndADoubtfulPairBehaveAsBefore() {
    val old = "https://nas.test/1?sig=1"
    assertNull(same(listOf(old), listOf("https://nas.test/1?sig=2")))
    assertEquals(mapOf(old to old), same(listOf(old), listOf(old)))
    // Two links with one identity could be two photos: not guessed.
    val pair = listOf(icloud("a", 1), icloud("a", 5))
    assertNull(same(pair, listOf(icloud("a", 2), icloud("a", 6))))
    assertNull(same(listOf(icloud("a", 1)), pair))
  }

  /** The engine's download cache with a server that only honours the links of the last read. */
  @Test fun theShowGoesOnWithTheNewestLinksWhenTheOldOnesExpired() {
    val root = Files.createTempDirectory("album-links").toFile()
    val photos = listOf("a", "b", "c")
    val names = photos.map { icloud(it, 0) }
    val links = AlbumLinks()
    var read = 0
    val asked = ArrayList<String>()
    val jobs = ArrayList<(() -> Boolean) -> Unit>()
    val owner = Mockito.mock(EngineDerivativeWork.Owner::class.java) { call ->
      if (call.method.name == "submit") { jobs.add(call.getArgument(1)); true } else Mockito.RETURNS_DEFAULTS.answer(call)
    }
    val cache = EngineRemoteImageCache(File(root, "sources"),
        download = { url, target, _ ->
          val link = links.newest(url)
          asked += link
          (link in photos.map { icloud(it, read) }).also { if (it) { target.writeBytes(ByteArray(64)); links.downloaded(64) } }
        },
        prepare = { source, edge, _, _ -> File(root, "${source.name}-$edge.jpg").apply { writeBytes(byteArrayOf(7)) } },
        owner = owner, cleanup = { it() }, encodedLimit = 128, sourceBudgetBytes = 128)
    fun load(name: String, edge: Int): File? = cache.request(name, edge).also { if (jobs.isNotEmpty()) jobs.removeAt(0).invoke { true } }.get()
    try {
      for (name in names) assertNotNull(load(name, 600))
      assertEquals(3, asked.size)
      for (hour in 1..6) {
        read = hour
        val change = same(names, photos.map { icloud(it, hour) })!!
        assertEquals(3, links.renew(change))
        for (name in names) assertNotNull("hour $hour", load(name, 600))
      }
      assertEquals("nothing was downloaded again in six hours", 3, asked.size)
      // The first photo's download made room for the others; another size needs it again, with the link of now.
      assertNotNull(load(names[0], 2400))
      assertEquals(icloud("a", 6), asked.last())
      assertTrue(links.takeTraffic().startsWith("4 photos"))
      assertTrue(links.takeTraffic().startsWith("0 photos"))
    } finally { cache.close(); root.deleteRecursively() }
  }

  private fun engine(mode: String, block: (PhotoFrameGoldenRig) -> Unit) {
    val rig = PhotoFrameGoldenRig(mapOf("mode" to mode, "source" to ScreensaverConfig.SOURCE_URL,
        "album_url" to "https://share.test/album", "album_refresh_min" to 60))
    try {
      rig.create(); rig.buildQuietly(); rig.start()
      rig.discover(RemoteAlbum.Album("Trip", listOf(icloud("a", 0), icloud("b", 0))))
      rig.advance(0)
      block(rig)
    } finally { rig.close() }
  }

  /** An hour passes and the album is read again; weather and photo work stay queued. */
  private fun PhotoFrameGoldenRig.nextRead(vararg photos: String) {
    album = RemoteAlbum.Album("Trip", photos.toList())
    advance(60 * 60_000L)
    workers.keys.filter { it != "io" && it != "meta" }.forEach { drain(it) }
    advance(0)
  }

  @Test fun theRunningEngineIsOnlyRestartedForOtherPhotos() = engine("polaroid") { rig ->
    assertEquals(1, rig.preparations.size)
    for (hour in 1..6) rig.nextRead(icloud("b", hour), icloud("a", hour))
    assertEquals("six reads with new links", 1, rig.preparations.size)
    assertEquals(6, rig.out.count { it.contains("2 new links; engine goes on") })
    rig.nextRead(icloud("a", 7), icloud("b", 7), icloud("c", 7))
    assertEquals("a photo joined", 2, rig.preparations.size)
    rig.nextRead(icloud("a", 8), icloud("b", 8), icloud("c", 8))
    assertEquals("the new engine is spared too", 2, rig.preparations.size)
    rig.nextRead(icloud("a", 9))
    assertEquals("photos went", 3, rig.preparations.size)
    assertTrue("no links in the log", rig.out.none { it.contains("log ") && it.contains("icloud-content") })
  }
}
