/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreInterceptKeyBeforeSoftKeyboard
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager

/**
 * A dialog card with pinned buttons that stays above the keyboard. With the Portals' hidden status bar the window neither
 * moves nor shrinks for it (see [CustomTimerDialog]), so while something is typed the card goes to the top edge and is
 * at most [maxDp] high; its fields scroll and its buttons stay in view.
 */
internal class KeyboardCard {
  var typing by mutableStateOf(false)
    private set

  internal var focus: FocusManager? = null

  /** Back, or a tap beside the card: the first one ends the typing, the next one closes. */
  fun back(close: () -> Unit) {
    val held = focus
    if (typing && held != null) held.clearFocus() else close()
  }

  /** Whether a field has the focus, and whether that came by touch. */
  fun focused(hasFocus: Boolean, touch: Boolean) { typing = hasFocus && touch }

  /**
   * Back on its way to the keyboard, which would only hide itself and tell nobody: the card would stay small. It ends the
   * typing instead, which hides the keyboard too. True when it was used up, both its press and its release, so that
   * nothing is left to close the card.
   */
  fun backBeforeKeyboard(released: Boolean): Boolean {
    val held = focus
    if (!typing || held == null) return false
    if (released) held.clearFocus()
    return true
  }

  /** Called inside the dialog, whose window and focus are its own. */
  @Composable
  fun Place() {
    val manager = LocalFocusManager.current
    SideEffect { focus = manager }
    HomeDialogPlace(typing)
  }

  /** Goes around the fields. A remote's focus on a button is no typing; touch never focuses one. */
  @OptIn(ExperimentalComposeUiApi::class)
  @Composable
  fun watching(): Modifier {
    val input = LocalInputModeManager.current
    return Modifier.onFocusChanged { focused(it.hasFocus, input.inputMode == InputMode.Touch) }
        .onPreInterceptKeyBeforeSoftKeyboard { keyBeforeKeyboard(it) }
  }

  /** Only Back is kept from the keyboard. */
  internal fun keyBeforeKeyboard(event: KeyEvent): Boolean =
      event.key == Key.Back && backBeforeKeyboard(event.type == KeyEventType.KeyUp)

  companion object {
    /** The keyboard leaves about this much of the screen: 325 dp on the Portal Mini turned, as the custom timer has. */
    private const val SHARE = .44f

    fun maxDp(screenHeightDp: Int): Int = (screenHeightDp * SHARE).toInt()
  }
}

/** True inside a [KeyboardCard]: the keyboard's Done also ends the typing, so the whole form is back at once. */
internal val LocalDoneEndsTyping = staticCompositionLocalOf { false }

/**
 * Draws what it is given, and keeps its state (a form being filled in, an open dialog) when turning the screen puts it in
 * another layout. There, `rememberSaveable` alone starts again: the new place is composed before the old one is saved.
 */
@Composable
internal fun rememberTurningContent(): @Composable (@Composable () -> Unit) -> Unit =
    remember { movableContentOf<@Composable () -> Unit> { content -> content() } }
