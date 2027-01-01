/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.Proxy
import java.net.URI
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * What a notify payload's `image` and `sound` may point at. A payload can come from anything that
 * reaches the broker or holds the fleet token, so it must not make the Portal fetch from the internet,
 * probe itself, or open the app's private files. Pure: no DNS lookup and no file is opened here.
 */
internal object NotifySources {
  sealed interface Source {
    /** `data:image/…`, carried in the payload itself. */
    data class Inline(val uri: String) : Source
    /** http(s). The host is checked again, against its real addresses, by [HouseholdFetch]. */
    data class Remote(val url: String) : Source
    data class LocalFile(val file: File) : Source
    /** Android's own media and system-sound providers. */
    data class Content(val uri: String) : Source
  }

  private val CONTENT_AUTHORITIES = setOf("media", "settings")

  fun image(source: String): Source? =
      if (source.startsWith("data:image/", ignoreCase = true)) Source.Inline(source) else remote(source)

  /** A file must be one the fleet file routes would also serve ([FleetSecretPaths]). */
  fun sound(source: String, isPrivate: (File) -> Boolean = FleetSecretPaths::isPrivate): Source? {
    remote(source)?.let { return it }
    val uri = runCatching { URI(source) }.getOrNull()
    if (uri?.scheme.equals("content", ignoreCase = true)) {
      return Source.Content(source).takeIf { uri?.rawAuthority in CONTENT_AUTHORITIES }
    }
    val path = when {
      source.startsWith("/") -> source
      uri != null && uri.scheme.equals("file", ignoreCase = true) && uri.rawAuthority.isNullOrEmpty() -> uri.path
      else -> null
    } ?: return null
    val file = File(path)
    return Source.LocalFile(file).takeIf { !isPrivate(file) && file.isFile }
  }

  private fun remote(source: String): Source? {
    val uri = runCatching { URI(source.trim()) }.getOrNull() ?: return null
    if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.rawUserInfo != null) return null
    val host = uri.host?.trim('[', ']') ?: return null
    // An address typed out can be judged at once; a name waits for its lookup.
    if (isAddress(host) && runCatching { mayConnect(InetAddress.getByName(host), ownAddresses()) }.getOrDefault(false).not()) return null
    return Source.Remote(uri.toString())
  }

  private fun isAddress(host: String) = ':' in host || host.all { it.isDigit() || it == '.' }

  /** The home network, or a Tailscale address (100.64.0.0/10), as for the phone's Portal list. */
  fun isHousehold(address: InetAddress): Boolean {
    if (LanUrlPolicy.isPrivateLan(address)) return true
    val b = (address as? Inet4Address)?.address ?: return false
    return (b[0].toInt() and 0xff) == 100 && (b[1].toInt() and 0xc0) == 64
  }

  /** A household address that isn't this Portal: its own servers trust what comes from itself more. */
  fun mayConnect(address: InetAddress, own: List<InetAddress>): Boolean =
      isHousehold(address) && own.none { it.address.contentEquals(address.address) }

  /** Every address of this Portal. Throws when they can't be listed, so the caller refuses. */
  fun ownAddresses(): List<InetAddress> =
      NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
}

/**
 * Fetches a notification's image or sound from the household only. The host is looked up once
 * and the connection goes only to those of its answers that are household addresses (a home server may
 * also have a public IPv6 one), so a DNS answer that changes afterwards is never used. Redirects are refused; size and total time are capped.
 */
internal object HouseholdFetch {
  private const val CONNECT_TIMEOUT_MS = 3_000L
  private const val BUFFER_BYTES = 8192
  private const val WORKERS = 2
  private const val MAX_WAITING = 4
  private val base by lazy { OkHttpClient() }

  /** Few and bounded: a burst of notifications drops the oldest waiting fetch instead of piling up. */
  private val pool by lazy {
    ThreadPoolExecutor(WORKERS, WORKERS, 10, TimeUnit.SECONDS, ArrayBlockingQueue(MAX_WAITING),
        { r -> Thread(r, "notify-fetch").apply { isDaemon = true } }, ThreadPoolExecutor.DiscardOldestPolicy())
        .apply { allowCoreThreadTimeOut(true) }
  }

  fun execute(block: () -> Unit) = pool.execute { runCatching(block) }

  class NotHousehold : IOException("not a household address")

  /** Blocking. Throws [IOException] for anything refused, too big or too slow. */
  fun bytes(
      url: String,
      maxBytes: Int,
      budgetMs: Long,
      own: () -> List<InetAddress> = NotifySources::ownAddresses,
      allowed: (InetAddress, List<InetAddress>) -> Boolean = NotifySources::mayConnect,
      resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
  ): ByteArray {
    val host = runCatching { URI(url).host }.getOrNull()?.trim('[', ']') ?: throw IOException("no host")
    val self = own()
    val addresses = resolve(host).filter { allowed(it, self) }
    if (addresses.isEmpty()) throw NotHousehold()
    val client = base.newBuilder()
        .dns(ImmichPinnedFetch.PinnedDns(LanUrlPolicy.Target.Pinned(host, addresses)))
        .proxy(Proxy.NO_PROXY)
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .callTimeout(budgetMs, TimeUnit.MILLISECONDS)
        .build()
    client.newCall(Request.Builder().url(url).build()).execute().use { response ->
      if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
      val body = response.body ?: throw IOException("no body")
      if (body.contentLength() > maxBytes) throw IOException("too large")
      val out = ByteArrayOutputStream()
      val buffer = ByteArray(BUFFER_BYTES)
      body.byteStream().use { input ->
        while (true) {
          val n = input.read(buffer)
          if (n < 0) return out.toByteArray()
          if (out.size() + n > maxBytes) throw IOException("too large")
          out.write(buffer, 0, n)
        }
      }
    }
  }
}

/** How a notification picture may be decoded, and what the card says when there is none. Pure. */
internal object NotifyImage {
  /** The card shows it at 80 dp; anything larger is wasted memory. */
  const val MAX_EDGE_PX = 512
  /** Larger originals are refused outright: some formats need memory for the whole picture to decode. */
  const val MAX_SOURCE_PIXELS = 50_000_000L

  /** The `inSampleSize` that brings both edges within [MAX_EDGE_PX], or null for a picture to refuse. */
  fun sampleSize(width: Int, height: Int): Int? {
    if (width <= 0 || height <= 0 || width.toLong() * height > MAX_SOURCE_PIXELS) return null
    var sample = 1
    while ((maxOf(width, height) + sample - 1) / sample > MAX_EDGE_PX) sample *= 2
    return sample
  }

  const val BLOCKED = "Picture blocked"
  const val HIDDEN = "Hidden in kids mode"
  const val FAILED = "Picture didn't load"

  fun problem(error: Throwable?): String = if (error is HouseholdFetch.NotHousehold) BLOCKED else FAILED
}

/** Ends a sound that never ends by itself (a looping ringtone). One at a time; main thread. */
internal class PlaybackLimit(private val later: (Long, () -> Unit) -> Unit) {
  private var turn = 0

  fun start(stop: () -> Unit) {
    val mine = ++turn
    later(MAX_MS) { if (turn == mine) { turn++; stop() } }
  }

  /** The sound is over: the pending stop must not hit the next one. */
  fun end() { turn++ }

  companion object {
    const val MAX_MS = 30_000L
  }
}
