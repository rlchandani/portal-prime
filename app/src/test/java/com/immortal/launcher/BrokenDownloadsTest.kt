/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.util.Log
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito

/** What a power cut leaves of a download, in real folders. */
class BrokenDownloadsTest {
  @get:Rule val temp = TemporaryFolder()
  private val hour = 60 * 60_000L
  private val now = System.currentTimeMillis()
  private val part = ".immortal-upload-123.part"
  private val context: Context = Mockito.mock(Context::class.java)
  private val installer: PackageInstaller = Mockito.mock(PackageInstaller::class.java)
  private var fileVersion: Long? = 251
  private var installed = 251L
  private var filePackage = "com.immortal.launcher"
  private lateinit var files: File
  private lateinit var cache: File
  private lateinit var ota: File

  @Before fun folders() {
    files = temp.newFolder("files")
    cache = temp.newFolder("cache")
    ota = File(files, "ota").apply { mkdirs() }
    Mockito.`when`(context.filesDir).thenReturn(files)
    Mockito.`when`(context.cacheDir).thenReturn(cache)
    Mockito.`when`(context.packageName).thenReturn("com.immortal.launcher")
    val packages = Mockito.mock(PackageManager::class.java)
    Mockito.`when`(context.packageManager).thenReturn(packages)
    Mockito.`when`(packages.packageInstaller).thenReturn(installer)
    Mockito.`when`(installer.mySessions).thenReturn(emptyList())
  }

  private fun File.put(name: String, agoMs: Long): File = File(this, name).apply {
    parentFile!!.mkdirs()
    writeText("12345")
    check(setLastModified(now - agoMs))
  }

  private fun clear() {
    Mockito.mockStatic(Log::class.java).use {
      BrokenDownloads.clear(context, { fileVersion?.let { OtaArchiveFacts(filePackage, it, emptyList()) } }, { installed })
    }
  }
  private fun left(folder: File) = folder.list()!!.sorted()

  @Test fun brokenDownloadsOlderThanADayGo() {
    ota.put(part, 25 * hour)
    cache.put(part, 25 * hour)
    cache.put("com.example.app.apk", 25 * hour)
    cache.put("incoming-1.apk", 25 * hour)
    clear()
    assertTrue(left(ota).isEmpty())
    assertTrue(left(cache).isEmpty())
  }

  @Test fun whatMayStillBeRunningStays() {
    for (folder in listOf(ota, cache)) {
      folder.put(part, 23 * hour)
      folder.put(".immortal-upload-ahead.part", -400 * 24 * hour)
    }
    cache.put("com.example.app.apk", hour)
    clear()
    assertEquals(2, left(ota).size)
    assertEquals(3, left(cache).size)
  }

  @Test fun otherNamesAndPlacesStay() {
    val old = 90 * 24 * hour
    val kept = listOf(ota.put("other.apk", old), ota.put("notes.part", old), ota.put(".immortal-upload-1.tmp", old),
        cache.put("home_photo_copy", old), cache.put("store_icons/$part", old), cache.put("list.apk.json", old),
        files.put(part, old), files.put("photos/$part", old), files.put("app.apk", old))
    File(cache, "folder.apk").mkdirs()
    File(cache, "folder.apk").setLastModified(now - old)
    clear()
    assertTrue(kept.all { it.exists() })
    assertTrue(File(cache, "folder.apk").isDirectory)
  }

  @Test fun theInstalledUpdateGoesAfterADay() {
    for (version in listOf(251L, 252L)) {
      installed = version
      ota.put("hearthpane.apk", 23 * hour)
      clear()
      assertEquals(listOf("hearthpane.apk"), left(ota))
      ota.put("hearthpane.apk", 25 * hour)
      clear()
      assertTrue(left(ota).isEmpty())
    }
  }

  @Test fun anUpdateThatIsNotInstalledOrNotKnownStays() {
    ota.put("hearthpane.apk", 25 * hour)
    installed = 250
    clear()
    installed = 0
    clear()
    installed = 251
    fileVersion = null
    clear()
    fileVersion = 251
    filePackage = "com.example.other"
    clear()
    assertEquals(listOf("hearthpane.apk"), left(ota))
  }

  @Test fun itStaysWhileAnUpdateRunsOrWaitsForItsConfirmation() {
    ota.put("hearthpane.apk", 25 * hour)
    ota.put(part, 25 * hour)
    OtaUpdater.whileIdle(context) { clear() } // as a run does, it keeps every other one out
    assertEquals("only the broken one went", listOf("hearthpane.apk"), left(ota))
    Mockito.`when`(installer.mySessions).thenReturn(listOf(Mockito.mock(PackageInstaller.SessionInfo::class.java)))
    clear()
    Mockito.`when`(installer.mySessions).thenThrow(SecurityException())
    clear()
    assertEquals("not known", listOf("hearthpane.apk"), left(ota))
    Mockito.doReturn(emptyList<PackageInstaller.SessionInfo>()).`when`(installer).mySessions
    clear()
    assertTrue(left(ota).isEmpty())
  }

  @Test fun aLinkIsNotFollowed() {
    val photo = files.put("photo.jpg", 90 * 24 * hour)
    Files.createSymbolicLink(File(cache, part).toPath(), photo.toPath())
    clear()
    assertTrue(photo.exists())
    assertEquals(listOf(part), left(cache))
  }

  @Test fun missingFoldersAreNoFault() {
    ota.delete(); cache.delete()
    clear()
    assertEquals(BrokenDownloads.Cleared(0, 0L), BrokenDownloads.clear(ota, now) { true })
  }

  @Test fun itCountsWhatItCleared() {
    ota.put(part, 25 * hour)
    ota.put(".immortal-upload-9.part", 26 * hour)
    assertEquals(BrokenDownloads.Cleared(2, 10L), BrokenDownloads.clear(ota, now) { BrokenDownloads.isPart(it.name) })
  }

  /** The names the real writer uses. */
  @Test fun theWritersOwnUnfinishedFileIsRecognized() {
    var unfinished = emptyList<String>()
    FleetUploadWriter.write(File(ota, "hearthpane.apk")) { out -> unfinished = left(ota); out.write(1); 1L }
    assertTrue(BrokenDownloads.isPart(unfinished.single()))
    assertEquals(listOf("hearthpane.apk"), left(ota))
  }
}
