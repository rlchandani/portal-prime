/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.util.Log
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.exifinterface.media.ExifInterface
import com.immortal.launcher.ui.components.OnResume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Same amber as the slideshow's "years ago today" badge (FaceRenderer caption). */
internal val FreshBadgeAmber = Color(0xFFFFD66E)
private const val TAG = "FreshPhoto"

/**
 * The Home photo widget's fresh-photo turn: draws the newly shared photo over the widget's usual
 * image and reports the badge text. One deadline timer per turn; idle when nothing is fresh.
 */
@Composable
internal fun rememberFreshHomePhoto(): FreshPhoto? {
  val context = LocalContext.current.applicationContext
  val queue by remember { FreshPhotoStore.queue(context) }.collectAsState()
  var tick by remember { mutableLongStateOf(0L) }
  OnResume { tick++ }
  // Starting a turn writes the queue, so it runs as an effect, never during composition.
  val fresh by produceState<FreshPhoto?>(null, queue.pending.size, queue.showing?.id, tick) {
    value = FreshPhotoStore.forHome(context)
  }
  LaunchedEffect(fresh, queue.showingUntil) {
    if (fresh == null) return@LaunchedEffect
    delay((queue.showingUntil - FreshPhotoStore.clock()).coerceAtLeast(1_000L))
    tick++
  }
  return fresh
}

/** Full-bleed fresh photo. INTEGRATOR NOTE: inserted inside ApprovedHomePhoto, under its scrim. */
@Composable
internal fun FreshHomePhotoLayer(fresh: FreshPhoto?, modifier: Modifier = Modifier) {
  fresh ?: return
  val image by produceState<Bitmap?>(null, fresh.path) {
    value = withContext(Dispatchers.IO) { decodeFreshPhoto(fresh.path) }
  }
  image?.let { Image(remember(it) { it.asImageBitmap() }, null, modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
}

/** "● New from Rohit's Pixel · just now" above the widget caption. */
@Composable
internal fun FreshHomePhotoBadge(fresh: FreshPhoto?, modifier: Modifier = Modifier) {
  fresh ?: return
  val context = LocalContext.current
  if (!ShareConfig.load(context).freshPhotoBadge) return
  val label = FreshPhotoCaption.label(fresh.from, fresh.at, FreshPhotoStore.clock(), FreshPhotoStore.zone(), rememberUse24HourClock())
  Row(modifier.padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.size(12.dp).background(FreshBadgeAmber, CircleShape))
    Text(label, color = FreshBadgeAmber, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 10.dp))
  }
}

/** How a shared photo is read: sampled while decoding, then turned upright and brought down to [MAX_EDGE] in one step. Pure. */
internal object FreshPhotoPlan {
  const val MAX_EDGE = 1280

  /** The largest power of two that still leaves the long edge at [MAX_EDGE] or more. */
  fun sampleSize(width: Int, height: Int): Int {
    var sample = 1
    while (maxOf(width, height) / (sample * 2) >= MAX_EDGE) sample *= 2
    return sample
  }

  /**
   * The nine [Matrix] values that turn and shrink a decoded picture of [width] × [height]; null when it is fine as it
   * is. An unknown [orientation] doesn't turn, and nothing is ever enlarged.
   */
  fun matrix(width: Int, height: Int, orientation: Int): FloatArray? {
    val scale = minOf(1f, MAX_EDGE.toFloat() / maxOf(width, height, 1))
    if (scale == 1f && orientation !in 2..8) return null
    val turn = SlideshowDecodeBudget.exifTransform(orientation)
    return floatArrayOf(turn.xx * scale, turn.xy * scale, 0f, turn.yx * scale, turn.yy * scale, 0f, 0f, 0f, 1f)
  }
}

/** Off the main thread. The photo upright, or null when it can't be read or there is no memory for it. */
internal fun decodeFreshPhoto(path: String): Bitmap? {
  var decoded: Bitmap? = null
  var ready: Bitmap? = null
  try {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val sample = FreshPhotoPlan.sampleSize(bounds.outWidth, bounds.outHeight)
    val raw = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
    decoded = raw
    val values = FreshPhotoPlan.matrix(raw.width, raw.height, orientationOf(path))
    ready = if (values == null) raw
        else Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { setValues(values) }, true)
    return ready
  } catch (e: Exception) {
    // The message can hold the file's name.
    Log.w(TAG, "shared photo unreadable: ${e.javaClass.simpleName}")
    return null
  } catch (_: OutOfMemoryError) {
    Log.w(TAG, "no memory for the shared photo")
    return null
  } finally {
    decoded?.let { if (it !== ready) it.recycle() }
  }
}

/** Only the turn mark is asked for. Missing or damaged: as decoded. */
private fun orientationOf(path: String): Int = try {
  ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
} catch (e: Exception) {
  Log.d(TAG, "shared photo has no readable orientation: ${e.javaClass.simpleName}")
  ExifInterface.ORIENTATION_NORMAL
}
