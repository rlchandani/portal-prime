/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import kotlin.math.ceil

/**
 * Pure sizes (dp / sp as plain numbers) for the Calls app and the call screens, by [LayoutClass].
 * [LayoutClass.LARGE] returns exactly the Portal+ design values the screens always used.
 *
 * The Mini has no density scale on the call screens (1 dp = 1 px): upright the window is
 * 800×1220, turned 1280×740, so the compact values are chosen to fit those whole.
 */
internal object CallsCompactLayout {
  /** A box in dp. */
  data class Box(val widthDp: Int, val heightDp: Int)

  /**
   * The self view. LARGE: 420×280 (3:2, the landscape camera cropped a little). Upright the camera
   * delivers portrait frames (Camera2Capturer tags each 1280×720 frame with the display rotation,
   * so it renders 720×1280), so the frame is 9:16 and nothing is letterboxed or squashed; the
   * renderer centre-crops to whatever shape it is given anyway.
   */
  fun selfView(layout: LayoutClass): Box = when (layout) {
    LayoutClass.LARGE -> Box(420, 280)
    LayoutClass.COMPACT_LANDSCAPE -> Box(300, 200)
    LayoutClass.COMPACT_PORTRAIT -> Box(216, 384)
  }

  /** The words on the self view. Upright it is too narrow for all of them in one line with large text: then just "You". */
  fun selfLabel(layout: LayoutClass, fontScale: Float): String =
      if (layout.compactPortrait && fontScale > 1f) CallingCopy.SELF_LABEL_SHORT else CallingCopy.SELF_LABEL

  /** Distance of the self view, live bar and title from the screen edges. */
  fun edge(layout: LayoutClass): Int = if (layout.compact) 24 else 40

  /** The in-call control strip (`.ctl`): five round controls (Mute, Camera, Auto frame, Volume, Add person) and End. */
  data class Controls(val circle: Int, val column: Int, val icon: Int, val endWidth: Int, val endHeight: Int, val endColumn: Int,
                      val endIcon: Int, val padding: Int, val label: Float, val bottom: Int,
                      /** Lines kept free for every label, so the buttons stay where they are when a label changes. */
                      val labelLines: Int = 1, val labelHeight: Int = LABEL_LINE,
                      /** What a label leaves free of its column with larger text, as the gap to the next one. */
                      val labelSpace: Int = 0) {
    /** A label's share of its column. At normal text all of it: "Add person" needs 93 of the 104. */
    val labelWidth: Int get() = column - labelSpace
    /** The strip's whole width. */
    val width: Int get() = CONTROLS * column + endColumn + 2 * padding
    /** Its height (top/bottom padding, circle, label gap and the label's lines). */
    val height: Int get() = TOP_PAD + circle + LABEL_GAP + labelHeight + BOTTOM_PAD
  }

  /**
   * With larger text ([fontScale]) the Mini's labels no longer fit side by side. Upright its strip has no width to spare,
   * so a label may take two lines; turned it has no height to spare, so the columns grow with the text instead.
   */
  fun controls(layout: LayoutClass, fontScale: Float = 1f): Controls =
      if (layout.compact) Controls(circle = 80, column = 104, icon = 36, endWidth = 116, endHeight = 80, endColumn = 128, endIcon = 40,
          padding = 20, label = 18f, bottom = 24).let {
        when {
          fontScale <= 1f -> it
          layout.compactPortrait -> it.copy(labelLines = 2, labelHeight = ceil(2 * LABEL_LINE_SP * fontScale).toInt(), labelSpace = LABEL_SPACE)
          else -> it.copy(column = ceil((it.column + LABEL_SPACE) * fontScale).toInt(), labelHeight = ceil(LABEL_LINE * fontScale).toInt(),
              labelSpace = LABEL_SPACE)
        }
      }
      else Controls(circle = 96, column = 134, icon = 42, endWidth = 150, endHeight = 96, endColumn = 170, endIcon = 46,
          padding = 24, label = 19.5f, bottom = 36)

  /** Ring / ended screens: avatar, title sizes, the big answer/decline buttons and their side toggles. */
  data class Ring(val outgoingAvatar: Int, val incomingAvatar: Int, val outgoingTitle: Float, val incomingTitle: Float,
                  val endedTitle: Float, val sub: Float, val big: Int, val bigIcon: Int, val toggle: Int, val toggleIcon: Int,
                  val gap: Int, val buttonsGap: Int)

  fun ring(layout: LayoutClass): Ring = when (layout) {
    LayoutClass.LARGE -> Ring(outgoingAvatar = 260, incomingAvatar = 280, outgoingTitle = 72f, incomingTitle = 84f, endedTitle = 60f,
        sub = 30f, big = 176, bigIcon = 70, toggle = 110, toggleIcon = 46, gap = 34, buttonsGap = 120)
    LayoutClass.COMPACT_PORTRAIT -> Ring(outgoingAvatar = 220, incomingAvatar = 240, outgoingTitle = 56f, incomingTitle = 64f,
        endedTitle = 50f, sub = 26f, big = 156, bigIcon = 62, toggle = 100, toggleIcon = 42, gap = 28, buttonsGap = 88)
    LayoutClass.COMPACT_LANDSCAPE -> Ring(outgoingAvatar = 150, incomingAvatar = 164, outgoingTitle = 50f, incomingTitle = 56f,
        endedTitle = 46f, sub = 26f, big = 136, bigIcon = 56, toggle = 92, toggleIcon = 40, gap = 20, buttonsGap = 72)
  }

  /** The strip over the call page while an alarm rings ([CallAlarmBar]): a 72 dp button and its margins. */
  const val ALARM_BAR = 88
  /** The line for a card that waits for the call ([CallNoteBar]), without a button; readable with large text. */
  const val NOTE_BAR = 52

  /**
   * [ring] with the strip on top: turned, the Mini has no height to spare, so the avatar gives it up. On the Portal+ the
   * incoming screen's lowest line would touch its buttons.
   */
  fun ring(layout: LayoutClass, alarmRinging: Boolean): Ring = ring(layout).let {
    if (alarmRinging && layout.compactLandscape)
      it.copy(outgoingAvatar = it.outgoingAvatar - ALARM_BAR, incomingAvatar = it.incomingAvatar - ALARM_BAR)
    else if (alarmRinging && !layout.compact) it.copy(incomingAvatar = it.incomingAvatar - ALARM_BAR)
    else it
  }

  /** The other room's avatar while its picture hasn't arrived. */
  fun remoteAvatar(layout: LayoutClass, alarmRinging: Boolean = false): Int = when (layout) {
    LayoutClass.LARGE -> 260
    LayoutClass.COMPACT_PORTRAIT -> 240
    LayoutClass.COMPACT_LANDSCAPE -> if (alarmRinging) 140 else 180
  }

  /** How far below the centre the connecting / reconnecting chip sits (its top padding). */
  fun connectionChipOffset(layout: LayoutClass, alarmRinging: Boolean = false): Int =
      if (!layout.compactLandscape) 360 else if (alarmRinging) 232 else 280

  /** Rooms grid columns in the Calls app. */
  fun roomColumns(layout: LayoutClass): Int = if (layout.compactPortrait) 1 else 2

  /** Horizontal page padding in the Calls app. */
  fun pagePadding(layout: LayoutClass): Int = if (layout.compact) 32 else 56

  private const val CONTROLS = 5
  private const val TOP_PAD = 20
  private const val BOTTOM_PAD = 16
  private const val LABEL_GAP = 8
  private const val LABEL_LINE = 26
  private const val LABEL_SPACE = 12
  /** A line of a label that has two, in sp: closer than a line on its own. */
  const val LABEL_LINE_SP = 22
  /** What the shutter's words keep clear of the picture's edges. */
  const val SHUTTER_PADDING = 16
}
