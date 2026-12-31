/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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

    /** A second place that sets the view itself would bypass the count. */
    @Test fun nothingElseSetsKeepScreenOnOnAView() {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
        val setters = root.walkTopDown().filter { it.extension == "kt" }
            .filter { Regex("""keepScreenOn\s*=[^=]|setKeepScreenOn\(""").containsMatchIn(it.readText()) }.map { it.name }.toList()
        assertTrue("sets keepScreenOn itself: $setters", setters == listOf("ApprovedScreenLifecycle.kt"))
    }
}
