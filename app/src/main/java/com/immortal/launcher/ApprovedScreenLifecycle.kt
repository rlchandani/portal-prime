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

/** Interactive pages stay awake while visible; Android ignores this flag on hidden windows. */
@Composable
internal fun KeepInteractiveScreenAwake() {
    val view = LocalView.current
    DisposableEffect(view) {
        // A window that already keeps the screen on (Settings sets it before its first frame) needs
        // nothing: setting the view flag after the first frame forces a second window relayout.
        val flags = (view.context as? android.app.Activity)?.window?.attributes?.flags ?: 0
        if (flags and android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0) return@DisposableEffect onDispose { }
        val release = screenHolds.hold(view)
        onDispose { release() }
    }
}
