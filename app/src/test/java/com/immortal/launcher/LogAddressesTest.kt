/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** No password or key of an address leaves in the log export; what a fault is looked for with stays. */
class LogAddressesTest {
  private fun assertHidden(line: String, vararg parts: String) {
    val shown = LogAddresses.redact(line)
    for (part in parts) assertFalse("$part in: $shown", part in shown)
  }

  /** The two lines Android 10 writes each time a saved camera is opened, and the one when opening fails. */
  @Test fun whatAndroidLogsOfACameraNamesItsHostOnly() {
    val log = """
        W/MediaPlayer( 812): Couldn't open rtsp://door.example:554/...
        W/MediaPlayer( 812): java.io.FileNotFoundException: No content provider: rtsp://user:secret@door.example:554/live?token=abc
        W/MediaPlayer( 812): 	at android.content.ContentResolver.openTypedAssetFileDescriptor(ContentResolver.java:1673)
        W/VideoView( 812): Unable to open content: rtsp://user:secret@door.example:554/live
    """.trimIndent()
    assertEquals("""
        W/MediaPlayer( 812): Couldn't open rtsp://door.example/…
        W/MediaPlayer( 812): java.io.FileNotFoundException: No content provider: rtsp://door.example/…
        W/MediaPlayer( 812): 	at android.content.ContentResolver.openTypedAssetFileDescriptor(ContentResolver.java:1673)
        W/VideoView( 812): Unable to open content: rtsp://door.example/…
    """.trimIndent(), LogAddresses.redact(log))
  }

  @Test fun noSignInACamerasPasswordShowsTheRestOfIt() {
    for (sign in listOf("@", ":", "/", "?", "#", "\\", " ", "\"", "'", "<", ">", ")", ",", "%"))
      assertHidden("open rtsp://user:QX${sign}ZW@door.example/live failed", "user", "QX", "ZW", "live")
    assertHidden("open RTSPS://user:QXZW@door.example/live", "user", "QXZW")
    assertHidden("open rtsp://user:QXZW", "user", "QXZW") // cut off at the export's limit
    assertHidden("""{"url":"rtsp:\/\/user:QXZW@door.example\/live"}""", "user", "QXZW")
  }

  @Test fun aWebAddressKeepsHostAndPath() {
    for ((line, shown) in listOf(
        "GET https://door.example/api/list 200" to "GET https://door.example/api/list 200",
        "GET http://192.0.2.7:8123/api/x 200" to "GET http://192.0.2.7:8123/api/x 200",
        "GET http://[2001:db8::7]:8123/api 200" to "GET http://[2001:db8::7]:8123/api 200",
        "GET https://user:secret@door.example/api 200" to "GET https://…@door.example/api 200",
        "GET https://key123@door.example/api 200" to "GET https://…@door.example/api 200",
        "GET https://door.example/api?token=abc&n=1 200" to "GET https://door.example/api?… 200",
        "GET https://door.example/api?user=a@b&token=abc 200" to "GET https://door.example/api?… 200",
        "GET https://door.example/api#key=abc 200" to "GET https://door.example/api#… 200",
        "GET https://door.example/@name/list 200" to "GET https://door.example/@name/list 200",
        "wss://user:secret@door.example/ws?token=abc" to "wss://…@door.example/ws?…",
        """{"url":"https:\/\/user:secret@door.example\/a?b=abc","n":1}""" to """{"url":"https:\/\/…@door.example\/a?…","n":1}""",
    )) assertEquals(line, shown, LogAddresses.redact(line))
    assertHidden("GET http://user:QX/ZW@door.example/api", "user", "QX", "ZW")
    assertHidden("GET http://user:QX?ZW@door.example/api", "user", "QX", "ZW")
    assertHidden("GET http://user:QXZW", "user", "QXZW")
  }

  @Test fun severalAddressesInOneLineAreAllHidden() {
    assertHidden("a https://u1:p1@one.example/x?k=v1 b https://u2:p2@two.example/y?k=v2", "u1", "p1", "v1", "u2", "p2", "v2")
    assertHidden("a rtsp://u1:p1@one.example/x b rtsp://u2:p2@two.example/y", "u1", "p1", "u2", "p2")
    assertHidden("a http://u1:p1@one.example b rtsp://u2:p2@two.example", "u1", "p1", "u2", "p2")
  }

  @Test fun aLogWithoutAddressesIsAsBefore() {
    val log = "12-30 02:00:00.000  I/Tag: mail a@b.example at 12:30? #1\nerror: denied"
    assertEquals(log, LogAddresses.redact(log))
    assertSame("", LogAddresses.redact(""))
    assertTrue(LogAddresses.redact("next line\nrtsp://user:secret@door.example\nlast line").endsWith("\nlast line"))
  }
}
