/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.photosync

import com.immortal.launcher.RemoteCompanionPhotoPolicy
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * The shared-album index one Portal publishes: the photos it holds and the deletions it knows of.
 * Pure data and rules, no Android; every decision photo sync makes is a function in this file.
 *
 * A photo is identified by the SHA-256 of its bytes ([Entry.hash]), so the same photo under two
 * names is one photo. [Entry.seen] is when this Portal first held it (wall clock, ms).
 *
 * A [Tombstone] records that [Tombstone.by] deleted a photo at [Tombstone.at]. Only a [Tombstone.shared]
 * one (made while "share deletions" was on) may delete copies on other Portals, and only copies
 * this Portal has held since before the deletion, so a photo re-added later is never removed.
 */
internal object PhotoSyncIndex {
  const val MAX_ENTRIES = 2_000
  const val MAX_TOMBSTONES = 2_000
  private const val MANY = 20
  const val TOMBSTONE_TTL_MS = 30L * 24 * 60 * 60 * 1000
  private val HASH = Regex("^[0-9a-f]{64}$")
  private val ID = Regex("^[A-Za-z0-9_-]{1,64}$")

  data class Entry(val hash: String, val name: String, val size: Long, val seen: Long)
  data class Tombstone(val hash: String, val at: Long, val by: String, val shared: Boolean)
  data class Index(val entries: List<Entry>, val tombstones: List<Tombstone>)

  fun validHash(hash: String): Boolean = HASH.matches(hash)

  /**
   * A short digest of what matters for convergence: the set of photos held and the set of shared
   * deletions. First-seen times differ per Portal by design, so they are left out: two Portals
   * holding the same photos agree even though each first saw them at a different moment.
   */
  fun digest(index: Index): String {
    val text = index.entries.map { it.hash }.distinct().sorted().joinToString(",") + "|" +
        index.tombstones.filter { it.shared }.map { it.hash }.distinct().sorted().joinToString(",")
    return sha256(text).take(12)
  }

  /**
   * The photos [theirs] holds that this Portal ([self]) should fetch: not held here, and not deleted
   * since the peer got it, by this Portal (shared or not: a Portal never re-downloads what it
   * deleted) or by anyone through a shared deletion.
   */
  fun toFetch(mine: Index, theirs: Index, self: String, nowMs: Long): List<Entry> {
    val held = mine.entries.mapTo(HashSet()) { it.hash }
    val deleted = (mine.tombstones + theirs.tombstones).filter { live(it, nowMs) && (it.shared || it.by == self) }
    return theirs.entries.asSequence()
        .filter { it.hash !in held }
        .filter { e -> deleted.none { t -> t.hash == e.hash && t.at >= e.seen } }
        .distinctBy { it.hash }
        .toList()
  }

  /**
   * The local photos a received shared deletion should remove: only when [deletesOn], only for a
   * deletion made by another Portal, and only for a copy held here since before that deletion.
   */
  fun toTrash(mine: Index, received: List<Tombstone>, self: String, deletesOn: Boolean, nowMs: Long): List<Entry> {
    if (!deletesOn) return emptyList()
    val tombs = received.filter { it.shared && it.by != self && live(it, nowMs) }
    return mine.entries.filter { e -> tombs.any { t -> t.hash == e.hash && t.at > e.seen } }
  }

  /**
   * Beside a list that is sent, and in the saved record: every shared deletion in it was judged first ([tooManyAtOnce],
   * and never a photo whose file is there). Versions up to 1.392 don't have it and ignore it. They also shared photos as
   * deleted that didn't fit in the list or were on missing storage, and passed on such deletions of others.
   */
  const val MARK = "judged"
  const val JUDGED = 1

  fun judged(mark: Any?): Boolean = mark == JUDGED

  /** What an exchange sends of [index]. */
  fun body(index: Index): JSONObject = JSONObject().put(MARK, JUDGED).put("index", encode(index))

  /**
   * The index in a [body] another Portal sent, or null as [decode]. Without the [MARK] no deletion in it counts as shared.
   * One from the future is left out: either clock is wrong, so it can't be compared with when a photo came.
   */
  fun received(body: JSONObject, nowMs: Long): Index? {
    val sent = decode(body.optJSONObject("index")) ?: return null
    val theirs = sent.copy(tombstones = sent.tombstones.filter { it.at <= nowMs + PhotoSyncClock.JUMP_MS })
    return if (judged(body.opt(MARK))) theirs else theirs.copy(tombstones = notShared(theirs.tombstones))
  }

  fun notShared(tombstones: List<Tombstone>): List<Tombstone> = tombstones.map { it.copy(shared = false) }

  /**
   * Whether [lost] of [before] photos gone in one scan look like missing storage and not like deleting: all of them, or
   * more than half of at least [MANY]. Such a deletion is never shared. Waiting would prove nothing: storage can be
   * missing for days.
   */
  fun tooManyAtOnce(lost: Int, before: Int): Boolean =
      lost > 0 && (lost >= before || (before >= MANY && lost * 2 > before))

  /**
   * The tombstones to keep after an exchange: ours, plus other Portals' shared ones (so a deletion
   * reaches a Portal that was offline when it happened), newest per (hash, by), expired dropped,
   * and none for a photo held here that was added after it (a re-added photo supersedes it).
   */
  fun mergeTombstones(mine: Index, received: List<Tombstone>, nowMs: Long): List<Tombstone> {
    val seenHere = mine.entries.associate { it.hash to it.seen }
    return (mine.tombstones + received.filter { it.shared })
        .filter { live(it, nowMs) }
        .filter { t -> seenHere[t.hash]?.let { it < t.at } ?: true }
        .groupBy { it.hash to it.by }
        .map { (_, same) -> same.maxBy { it.at } }
        .sortedByDescending { it.at }
        .take(MAX_TOMBSTONES)
  }

  /**
   * The name to save an incoming photo under: its own name, or "name (2).ext", "name (3).ext"…
   * when that name is taken by a different photo. Null when no free name exists within [maxTries].
   */
  fun freeName(name: String, taken: (String) -> Boolean, maxTries: Int = 50): String? {
    if (!taken(name)) return name
    val dot = name.lastIndexOf('.')
    val stem = if (dot > 0) name.substring(0, dot) else name
    val ext = if (dot > 0) name.substring(dot) else ""
    for (n in 2..maxTries) {
      val candidate = "$stem ($n)$ext"
      if (candidate.length <= 128 && !taken(candidate)) return candidate
    }
    return null
  }

  private fun live(t: Tombstone, nowMs: Long) = nowMs - t.at <= TOMBSTONE_TTL_MS

  // ---- Wire codec (compact keys; every field validated on the way in) ----------------------------

  fun encode(index: Index): JSONObject = JSONObject()
      .put("e", JSONArray().apply {
        index.entries.take(MAX_ENTRIES).forEach { put(JSONArray().put(it.hash).put(it.name).put(it.size).put(it.seen)) }
      })
      .put("x", JSONArray().apply {
        index.tombstones.take(MAX_TOMBSTONES).forEach {
          put(JSONArray().put(it.hash).put(it.at).put(it.by).put(if (it.shared) 1 else 0))
        }
      })

  /** The index in [json], or null when it is malformed, oversized or holds an invalid record. */
  fun decode(json: JSONObject?): Index? {
    if (json == null) return null
    val e = json.optJSONArray("e") ?: return null
    val x = json.optJSONArray("x") ?: return null
    if (e.length() > MAX_ENTRIES || x.length() > MAX_TOMBSTONES) return null
    val entries = ArrayList<Entry>(e.length())
    for (i in 0 until e.length()) {
      val a = e.optJSONArray(i) ?: return null
      val hash = a.optString(0); val name = a.optString(1)
      val size = a.optLong(2, -1); val seen = a.optLong(3, -1)
      if (!validHash(hash) || !RemoteCompanionPhotoPolicy.validName(name) ||
          size !in 1..RemoteCompanionPhotoPolicy.MAX_BYTES.toLong() || seen < 0) return null
      entries += Entry(hash, name, size, seen)
    }
    val tombstones = ArrayList<Tombstone>(x.length())
    for (i in 0 until x.length()) {
      val a = x.optJSONArray(i) ?: return null
      val hash = a.optString(0); val at = a.optLong(1, -1); val by = a.optString(2); val shared = a.optInt(3, -1)
      if (!validHash(hash) || at < 0 || !ID.matches(by) || shared !in 0..1) return null
      tombstones += Tombstone(hash, at, by, shared == 1)
    }
    return Index(entries, tombstones)
  }

  internal fun sha256(text: String): String =
      MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
