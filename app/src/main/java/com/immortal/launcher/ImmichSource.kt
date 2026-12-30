/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.util.Log
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONArray
import org.json.JSONObject

/**
 * A photo source backed by a self-hosted [Immich](https://immich.app) server — the most
 * requested screensaver source. Lists image *preview* URLs (and, when the "Play videos" setting
 * is on, video *playback* URLs) for a chosen album (or the whole library); the screensaver then
 * fetches each through the shared remote path, sending the same `x-api-key` header (see
 * [authHeaders]).
 *
 * Verified against Immich **v2.5.2** and **v3.0.1**:
 *  - auth: header `x-api-key: <key>` (no key → 401)
 *  - albums (picker): `GET  /api/albums`          → `[{id, albumName, assetCount}]`
 *  - assets:        `POST /api/search/metadata`   → `{assets: {items: [{id, type}], nextPage}}`,
 *    filtered by `albumIds` for a single album or unfiltered for the whole library. (Immich 3.0
 *    dropped the `assets` array that `GET /api/albums/{id}` used to embed, so both paths now go
 *    through search — see #135.)
 *  - image bytes:   `GET  /api/assets/{id}/thumbnail?size=preview` → JPEG sized to the screen
 *  - video stream:  `GET  /api/assets/{id}/video/playback` → the (server-transcoded) clip
 *
 * Everything is best-effort: any failure returns null and the caller falls back to the default
 * feed, so the frame is never blank — but every failure is logged under [TAG], because a silent
 * fallback is undiagnosable from a user report (issue #142).
 */
object ImmichSource {
  private const val TAG = "ImmortalImmich"
  private const val MAX_SEARCH_PAGES = 100
  private const val PAGE_SIZE = PhotoTurns.IMMICH_PAGE

  /** A library album, for the connection picker. */
  data class Album(val id: String, val name: String, val count: Int)

  /** One playable asset: a preview-image URL, or a video-playback URL when [isVideo]. */
  data class Media(val url: String, val isVideo: Boolean)

  /** Header(s) every Immich request (including image downloads) must carry. */
  fun authHeaders(apiKey: String): Map<String, String> = mapOf("x-api-key" to apiKey.trim())

  /** Normalise a user-entered base URL to `scheme://host:port` with no trailing slash or /api. */
  fun normalizeBase(raw: String): String {
    var s = raw.trim().trimEnd('/')
    if (s.endsWith("/api", ignoreCase = true)) s = s.dropLast(4)
    return s
  }

  /** The preview-image URL for an asset (sized to the screen; ~150KB JPEG). */
  fun previewUrl(base: String, assetId: String): String =
      "${normalizeBase(base)}/api/assets/$assetId/thumbnail?size=preview"

  /** The streaming-playback URL for a video asset (the server transcodes as needed). */
  fun playbackUrl(base: String, assetId: String): String =
      "${normalizeBase(base)}/api/assets/$assetId/video/playback"

  /** Confirm the server is reachable and the key is valid (`GET /api/users/me` → 200). */
  fun testConnection(base: String, apiKey: String): Boolean =
      runCatching {
            httpGet("${normalizeBase(base)}/api/users/me", authHeaders(apiKey)) != null
          }
          .getOrDefault(false)

  /** List uniquely identified albums for the picker. Null on request or document failure. */
  fun listAlbums(base: String, apiKey: String, maxBytes: Int = PhotoSourceHttp.MAX_METADATA_BYTES): List<Album>? =
      runCatching {
            parseAlbums(httpGet("${normalizeBase(base)}/api/albums", authHeaders(apiKey), maxBytes) ?: return null)
          }
          .onFailure { Log.w(TAG, "album list failed", it) }
          .getOrNull()

  /** The uniquely identified albums in an `/api/albums` reply. Throws on a malformed document. */
  internal fun parseAlbums(body: String): List<Album> {
    val arr = JSONArray(body)
    return buildList {
      val seen = HashSet<String>()
      for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val id = o.opt("id") as? String ?: continue
        if (id.isBlank() || !seen.add(id)) continue
        add(Album(id, o.optString("albumName", "Album"), o.optInt("assetCount", 0)))
      }
    }
  }

  /**
   * Playable media for [albumId] (or the whole library when null/blank), capped at [cap] items:
   * preview URLs for images, playback URLs for videos when [includeVideo] is on (the "Play
   * videos" setting — videos stream through the same auth'd remote path). Null on failure;
   * [onSkipped] reports a page that could not be read.
   */
  fun listMedia(
      base: String,
      apiKey: String,
      albumId: String?,
      includeVideo: Boolean = false,
      cap: Int = 1000,
      onSkipped: () -> Unit = {},
  ): List<Media>? =
      runCatching {
            val search = Search(normalizeBase(base), authHeaders(apiKey), albumId?.takeIf { it.isNotBlank() }, includeVideo)
            media(search, searchAssets(search, cap, onSkipped).assets)
          }
          .onFailure { Log.w(TAG, "media list failed (album=${albumId ?: "library"})", it) }
          .getOrNull()

  /**
   * The frame's list: what [listMedia] gives, and for a bigger library one more page, another one each [day]
   * ([onTurn]). When only that page can't be read, [onSkipped] says so and the first photos stay.
   */
  internal fun listInTurns(
      base: String,
      apiKey: String,
      albumId: String?,
      includeVideo: Boolean = false,
      day: Long = PhotoTurns.today(),
      onSkipped: () -> Unit = {},
      onTurn: (Long) -> Unit = {},
  ): List<Media>? =
      runCatching {
            val search = Search(normalizeBase(base), authHeaders(apiKey), albumId?.takeIf { it.isNotBlank() }, includeVideo)
            val first = searchAssets(search, PAGE_SIZE, onSkipped)
            media(search, if (first.more) first.assets + turnPage(search, first, day, onSkipped, onTurn) else first.assets)
          }
          .onFailure { Log.w(TAG, "media list failed (album=${albumId ?: "library"})", it) }
          .getOrNull()

  private fun media(search: Search, assets: List<Pair<String, Boolean>>): List<Media> {
    if (assets.isEmpty()) Log.w(TAG, "search returned no assets (album=${search.albumId ?: "library"})")
    return assets.map { (id, isVideo) ->
      Media(if (isVideo) playbackUrl(search.base, id) else previewUrl(search.base, id), isVideo)
    }
  }

  private fun turnPage(search: Search, first: Found, day: Long, onSkipped: () -> Unit,
      onTurn: (Long) -> Unit): List<Pair<String, Boolean>> {
    val started = System.nanoTime()
    return try {
      val from = maxOf(2, first.lastPage)
      // A page of one asset is enough to see whether the page of 1000 starting there has any.
      val last = PhotoTurns.lastPage(from) { page -> items(search, size = 1, page = (page - 1) * PAGE_SIZE + 1).length() > 0 }
      val page = PhotoTurns.page(day, from, last)
      assetsFrom(items(search, PAGE_SIZE, page), PAGE_SIZE, search.includeVideo, first.seen).also {
        onTurn(day)
        Log.i(TAG, "photo turns: page $page of $last, ${it.size} more, read in ${(System.nanoTime() - started) / 1_000_000} ms")
      }
    } catch (e: Exception) {
      PhotoSourceWork.checkpoint() // A cancelled read ends here instead of counting as a missing page.
      Log.w(TAG, "photo turns: the page of the day could not be read (${e.javaClass.simpleName})")
      onSkipped()
      emptyList()
    }
  }

  /** The assets on a page; throws when it can't be read. */
  private fun items(search: Search, size: Int, page: Int): JSONArray {
    PhotoSourceWork.checkpoint()
    val body = searchPage(search, size, page) ?: throw java.io.IOException("Immich page unavailable")
    return JSONObject(body).getJSONObject("assets").getJSONArray("items")
  }

  private fun searchPage(search: Search, size: Int, page: Int): String? {
    val req = JSONObject().put("size", size).put("page", page)
    if (!search.includeVideo) req.put("type", "IMAGE")
    if (search.albumId != null) req.put("albumIds", JSONArray().put(search.albumId))
    return httpPostJson("${search.base}/api/search/metadata", search.headers, req.toString())
  }

  private class Search(val base: String, val headers: Map<String, String>, val albumId: String?, val includeVideo: Boolean)

  /** [more]: the library goes on after [lastPage], the last page read, or in the middle of it. */
  private class Found(val assets: List<Pair<String, Boolean>>, val seen: MutableSet<String>, val lastPage: Int, val more: Boolean)

  /**
   * Asset (id, isVideo) pairs via the paged `POST /api/search/metadata` endpoint. When an album
   * is given the search is filtered to that album (`albumIds`), otherwise it covers the whole
   * library. This one path replaces the old album `GET /api/albums/{id}` embed, which stopped
   * returning an `assets` array in Immich 3.0 (#135). Images only searches keep the server-side
   * `type: IMAGE` filter; with videos the type filter is dropped and IMAGE/VIDEO are
   * accepted client-side, preserving the library's natural ordering.
   */
  private fun searchAssets(search: Search, cap: Int, onSkipped: () -> Unit): Found {
    val out = ArrayList<Pair<String, Boolean>>()
    val seen = HashSet<String>()
    var page = 1
    var lastPage = 1
    var more = false
    var pagesFetched = 0
    while (out.size < cap && pagesFetched < MAX_SEARCH_PAGES) {
      PhotoSourceWork.checkpoint()
      pagesFetched++
      more = false
      lastPage = page
      val body = searchPage(search, PAGE_SIZE, page)
      if (body == null) { onSkipped(); break }
      val assets = JSONObject(body).optJSONObject("assets") ?: break
      val items = assets.optJSONArray("items") ?: break
      if (items.length() == 0) break
      out.addAll(assetsFrom(items, cap - out.size, search.includeVideo, seen))
      // The cap can fall in the middle of a later page, when an earlier one held assets we don't show.
      more = page > 1 && out.size >= cap
      val next = assets.opt("nextPage")
      if (next == null || next == JSONObject.NULL) break
      val nextPage = (next as? String)?.toIntOrNull() ?: (next as? Int) ?: break
      if (nextPage <= page) break
      more = true
      page = nextPage
    }
    return Found(out, seen, lastPage, more)
  }

  private fun assetsFrom(
      assets: JSONArray,
      limit: Int,
      includeVideo: Boolean,
      seen: MutableSet<String>,
  ): List<Pair<String, Boolean>> {
    val out = ArrayList<Pair<String, Boolean>>()
    var i = 0
    while (i < assets.length() && out.size < limit) {
      val o = assets.optJSONObject(i++) ?: continue
      val isVideo = when (o.optString("type")) {
        "IMAGE" -> false
        "VIDEO" -> if (includeVideo) true else continue
        else -> continue
      }
      val id = o.opt("id") as? String ?: continue
      if (id.isBlank()) continue
      if (seen.add(id)) out.add(id to isVideo)
    }
    return out
  }

  // --- HTTP (mirrors the app's other best-effort fetchers) --------------------
  private fun httpGet(
      spec: String,
      headers: Map<String, String>,
      maxBytes: Int = PhotoSourceHttp.MAX_METADATA_BYTES,
  ): String? {
    val c = PhotoSourceRedirects.open(spec, headers, readTimeoutMs = 10000,
        opened = { PhotoSourceWork.track(it) })
    try {
      return if (c.responseCode in 200..299) PhotoSourceHttp.readText(c, maxBytes)
      else null.also { logHttpFailure("GET", spec, c) }
    } finally {
      runCatching { c.disconnect() }
    }
  }

  private fun httpPostJson(spec: String, headers: Map<String, String>, json: String): String? {
    val c = PhotoSourceRedirects.open(spec, headers,
        opened = { PhotoSourceWork.track(it) }, configure = {
          it.requestMethod = "POST"
          it.doOutput = true
          it.setRequestProperty("Content-Type", "application/json")
          it.outputStream.use { output -> output.write(json.toByteArray(Charsets.UTF_8)) }
        })
    try {
      return if (c.responseCode in 200..299) PhotoSourceHttp.readText(c)
      else null.also { logHttpFailure("POST", spec, c) }
    } finally {
      runCatching { c.disconnect() }
    }
  }

  /** A rejected request is the one clue a user report can carry — keep the server's own words. */
  private fun logHttpFailure(method: String, spec: String, c: HttpURLConnection) {
    val detail =
        runCatching {
          c.errorStream?.reader(Charsets.UTF_8)?.use { reader ->
            // Read a diagnostic prefix, never buffer an arbitrary error body.
            val chars = CharArray(300)
            val count = reader.read(chars)
            if (count > 0) String(chars, 0, count) else null
          }
        }
            .getOrNull()
    Log.w(TAG, "$method $spec -> HTTP ${c.responseCode}${detail?.let { ": $it" } ?: ""}")
  }
}
