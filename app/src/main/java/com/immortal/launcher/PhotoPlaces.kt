/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import android.content.Context
import com.immortal.launcher.Http.readAtMost
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Names the place a photo was taken, for the photo caption. BigDataCloud answers without a key, and is only ever sent
 * a location rounded to two decimals (about 1 km), over https, at its two known hosts. Names stay in memory, the last
 * [limit] of them. Neither locations nor names are logged.
 */
internal class PhotoPlaces(
    private val limit: Int = 256,
    private val open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
) {
  /** By rounded location; "" for one with nothing to say. */
  private val names = object : LinkedHashMap<String, String>(16, .75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>): Boolean = size > limit
  }

  /**
   * "City, Country", or null when unknown or not [allowed] (asked again before each request and before the answer is
   * used). A network call: worker threads only. A failed lookup is retried with a later photo.
   */
  fun name(lat: Double, lng: Double, allowed: () -> Boolean): String? {
    val query = roughly(lat, lng) ?: return null
    if (!allowed()) return null
    synchronized(names) { names[query] }?.let { return it.ifEmpty { null } }
    val place = runCatching { fetch(query, allowed) }.getOrElse { return null }
    synchronized(names) { names[query] = place.orEmpty() }
    return place.takeIf { allowed() }
  }

  private fun fetch(query: String, allowed: () -> Boolean): String? {
    var url = URL("https://${HOSTS.first()}/data/reverse-geocode-client?$query&localityLanguage=en")
    repeat(MAX_REDIRECTS + 1) {
      if (!known(url) || !allowed()) throw IOException("place lookup refused")
      val c = open(url)
      try {
        c.connectTimeout = TIMEOUT_MS
        c.readTimeout = TIMEOUT_MS
        // Followed here instead: Android doesn't follow 307/308, and every hop has to be checked.
        c.instanceFollowRedirects = false
        c.setRequestProperty("User-Agent", "PortalPhotoFrame/1.0")
        val code = c.responseCode
        if (code == 200) {
          return PhotoCaption.parsePlace(c.inputStream.use { it.readAtMost(MAX_ANSWER_BYTES).toString(Charsets.UTF_8) })
        }
        if (code !in 300..399) throw IOException("place lookup answered $code")
        url = URL(url, c.getHeaderField("Location") ?: throw IOException("redirect without a target"))
      } finally { c.disconnect() }
    }
    throw IOException("too many redirects")
  }

  companion object {
    private val HOSTS = listOf("api.bigdatacloud.net", "api-bdc.io")
    private const val MAX_REDIRECTS = 3
    private const val TIMEOUT_MS = 8000
    private const val MAX_ANSWER_BYTES = 64 * 1024
    private val shared = PhotoPlaces()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    /** The place name for a photo on this Portal, if it may be looked up and shown now. */
    fun nameFor(context: Context, lat: Double, lng: Double): String? = shared.name(lat, lng) { allowed(context) }

    /** "Show where photos were taken" is on, and no guest is here. */
    fun allowed(context: Context): Boolean =
        !GuestMode.hides(GuestContent.PHOTOS) && ScreensaverConfig.photoPlace(context)

    /** [changed] runs on the writer's thread when [allowed] may have changed. Returns the unsubscribe. */
    fun observe(changed: () -> Unit): () -> Unit {
      listeners += changed
      return { listeners -= changed }
    }

    fun onChanged() = listeners.forEach { it() }

    /** The location as sent: two decimals. Null when it isn't one, or is the 0,0 some cameras write for "none". */
    private fun roughly(lat: Double, lng: Double): String? {
      if (lat.isNaN() || lng.isNaN() || lat !in -90.0..90.0 || lng !in -180.0..180.0 || (lat == 0.0 && lng == 0.0)) return null
      fun two(v: Double) = String.format(Locale.US, "%.2f", v).let { if (it == "-0.00") "0.00" else it }
      return "latitude=${two(lat)}&longitude=${two(lng)}"
    }

    private fun known(url: URL): Boolean =
        url.protocol == "https" && url.host.lowercase(Locale.US) in HOSTS && url.userInfo == null &&
            (url.port == -1 || url.port == 443)
  }
}
