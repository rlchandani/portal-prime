/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView

/** The picture screen, on the capture frame face set-up uses. [onLeave] is "Not now", Close and Back. */
@Composable
internal fun RoomLookScreen(title: String, session: RoomLookSession?, picture: Bitmap?, onSurface: (Surface) -> Unit,
                            onSurfaceGone: () -> Unit, onLeave: () -> Unit) {
  KeepInteractiveScreenAwake()
  BackHandler(onBack = onLeave)
  val step = session?.step?.collectAsState()?.value
  CaptureFrame(onCancel = onLeave, cameraOn = step == RoomLookStep.Taking, cancelLabel = null, onLabel = RoomLookCopy.CAMERA_ON) {
    Box(Modifier.size(1.dp).semantics { liveRegion = LiveRegionMode.Polite; contentDescription = RoomLookCopy.spoken(title, step) })
    when (step) {
      null -> CaptureTitle(title)
      is RoomLookStep.Countdown -> {
        CaptureTitle(title)
        Text("${step.seconds}", color = Color.White, fontSize = 160.sp, lineHeight = 190.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.clearAndSetSemantics {}) // the line above says it
        BigButton(RoomLookCopy.NOT_NOW, onLeave)
      }
      RoomLookStep.Taking, RoomLookStep.Keeping -> {
        CaptureTitle(RoomLookCopy.TAKING)
        Spacer(Modifier.height(GAP))
        PictureBox { if (step == RoomLookStep.Taking) RoomLookPreview(onSurface, onSurfaceGone) }
        Spacer(Modifier.height(GAP))
        BigButton(RoomLookCopy.NOT_NOW, onLeave)
      }
      RoomLookStep.Picture -> {
        CaptureTitle(RoomLookCopy.PICTURE)
        Spacer(Modifier.height(GAP))
        PictureBox {
          if (picture != null) Image(remember(picture) { picture.asImageBitmap() }, contentDescription = "The picture of this room",
              modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        }
        Spacer(Modifier.height(GAP))
        BigButton(RoomLookCopy.DELETE, onLeave)
      }
      RoomLookStep.Sending -> {
        CaptureTitle(RoomLookCopy.SENDING)
        Spacer(Modifier.height(GAP))
        BigButton(RoomLookCopy.NOT_NOW, onLeave)
      }
      is RoomLookStep.Ended -> {
        CaptureTitle(RoomLookCopy.end(step.end).orEmpty())
        Spacer(Modifier.height(GAP))
        BigButton(RoomLookCopy.CLOSE, onLeave)
      }
    }
  }
}

private val GAP = 24.dp
/** What the banner, the title, the button and their gaps take of the height. */
private const val AROUND_PICTURE_DP = 400
private const val MIN_PICTURE_DP = 200
private const val MAX_PICTURE_DP = 720
private const val SIDE_MARGINS_DP = 64

@Composable
private fun BigButton(label: String, onClick: () -> Unit) {
  val shape = RoundedCornerShape(48.dp)
  Box(Modifier.height(96.dp).widthIn(min = 420.dp).clip(shape).background(Color.White)
      .tvFocusable(shape, focusScale = 1f, ringColor = Color.White, onClick = onClick).padding(horizontal = 48.dp),
      contentAlignment = Alignment.Center) {
    Text(label, color = Color(0xFF111111), fontSize = 34.sp, fontWeight = FontWeight.SemiBold)
  }
}

/** The preview's and the picture's place, in the camera's shape: 4:3, or 3:4 on an upright Mini. */
@Composable
private fun PictureBox(content: @Composable () -> Unit) {
  val screen = LocalConfiguration.current
  val aspect = if (screen.orientation == Configuration.ORIENTATION_PORTRAIT) WhosThereCamera.HEIGHT.toFloat() / WhosThereCamera.WIDTH
      else WhosThereCamera.WIDTH.toFloat() / WhosThereCamera.HEIGHT
  val tall = (screen.screenHeightDp - AROUND_PICTURE_DP).coerceIn(MIN_PICTURE_DP, MAX_PICTURE_DP).toFloat()
  val height: Dp = minOf(tall, (screen.screenWidthDp - SIDE_MARGINS_DP) / aspect).dp
  Box(Modifier.size(width = height * aspect, height = height).clip(RoundedCornerShape(24.dp)).background(Color(0xFF1A1F2B))) { content() }
}

/** The live preview. Meta ends a camera without one after 7 s, and the room should see that it is on. */
@Composable
private fun RoomLookPreview(onSurface: (Surface) -> Unit, onGone: () -> Unit) {
  AndroidView(modifier = Modifier.fillMaxSize(), factory = { ctx ->
    TextureView(ctx).apply {
      surfaceTextureListener = object : TextureView.SurfaceTextureListener {
        private var surface: Surface? = null
        override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
          st.setDefaultBufferSize(WhosThereCamera.WIDTH, WhosThereCamera.HEIGHT)
          setTransform(upright(this@apply, w, h))
          val s = Surface(st).also { surface = it }
          post { if (surface === s) onSurface(s) } // never start the camera from inside a draw pass
        }
        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = setTransform(upright(this@apply, w, h))
        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
          onGone()
          surface?.release()
          surface = null
          return true
        }
        override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
      }
    }
  })
}

/** Undoes the stretch to the view, turns the frame upright and fills the view with it. */
private fun upright(view: TextureView, w: Int, h: Int): Matrix {
  val m = Matrix()
  if (w <= 0 || h <= 0) return m
  val portrait = view.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
  val turn = RoomLookTurn.preview(portrait, view.display?.rotation ?: Surface.ROTATION_0)
  val frameW = WhosThereCamera.WIDTH.toFloat()
  val frameH = WhosThereCamera.HEIGHT.toFloat()
  val fill = if (turn == 0) maxOf(w / frameW, h / frameH) else maxOf(w / frameH, h / frameW)
  m.setScale(frameW / w, frameH / h, w / 2f, h / 2f)
  m.postRotate(turn.toFloat(), w / 2f, h / 2f)
  m.postScale(fill, fill, w / 2f, h / 2f)
  return m
}
