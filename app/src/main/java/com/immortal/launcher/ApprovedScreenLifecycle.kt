/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import java.util.WeakHashMap

/**
 * Who keeps the screen on through which view. Pages of one window share a view and end in any order, so the view stays
 * on until the last one lets go, and then gets back what it had before the first. Main thread only. The views are held
 * weakly, and a count never refers to its view.
 */
internal class ScreenHolds<V : Any>(private val isOn: (V) -> Boolean, private val setOn: (V, Boolean) -> Unit) {
    private class Count(val before: Boolean) { var holders = 0 }

    private val counts = WeakHashMap<V, Count>()

    /** Keeps [view] on until the returned release is called; calling it again does nothing. */
    fun hold(view: V): () -> Unit {
        val count = counts.getOrPut(view) { Count(isOn(view)) }
        count.holders++
        setOn(view, true)
        var released = false
        return {
            if (!released) {
                released = true
                count.holders--
                if (count.holders == 0) {
                    counts.remove(view)
                    setOn(view, count.before)
                }
            }
        }
    }
}

private val screenHolds = ScreenHolds<android.view.View>({ it.keepScreenOn }, { view, on -> view.keepScreenOn = on })

/**
 * Keeps the screen on through [view] until the returned release is called. Only Settings is left out: it keeps its own
 * window on from before the first frame until it closes, and setting the view flag after that frame forces a second
 * window relayout. Any other window's flag can go while the page is still there (the screensaver over Home clears it
 * when it closes), so there the page always holds for itself.
 */
internal fun holdInteractiveScreen(view: android.view.View): () -> Unit {
    if (view.context is ImmortalSettingsActivity) return {}
    return screenHolds.hold(view)
}

/** Interactive pages stay awake while visible; Android ignores this flag on hidden windows. */
@Composable
internal fun KeepInteractiveScreenAwake() {
    val view = LocalView.current
    DisposableEffect(view) {
        val release = holdInteractiveScreen(view)
        onDispose { release() }
    }
}
