/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.Lifecycle
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** A camera's address may have a password or a key in it: neither is on the screen or in a log unless asked for. */
class CameraAddressTest {
  private fun dots(count: Int): String = "•".repeat(count)

  @Test fun theListNamesOnlyTheHost() {
    for ((address, host) in listOf(
        "rtsp://user:secret@door.example:554/live?token=abc#part" to "door.example",
        "rtsp://user@door.example/live" to "door.example",
        "rtsp://door.example" to "door.example",
        "  RTSP://door.example:8554/live " to "door.example",
        "rtsp://user:se@cret@door.example/live" to "door.example",
        "rtsp://user:se:cret@192.0.2.7:554/live" to "192.0.2.7",
        "rtsp://user:secret@[2001:db8::7]:554/live" to "[2001:db8::7]",
        "rtsp://door-cam_2/live" to "door-cam_2",
        "rtsp://door.example?user=me&password=secret" to "door.example",
    )) assertEquals(address, host, CameraAddress.host(address))
  }

  /** Anything that could be read in two ways may have the password where the host should be. */
  @Test fun anAddressThatIsNotClearNamesNothing() {
    for (address in listOf("", "rtsp://", "secret", "user:secret@door.example", "rtsp:/user:secret@door.example",
        "rtsp://user:secret", "rtsp://user:secret/live", "rtsp://user:secret@", "rtsp://:secret@/live",
        "rtsp://user:12/secret@door.example/live", "rtsp://user:p@ss/secret@door.example/live",
        "rtsp://user:12?secret@door.example", "rtsp://user:12#secret@door.example",
        "rtsp://user:12\\secret@door.example", "rtsp://user:%73ecret/live", "rtsp://user:secret@door example/live"))
      assertEquals(address, CameraAddress.UNCLEAR, CameraAddress.host(address))
  }

  @Test fun theFieldHasDotsForThePasswordAndTheKeyOnly() {
    for ((address, shown) in listOf(
        "rtsp://" to "rtsp://",
        "rtsp://door.example:554/live" to "rtsp://door.example:554/live",
        "rtsp://192.0.2.7:554" to "rtsp://192.0.2.7:554",
        "rtsp://[2001:db8::7]:554/live" to "rtsp://[2001:db8::7]:554/live",
        "rtsp://door:554/live" to "rtsp://door:554/live",
        "rtsp://user:secret@door.example/live" to "rtsp://user:${dots(6)}@door.example/live",
        "rtsp://user:s@c/et@door.example/live" to "rtsp://user:${dots(6)}@door.example/live",
        "rtsp://user:12/3@door.example/live" to "rtsp://user:${dots(4)}@door.example/live",
        "rtsp://key123@door.example/live" to "rtsp://${dots(6)}@door.example/live",
        "rtsp://door.example/live?token=abc" to "rtsp://door.example/live?${dots(9)}",
        "rtsp://door.example/live?user=a@b" to "rtsp://door.example/live?${dots(8)}",
        "user:secret@door.example" to "user:${dots(6)}@door.example",
        "rtsp://door.example/user=me_password=secret" to "rtsp://door.example/user=${dots(18)}",
        "rtsp://door.example:554/user=me_password=p@ss?x" to "rtsp://door.example:554/user=${dots(18)}",
        "rtsp://me@mail.example:secret@door.example/live" to "rtsp://me@mail.example:${dots(6)}@door.example/live",
        "rtsp://user:secret@door.example:554/live" to "rtsp://user:${dots(6)}@door.example:554/live",
        "rtsp://user:secret@[2001:db8::7]:554/live" to "rtsp://user:${dots(6)}@[2001:db8::7]:554/live",
    )) assertEquals(address, shown, CameraAddress.dotted(address))
  }

  /** Before the "@" is typed, nothing says yet that it is a password. */
  @Test fun thePasswordHasDotsFromItsFirstLetterOn() {
    val address = "rtsp://user:12secret@door.example/live?token=abc"
    val start = "rtsp://user:".length
    for (typed in start + 1..address.length) {
      val shown = CameraAddress.dotted(address.take(typed))
      assertEquals(typed, shown.length)
      assertEquals(shown, dots(minOf(typed - start, 8)), shown.substring(start, minOf(typed, start + 8)))
      assertFalse(shown, "a" in shown.substringAfter('?', ""))
    }
  }

  /** The "@" of the user's own address is not the one before the host. */
  @Test fun anEmailAsUserHidesThePasswordWhileItIsTyped() {
    val address = "rtsp://me@mail.example:secret@door.example"
    val start = address.indexOf(":secret") + 1
    for (typed in start + 1..address.length) {
      val shown = CameraAddress.dotted(address.take(typed))
      assertEquals(shown, dots(minOf(typed - start, 6)), shown.substring(start, minOf(typed, start + 6)))
    }
  }

  /** "john.doe:1234" looks like a host with its port until the "@" is there. */
  @Test fun aNumberAsPasswordHasDotsWhileItIsTyped() {
    for (user in listOf("john.doe", "me@mail.example")) {
      val address = "rtsp://$user:1234@door.example:554/live"
      val start = "rtsp://$user:".length
      for (typed in start + 1..address.length) {
        val shown = CameraAddress.dotted(address.take(typed))
        assertEquals(shown, dots(minOf(typed - start, 4)), shown.substring(start, minOf(typed, start + 4)))
      }
      assertEquals("rtsp://$user:${dots(4)}@door.example:554/live", CameraAddress.dotted(address))
    }
    assertEquals("rtsp://john.doe:${dots(18)}", CameraAddress.dotted("rtsp://john.doe:12?34@door.example"))
  }

  @Test fun aPortIsReadableOnceItIsClearlyOne() {
    assertEquals("rtsp://door.example:${dots(3)}", CameraAddress.dotted("rtsp://door.example:554"))
    for (address in listOf("rtsp://door.example:554/", "rtsp://192.0.2.7:554", "rtsp://[2001:db8::7]:554",
        "rtsp://user:@door.example:554", "rtsp://door.example:"))
      assertEquals(address, CameraAddress.dotted(address))
  }

  @Test fun camerasThatLookTheSameAreCounted() {
    fun camera(id: Long, name: String, path: String): CameraConfig.Camera =
        CameraConfig.Camera(id, name, "rtsp://user:secret@$path")
    assertEquals(mapOf(1L to "Camera 1", 2L to "Camera 2", 3L to "Camera 3", 4L to "Door"), CameraAddress.labels(listOf(
        camera(1, "Camera", "recorder.example/1"), camera(2, "Camera", "recorder.example/2"),
        camera(3, "Camera", "other.example/1"), camera(4, "Door", "recorder.example/3"))))
    assertEquals("a name somebody gave is not used twice", mapOf(1L to "Camera 2", 2L to "Camera 1", 3L to "Camera 3"),
        CameraAddress.labels(listOf(camera(1, "Camera", "recorder.example/1"), camera(2, "Camera 1", "recorder.example/2"),
            camera(3, "Camera", "recorder.example/3"))))
    assertEquals(emptyMap<Long, String>(), CameraAddress.labels(emptyList()))
  }

  /** Copy and Cut need a selection; there is none while there are dots. */
  @Test fun nothingCanBeSelectedWhileThereAreDots() {
    val password = CameraPasswordShown()
    val selected = TextFieldValue("rtsp://user:secret@door.example", TextRange(3, 12))
    assertEquals(selected.copy(selection = TextRange(12)), password.guard(selected))
    password.toggle()
    assertEquals(selected, password.guard(selected))
    password.hide()
    assertTrue(password.guard(selected).selection.collapsed)
  }

  /** Whatever stands in the password, no later letter of it is readable. */
  @Test fun noSignInThePasswordEndsTheDots() {
    for (sign in listOf("@", ":", "/", "?", "#", "\\", ".", "[", "]", " ", "%", "\n")) {
      val shown = CameraAddress.dotted("rtsp://user:QX${sign}ZW@door.example/live")
      assertFalse("$sign: $shown", shown.any { it in "QXZW" })
      val host = CameraAddress.host("rtsp://user:QX${sign}ZW@door.example/live")
      assertFalse("$sign: $host", host.any { it in "QXZW" } || "user" in host)
    }
  }

  @Test fun theCursorStaysWhereItIsTyped() {
    val typed = AnnotatedString("rtsp://user:secret@door.example")
    val shown = CameraAddressDots.filter(typed)
    assertEquals(CameraAddress.dotted(typed.text), shown.text.text)
    assertSame(OffsetMapping.Identity, shown.offsetMapping)
  }

  @Test fun onlyAnAddressWithSomethingHiddenCanBeShown() {
    assertTrue(CameraAddress.hasSecret("rtsp://user:secret@door.example"))
    assertTrue(CameraAddress.hasSecret("rtsp://door.example/live?token=abc"))
    assertFalse(CameraAddress.hasSecret("rtsp://"))
    assertFalse(CameraAddress.hasSecret("rtsp://user:@door.example"))
    assertFalse(CameraAddress.hasSecret("rtsp://door.example:554/live"))
  }

  @Test fun leavingThePageHidesThePasswordAgain() {
    val password = CameraPasswordShown()
    assertFalse(password.shown)
    password.toggle()
    password.onEvent(Lifecycle.Event.ON_RESUME)
    assertTrue(password.shown)
    password.onEvent(Lifecycle.Event.ON_PAUSE)
    assertFalse(password.shown)
    password.onEvent(Lifecycle.Event.ON_RESUME)
    assertFalse("coming back shows nothing", password.shown)
    password.toggle()
    password.hide()
    assertFalse(password.shown)
  }

  @Test fun aCameraInALogOrAnErrorHasNoAddress() {
    val camera = CameraConfig.Camera(42L, "Entry", "rtsp://user:secret@door.example/live?token=abc")
    for (text in listOf(camera.toString(), listOf(camera).toString(), IllegalStateException("bad: $camera").message!!)) {
      assertTrue(text, "42" in text)
      for (part in listOf("user", "secret", "door", "abc", "Entry")) assertFalse(text, part in text)
    }
    assertEquals("what is played stays whole", "rtsp://user:secret@door.example/live?token=abc", camera.url)
  }

  @Test fun theErrorAtTheFieldDoesNotRepeatTheAddress() {
    val error = toolsCameraAddressError("http://user:secret@door.example/live?token=abc")!!
    for (part in listOf("user:", "secret", "door.example", "abc")) assertFalse(error, part in error)
  }

  private fun typedDraft(): ToolsCameraDraft = ToolsCameraDraft().apply {
    openAdd()
    name = "Entry"
    url = "rtsp://user:secret@door.example"
  }

  private fun assertCleared(why: String, draft: ToolsCameraDraft) {
    assertEquals(why, listOf(false, "", "rtsp://"), listOf(draft.adding, draft.name, draft.url))
  }

  /** The address is often copied from another app. */
  @Test fun theFormStaysAsTypedWhileAnotherAppIsInFront() {
    val draft = typedDraft()
    var active by mutableStateOf(true)
    HomeComposition().run({
      CompositionLocalProvider(LocalApprovedLauncherPageActive provides active) {
        WhenToolIsLeft({ true }, draft::dismissAdd)
      }
    }) { settle ->
      for (inFront in listOf(true, false, true)) {
        active = inFront
        settle()
        assertEquals(listOf(true, "Entry", "rtsp://user:secret@door.example"), listOf(draft.adding, draft.name, draft.url))
      }
    }
    assertEquals("also when Android builds the page again", "Entry", draft.name)
  }

  @Test fun theFormIsClearedWhenTheToolIsLeftOrTheSheetClosed() {
    val draft = typedDraft()
    var chosen by mutableStateOf(true)
    HomeComposition().run({
      CompositionLocalProvider(LocalLauncherPageChosen provides chosen) { WhenToolIsLeft({ false }, draft::dismissAdd) }
    }) { settle ->
      settle()
      assertEquals("in use", "Entry", draft.name)
      chosen = false
      settle()
      assertCleared("another tool or tab", draft)
      chosen = true
      settle()
      draft.openAdd()
      draft.name = "Entry"
      settle()
      assertEquals("used again", "Entry", draft.name)
    }
    assertCleared("the tool is closed", draft)
    assertCleared("Cancel, Back or beside the sheet", typedDraft().apply { dismissAdd() })
  }

  /** No Compose here: that both pages use the above can only be read. */
  @Test fun bothPagesHideTheAddress() {
    fun source(name: String): String = File("src/main/java/com/immortal/launcher/$name").readText()
    val direct = source("CameraViewerActivity.kt")
    assertTrue("ApprovedEditorsCollectionRow(labels[camera.id] ?: camera.name, CameraAddress.host(camera.url)," in direct)
    assertEquals("the row's host and the player", 2, direct.split("camera.url").size - 1)
    assertTrue(Regex("ApprovedEditorsField\\(\"RTSP URL\".*cameraAddress = true\\)").containsMatchIn(direct))
    val tools = source("ApprovedToolsHome.kt")
    assertFalse("camera.url" in tools)
    assertFalse("a name that two cameras can have", "\${camera.name}" in tools || "ToolsText(camera.name)" in tools)
    assertFalse("a name that two cameras can have", "ToolsDisplayHeader(\"‹ Cameras\", camera.name" in direct)
    assertTrue("ToolsSheet(\"Add camera\", onDismiss = draft::dismissAdd" in tools && "ToolsButton(\"Cancel\", onClick = draft::dismissAdd)" in tools)
    assertTrue("isChangingConfigurations == true }, draft::dismissAdd)" in tools)
    assertTrue(Regex("ToolsField\\(\"Stream address\"[^\\n]*\\n?[^\\n]*cameraAddress = true\\)").containsMatchIn(tools))
  }
}
