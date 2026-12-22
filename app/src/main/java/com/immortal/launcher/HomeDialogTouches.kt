/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider

/**
 * A dialog is its own window, so its touches never reach Home's Activity. Call inside every dialog Customize can open:
 * its use then counts for [HomeEditSession], and one left open times out with Customize.
 */
@Composable
internal fun ReportHomeDialogTouches() {
  val view = LocalView.current
  DisposableEffect(view) {
    val window = (view.parent as? DialogWindowProvider)?.window
    val original = window?.callback
    val reporting = original?.let { HomeDialogTouches(it) { HomeEditSession.touched(SystemClock.uptimeMillis()) } }
    if (reporting != null) window.callback = reporting
    onDispose { if (reporting != null && window.callback === reporting) window.callback = original }
  }
}

/** Passes everything on to [inner]; touches, keys and hover (a screen reader's finger) are reported first. */
internal class HomeDialogTouches(private val inner: Window.Callback, private val touched: () -> Unit) : Window.Callback by inner {
  override fun dispatchTouchEvent(event: MotionEvent?): Boolean { touched(); return inner.dispatchTouchEvent(event) }
  override fun dispatchKeyEvent(event: KeyEvent?): Boolean { touched(); return inner.dispatchKeyEvent(event) }
  override fun dispatchGenericMotionEvent(event: MotionEvent?): Boolean { touched(); return inner.dispatchGenericMotionEvent(event) }
}
