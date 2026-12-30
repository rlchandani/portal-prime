/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.immortal.launcher.ui.components.OnResume
import com.immortal.launcher.ui.components.launchSafely
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.text.style.TextOverflow
import java.io.InterruptedIOException
import kotlin.coroutines.cancellation.CancellationException
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.time.ZoneId

/** Three short recovery attempts, then one check every half hour until success or resume. */
private fun homePhotoRetryDelay(failures: Int): Long = when (failures) {
  1 -> 60_000L
  2 -> 2 * 60_000L
  3 -> 5 * 60_000L
  else -> 30 * 60_000L
}

/**
 * The hour's photo with what its caption needs: where it sits in the source ([index] of [size]),
 * when it was taken (only what the photo itself says; null when unknown) and the source's name.
 */
internal class HomePhotoPick(
    val bitmap: Bitmap,
    val index: Int,
    val size: Int,
    val takenMs: Long?,
    val sourceName: String,
)

/** A decoded, display-sized photo and its EXIF capture date. */
private class DecodedHomePhoto(val bitmap: Bitmap, val takenMs: Long?)

/**
 * Small process cache: the hour's pick survives navigating between Home and Apps, and a new hour
 * (or a changed source) misses so the next visible Home shows the next photo.
 */
private object ApprovedHomePhotoCache {
  data class Snapshot(val pick: HomePhotoPick, val refreshAfterMs: Long)
  private var config: ScreensaverConfig.Settings? = null
  private var hour = Long.MIN_VALUE
  private var pick: HomePhotoPick? = null

  @Synchronized fun get(settings: ScreensaverConfig.Settings, nowMs: Long): Snapshot? {
    val cached = pick ?: return null
    return if (config == settings && hour == HomePhotoMemory.hourOf(nowMs))
      Snapshot(cached, HomePhotoMemory.millisToNextHour(nowMs)) else null
  }

  @Synchronized fun put(settings: ScreensaverConfig.Settings, forHour: Long, value: HomePhotoPick) {
    config = settings
    hour = forHour
    pick = value
  }
}

@Composable
internal fun ApprovedHomePhoto(modifier: Modifier = Modifier, onEnterEdit: (() -> Unit)? = null) {
  val context = LocalContext.current
  var settings by remember { mutableStateOf(ScreensaverConfig.load(context)) }
  OnResume { settings = ScreensaverConfig.load(context) }
  val photo = rememberHourlyHomePhoto(settings)
  val bitmap = remember(photo) { photo?.bitmap?.asImageBitmap() }
  val fresh = rememberFreshHomePhoto() // Share to Portal: a new photo's badged turn
  Box(modifier.tvFocusable(focusScale = 1f, onLongClick = onEnterEdit) {
    context.launchSafely(PhotoFramePreviewActivity::class.java)
  }) {
    bitmap?.let {
      Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
    }
    FreshHomePhotoLayer(fresh)
    // Neutral, eased scrim: the caption stays legible on bright photos without tinting the image
    // teal or darkening its upper half (approved Home v2, change 6).
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
        0f to Color.Transparent, .45f to Color.Transparent, .72f to Color(0x7A0B0C0E),
        1f to Color(0xF20B0C0E))))
    Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal = 36.dp, vertical = 34.dp)) {
      FreshHomePhotoBadge(fresh)
      HomePhotoCaption(photo, settings.usesWebUrl)
    }
  }
}

/**
 * The hour's photo for [settings]. Loads only while Home is the visible page and the activity is
 * resumed; a visible Home waits for the next hour with one deadline timer, a hidden one runs none.
 * A failed load keeps the previous photo (and its caption) on screen.
 */
@Composable
private fun rememberHourlyHomePhoto(settings: ScreensaverConfig.Settings): HomePhotoPick? {
  val owner = LocalLifecycleOwner.current
  val pageActive = LocalApprovedLauncherPageActive.current
  val loadingContext = LocalContext.current.applicationContext
  // A source change gets its own image state; visibility changes keep the photo on screen.
  return key(settings, owner) {
    produceState(ApprovedHomePhotoCache.get(settings, System.currentTimeMillis())?.pick, pageActive) {
      if (!pageActive || settings.usesWebUrl) return@produceState
      owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
        var failures = 0
        while (currentCoroutineContext().isActive) {
          val result = loadHourlyHomePhoto(loadingContext, settings, System.currentTimeMillis())
          if (result != null) {
            value = result.pick
            failures = 0
          } else failures = (failures + 1).coerceAtMost(4)
          // One deadline timer, no animation/frame polling. Stop cancels it; resume checks now.
          delay(result?.refreshAfterMs?.coerceAtLeast(1_000L) ?: homePhotoRetryDelay(failures))
        }
      }
    }.value
  }
}

/** The cached pick for this hour, else one owned blocking load (cancellation is checked before publishing). */
private suspend fun loadHourlyHomePhoto(context: Context, settings: ScreensaverConfig.Settings,
    nowMs: Long): ApprovedHomePhotoCache.Snapshot? {
  val hour = HomePhotoMemory.hourOf(nowMs)
  return PhotoSourceWork.cachedOrLoad({ ApprovedHomePhotoCache.get(settings, nowMs) }) {
    PhotoSourceWork.checkpoint()
    ApprovedHomePhotoCache.get(settings, nowMs) ?: loadApprovedHomePhoto(context, settings, hour)?.let { pick ->
      PhotoSourceWork.checkpoint()
      ApprovedHomePhotoCache.put(settings, hour, pick)
      ApprovedHomePhotoCache.Snapshot(pick, HomePhotoMemory.millisToNextHour(System.currentTimeMillis()))
    }
  }
}

/** Mock h3-after: the date taken, the source line, and five progress dots on the right. */
@Composable
private fun HomePhotoCaption(photo: HomePhotoPick?, webPage: Boolean) {
  val nowMs = remember(photo) { System.currentTimeMillis() }
  val date = remember(photo) { photo?.let { HomePhotoMemory.dateLine(it.takenMs, nowMs) } }
  val line = remember(photo) { photo?.let { HomePhotoMemory.sourceLine(it.sourceName, it.size) } }
  val dots = remember(photo) { photo?.let { HomePhotoMemory.dots(it.index, it.size) } }
  Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Text(
        when {
          photo == null -> "Photo memory"
          else -> date ?: line.orEmpty()
        },
        color = Color(0xFFF4F7F9), fontSize = if (photo != null && date == null) 26.sp else 36.sp,
        lineHeight = 46.sp, fontWeight = if (photo == null) FontWeight.Medium else FontWeight.SemiBold,
        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    dots?.let { PhotoDots(it, Modifier.padding(start = 24.dp)) }
  }
  val secondary = when {
    webPage -> "Open your selected web page"
    photo == null -> "Open your photos"
    date != null -> line
    else -> null
  }
  secondary?.let {
    Text(it, color = Color(0xFFE2EBEB), fontSize = 22.sp, lineHeight = 30.sp, maxLines = 1,
        overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
  }
}

@Composable
private fun PhotoDots(dots: HomePhotoMemory.Dots, modifier: Modifier = Modifier) {
  Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
    repeat(dots.count) { i ->
      val current = i == dots.current
      Box(Modifier.size(width = if (current) 20.dp else 8.dp, height = 8.dp)
          .background(if (current) Color.White else Color.White.copy(alpha = .5f), CircleShape))
    }
  }
}

/**
 * The photo for [hour] from the configured source: the hour's own photo first, falling through to
 * the following ones if it can't be decoded. Blocking; runs on the photo worker. Null when the
 * source has no usable photo or can't be reached (logged); cancellation propagates.
 */
private fun loadApprovedHomePhoto(context: Context, settings: ScreensaverConfig.Settings, hour: Long): HomePhotoPick? =
    try {
      when {
        settings.usesFolder -> settings.folderPath?.let { loadFolderPhoto(it, settings, hour) }
        settings.usesSmb -> loadSmbPhoto(context, settings, hour)
        settings.usesImmich -> ImmichSource.listMedia(settings.immichUrl.orEmpty(), settings.immichKey.orEmpty(),
            settings.immichAlbumId, includeVideo = false, cap = SOURCE_CAP)?.map { it.url }?.let { urls ->
          pickRemote(context, urls, hour, ImmichSource.authHeaders(settings.immichKey.orEmpty()), HomePhotoMemory.sourceName(settings))
        }
        settings.usesDav -> DavSource.listImageUrls(settings.davUrl.orEmpty(), settings.davUser, settings.davPass, cap = SOURCE_CAP)
            ?.let { urls -> pickRemote(context, urls, hour, DavSource.authHeaders(settings.davUser, settings.davPass),
                HomePhotoMemory.sourceName(settings)) }
        settings.usesUrl -> RemoteAlbum.fetch(settings.albumUrl.orEmpty())?.let { album ->
          val title = album.title ?: RemoteAlbum.providerName(settings.albumUrl.orEmpty())
          pickRemote(context, album.photoUrls, hour, album.headers, HomePhotoMemory.sourceName(settings, title))
        }
        settings.usesWebUrl -> null
        else -> loadBundledPhoto(context, hour, HomePhotoMemory.sourceName(settings))
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      android.util.Log.w(PHOTO_TAG, "Home photo source unavailable", e)
      null
    }

private fun loadFolderPhoto(folder: String, settings: ScreensaverConfig.Settings, hour: Long): HomePhotoPick? {
  if (!LocalMedia.isAccessible(folder)) return null
  val photos = LocalMedia.enumerate(folder, includeVideo = false, max = FOLDER_CAP).filterNot { it.isVideo }
  return pickFirst(photos, hour, HomePhotoMemory.sourceName(settings), FOLDER_ATTEMPTS) { item ->
    // The file's own date is no stand-in for a missing one: on a copied photo it is the day of the copy.
    decodeHomePhoto { File(item.path).inputStream() }
  }
}

/** The photo worker loads one photo at a time, so one name is enough. */
internal fun homePhotoCopy(context: Context) = File(context.cacheDir, "home_photo_copy")

/** Network photos over the limit (host, share, path): not downloaded again until the next start. */
private val tooLongPhotos: MutableSet<List<String?>> = java.util.concurrent.ConcurrentHashMap.newKeySet()

private fun loadSmbPhoto(context: Context, settings: ScreensaverConfig.Settings, hour: Long): HomePhotoPick? {
  val smb = SmbSource(settings.smbHost.orEmpty(), settings.smbShare.orEmpty(),
      settings.smbPath.orEmpty(), settings.smbUser.orEmpty(), settings.smbPass.orEmpty())
  try {
    PhotoSourceWork.onClose { smb.close() }
    if (!smb.connect()) return null
    return pickFirst(smb.listImages(cap = SOURCE_CAP), hour, HomePhotoMemory.sourceName(settings)) { path ->
      val photo = listOf(settings.smbHost, settings.smbShare, path)
      if (photo in tooLongPhotos) null
      else NetworkPhotoCopy.of({ smb.openStream(path) }, homePhotoCopy(context),
          tooLong = { tooLongPhotos += photo }, decode = ::decodeHomePhoto)
    }
  } finally { smb.close() }
}

/** The bundled sample photos stand in until a source is chosen; they step hourly too. */
private fun loadBundledPhoto(context: Context, hour: Long, sourceName: String): HomePhotoPick? {
  val names = context.assets.list(PhotoFrameWebFeed.FALLBACK_DIR).orEmpty().sorted()
  return pickFirst(names, hour, sourceName) { name ->
    decodeHomePhoto { context.assets.open("${PhotoFrameWebFeed.FALLBACK_DIR}/$name") }
  }
}

/** Remote photos download on each attempt, so a broken one falls through to only a few more. */
private fun pickRemote(context: Context, urls: List<String>, hour: Long, headers: Map<String, String>,
    sourceName: String): HomePhotoPick? =
    pickFirst(urls, hour, sourceName, HomePhotoMemory.REMOTE_ATTEMPTS) { url -> remoteHomePhoto(context, url, headers) }

/**
 * Tries [items] in [HomePhotoMemory.attemptOrder] for [hour] (at most [attempts]) and returns the
 * first that decodes. One unreadable photo is skipped (logged), never shown as an empty source.
 */
private fun <T> pickFirst(items: List<T>, hour: Long, sourceName: String, attempts: Int = Int.MAX_VALUE,
    decode: (T) -> DecodedHomePhoto?): HomePhotoPick? {
  for (index in HomePhotoMemory.attemptOrder(hour, items.size).take(attempts)) {
    PhotoSourceWork.checkpoint()
    val decoded = try {
      decode(items[index])
    } catch (e: CancellationException) {
      throw e
    } catch (e: InterruptedIOException) {
      throw e
    } catch (e: Exception) {
      android.util.Log.w(PHOTO_TAG, "Home photo $index unreadable", e)
      null
    }
    if (decoded != null) return HomePhotoPick(decoded.bitmap, index, items.size, decoded.takenMs, sourceName)
  }
  return null
}

private fun remoteHomePhoto(context: Context, url: String, headers: Map<String, String>): DecodedHomePhoto? {
  val hash = MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }
  val cached = File(context.filesDir, "${MediaCache.DIR}/$hash.jpg")
  if (cached.isFile) return decodeHomePhoto { cached.inputStream() }
  val connection = PhotoSourceRedirects.open(url, headers,
      opened = { PhotoSourceWork.track(it) })
  return try {
    if (connection.responseCode !in 200..299) null else {
      // Bound the transfer and memory before decoding; Home never encodes or writes an image.
      val bytes = connection.inputStream.use { stream ->
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
          PhotoSourceWork.checkpoint()
          val count = stream.read(buffer)
          if (count < 0) break
          if (output.size() + count > 16 * 1024 * 1024) return null
          output.write(buffer, 0, count)
        }
        output.toByteArray()
      }
      decodeHomePhoto { bytes.inputStream() }
    }
  } finally { connection.disconnect() }
}

/**
 * Bounds pass and sampled decode both run on IO; the UI only receives a display-sized bitmap.
 * The one EXIF read gives both the orientation and the capture date.
 */
private fun decodeHomePhoto(open: () -> InputStream?): DecodedHomePhoto? {
  val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
  val stream = open() ?: return null
  stream.use { BitmapFactory.decodeStream(it, null, bounds) }
  if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
  var sample = 1
  // Portal+ hero is roughly 990×709 physical pixels. Leave modest crop headroom,
  // while bounding a square ARGB decode to 5.5 MiB instead of the old 9.8 MiB.
  while (bounds.outWidth / sample > 1200 || bounds.outHeight / sample > 1200) sample *= 2
  val bitmap = open()?.use {
    BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
  } ?: return null
  // EXIF is read from the source stream on IO, including mirrored phone-camera images. A photo
  // without readable EXIF is shown upright as decoded, with no date.
  val exif = try {
    open()?.use { ExifInterface(it) }
  } catch (e: Exception) {
    if (e is InterruptedIOException || e is CancellationException) throw e
    android.util.Log.d(PHOTO_TAG, "Home photo EXIF unreadable", e)
    null
  }
  val orientation = exif?.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
      ?: ExifInterface.ORIENTATION_NORMAL
  // Only the capture tag counts: EXIF's plain DateTime is the day of the last edit. Noon keeps the day the photo's own.
  val takenMs = exif?.let { PhotoCaptureDate.of(it) }
      ?.atTime(12, 0)?.atZone(ZoneId.systemDefault())?.toInstant()?.toEpochMilli()
  return DecodedHomePhoto(oriented(bitmap, orientation), takenMs)
}

private fun oriented(bitmap: Bitmap, orientation: Int): Bitmap {
  val matrix = Matrix()
  when (orientation) {
    ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
    ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
    ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
    ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
    ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.postRotate(-90f); matrix.preScale(-1f, 1f) }
    ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.postRotate(90f); matrix.preScale(-1f, 1f) }
    else -> return bitmap
  }
  return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also {
    if (it !== bitmap) bitmap.recycle()
  }
}

/** Immich, WebDAV and network shares: listing more would cost more requests. A shared album's list comes whole. */
private const val SOURCE_CAP = 60
/** A local folder costs no request. Only the paths are listed, and only while the hour's photo is being picked. */
private const val FOLDER_CAP = 2000
/** Files opened per pass, so a folder of unreadable photos isn't read from end to end on every retry. */
private const val FOLDER_ATTEMPTS = 60
private const val PHOTO_TAG = "HomePhoto"
