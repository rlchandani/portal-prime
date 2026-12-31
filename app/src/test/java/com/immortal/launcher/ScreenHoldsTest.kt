/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.app.Activity
import android.view.View
import android.view.Window
import android.view.WindowManager
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

/** Several pages keeping the screen on through one view, ending in any order. */
class ScreenHoldsTest {
    private class FakeView(var on: Boolean = false)

    private val holds = ScreenHolds<FakeView>({ it.on }, { view, on -> view.on = on })

    @Test fun theFirstToStartEndsFirst() {
        val view = FakeView()
        val video = holds.hold(view)
        val story = holds.hold(view)
        video()
        assertTrue("the story still holds", view.on)
        story()
        assertFalse("nobody holds any more", view.on)
    }

    @Test fun theLastToStartEndsFirst() {
        val view = FakeView()
        val video = holds.hold(view)
        val story = holds.hold(view)
        story()
        assertTrue(view.on)
        video()
        assertFalse(view.on)
    }

    @Test fun releasingTwiceCountsOnce() {
        val view = FakeView()
        val first = holds.hold(view)
        val second = holds.hold(view)
        first()
        first()
        assertTrue(view.on)
        second()
        assertFalse(view.on)
        val later = holds.hold(view)
        second()
        assertTrue("an old release can't end a later hold", view.on)
        later()
        assertFalse(view.on)
    }

    @Test fun aReplacedViewIsLetGoAndTheNewOneHeld() {
        val old = FakeView()
        val new = FakeView()
        val onOld = holds.hold(old)
        val otherOnOld = holds.hold(old)
        onOld()
        val onNew = holds.hold(new)
        assertTrue(old.on && new.on)
        otherOnOld()
        assertFalse(old.on)
        assertTrue("each view has its own count", new.on)
        onNew()
        assertFalse(new.on)
    }

    @Test fun aViewThatWasOnBeforeStaysOn() {
        val view = FakeView(on = true)
        val first = holds.hold(view)
        val second = holds.hold(view)
        first()
        second()
        assertTrue(view.on)
    }

    /** A view in [activity], whose window already keeps the screen on; [set] gets what the view is told. */
    private fun viewIn(activity: Activity, set: MutableList<Boolean>): View {
        val attributes = Mockito.mock(WindowManager.LayoutParams::class.java)
        attributes.flags = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        val window = Mockito.mock(Window::class.java)
        Mockito.`when`(window.attributes).thenReturn(attributes)
        Mockito.`when`(activity.window).thenReturn(window)
        val view = Mockito.mock(View::class.java)
        Mockito.`when`(view.context).thenReturn(activity)
        Mockito.`when`(view.keepScreenOn).thenAnswer { set.lastOrNull() ?: false }
        Mockito.doAnswer { set.add(it.getArgument(0)); null }.`when`(view).setKeepScreenOn(Mockito.anyBoolean())
        return view
    }

    @Test fun aPageStartedUnderTheScreensaverKeepsItsOwnHoldAndLetsGo() {
        val set = mutableListOf<Boolean>()
        // The screensaver over Home keeps the window on, and takes that away when it closes.
        val release = holdInteractiveScreen(viewIn(Mockito.mock(HomeActivity::class.java), set))
        assertEquals("on by itself, whatever the window does", listOf(true), set)
        release()
        assertEquals("nobody holds any more", listOf(true, false), set)
    }

    @Test fun settingsKeepsItsWindowOnItselfAndIsNotLaidOutAgain() {
        val set = mutableListOf<Boolean>()
        holdInteractiveScreen(viewIn(Mockito.mock(ImmortalSettingsActivity::class.java), set))()
        assertEquals(emptyList<Boolean>(), set)
    }

    /** A second place that sets the view itself would bypass the count. */
    @Test fun nothingElseSetsKeepScreenOnOnAView() {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
        val setters = root.walkTopDown().filter { it.extension == "kt" }
            .filter { Regex("""keepScreenOn\s*=[^=]|setKeepScreenOn\(""").containsMatchIn(it.readText()) }.map { it.name }.toList()
        assertTrue("sets keepScreenOn itself: $setters", setters == listOf("ApprovedScreenLifecycle.kt"))
    }
}
