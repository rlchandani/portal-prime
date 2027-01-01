/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher.settings

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * A coherent group of [SettingSpec]s over one config snapshot type `S` (e.g. the screensaver or the
 * calendar). A domain is the unit of remote exposure and on-device rendering. It folds its specs
 * three ways:
 *  - [flatJson] — the flat `{key:value}` wire payload (what the legacy `Fleet*` serializers emit;
 *    the façades delegate here so existing tests stay green).
 *  - [schemaJson] — the generic, self-describing schema (controls + metadata) a renderer builds from.
 *  - [apply] — a partial, validated write: each present key is applied through its spec, then
 *    [onApplied] fires ONCE with the set of applied keys (so a domain's side effects — reaffirming
 *    the dream, reconnecting MQTT, etc. — run a single time per batch, not per key).
 */
class SettingsDomain<S>(
    val id: String,
    val title: String,
    val load: (Context) -> S,
    val specs: List<SettingSpec<S>>,
    /** Optional `controlKey -> sub-group label`, so a renderer can break a long list into sections. */
    val sections: Map<String, String> = emptyMap(),
    /** Optional factory for a fresh, all-defaults snapshot — lets the schema advertise each
     *  control's `default` so a client can offer "reset to defaults". */
    val defaults: (() -> S)? = null,
    /** When true, the on-device renderer batches edits behind an explicit Apply (e.g. MQTT). */
    val explicitApply: Boolean = false,
    /** Opt-in request source; bind [load] to this source's load for identical native/remote reads. */
    val schemaSnapshotSource: SettingsSnapshotSource<S>? = null,
    val onApplied: (Context, Set<String>) -> Unit = { _, _ -> },
    /**
     * Keys only someone at the Portal may change: the phone remote's writes skip them ([applyFromRemote]). For
     * controls that open this room's camera without a tap (drop-ins that join on their own).
     */
    val portalOnlyKeys: Set<String> = emptySet(),
    /** Switches only someone at the Portal may turn on (this room's microphone); the phone remote may turn them off. */
    val portalOnlyToTurnOn: Set<String> = emptySet(),
    /**
     * The reverse: why whoever stands at this Portal may not make this change now (kids mode), or null. With an empty body:
     * whether anything may be changed at all. Only [applyHere] asks; the paired phone and household sync are not held up.
     */
    val keptFromHere: (Context, JSONObject) -> String? = { _, _ -> null },
    /** Keys of this household change that this Portal doesn't take now. Sync offers them again ([SettingsSyncCatalog.apply]). */
    val keptFromSync: (Context, JSONObject) -> Set<String> = { _, _ -> emptySet() },
) {
  /** A change made at this Portal. Every screen here writes through this; what [keptFromHere] refuses changes nothing. */
  fun applyHere(c: Context, body: JSONObject): Set<String> =
      synchronized(this) { if (keptFromHere(c, body) != null) emptySet() else apply(c, body) }

  /**
   * A phone-remote write (settings, a snapshot or a scene): [portalOnlyKeys], and turning on a [portalOnlyToTurnOn]
   * switch, are refused (reported, not applied); everything else applies. One lock, so a switch turned off here
   * between the check and the write can't be turned back on.
   */
  fun applyFromRemote(c: Context, body: JSONObject): Pair<Set<String>, Set<String>> = synchronized(this) {
    val refused = (portalOnlyKeys.filter { body.has(it) } + turnsOn(c, body)).toSet()
    if (refused.isEmpty()) return@synchronized apply(c, body) to emptySet<String>()
    val allowed = JSONObject(body.toString()).apply { refused.forEach { remove(it) } }
    apply(c, allowed) to refused
  }

  /** The [portalOnlyToTurnOn] keys [body] would switch on: anything but a plain off, unless it is on already. */
  private fun turnsOn(c: Context, body: JSONObject): List<String> {
    val asked = portalOnlyToTurnOn.filter { body.has(it) && body.opt(it).toString().trim().lowercase() != "false" }
    if (asked.isEmpty()) return asked
    val current = flatJson(c)
    return asked.filter { current.opt(it) != true }
  }

  /** Text settings holding a password, key or private link: their values must not leave this Portal. */
  fun privateKeys(): Set<String> =
      specs.filterIsInstance<StringSpec<S>>().filter { it.secret || it.mask != null }.mapTo(HashSet()) { it.key }

  internal fun stringKeys(): Set<String> = specs.filterIsInstance<StringSpec<S>>().mapTo(HashSet()) { it.key }

  /** The flat legacy wire payload — every spec's current value. Pure over the snapshot. */
  fun flatJson(s: S): JSONObject {
    val out = JSONObject()
    specs.forEach { it.putValue(out, s) }
    return out
  }

  fun flatJson(c: Context): JSONObject = flatJson(load(c))

  /** Hidden controls are included only for explicit validation, never ordinary UI rendering. */
  fun schemaJson(c: Context, includeInactive: Boolean = false): JSONObject =
      schemaJson(c, load(c), includeInactive)

  internal fun schemaJson(c: Context, request: SettingsSchemaRequest,
      includeInactive: Boolean = false): JSONObject {
    val source = schemaSnapshotSource
    return schemaJson(c, if (source != null) request.load(source) else load(c), includeInactive)
  }

  /**
   * The schema answering a write of [submitted]. A masked value the client itself just sent, and
   * which is now stored, comes back in full: clients confirm a save by comparing the two, and it
   * tells them nothing they did not already know.
   */
  fun schemaJsonAfterWrite(c: Context, submitted: JSONObject): JSONObject {
    val s = load(c)
    val schema = schemaJson(c, s, includeInactive = false)
    val controls = schema.getJSONArray("controls")
    for (index in 0 until controls.length()) {
      val control = controls.getJSONObject(index)
      val spec = specs.firstOrNull { it.key == control.getString("key") } as? StringSpec<S> ?: continue
      val sent = submitted.opt(spec.key) as? String ?: continue
      if (spec.mask != null && sent.trim() == spec.get(s)) control.put("value", spec.get(s))
    }
    return schema
  }

  private fun schemaJson(c: Context, s: S, includeInactive: Boolean): JSONObject {
    val defJson = defaults?.let { flatJson(it()) }
    val controls = JSONArray()
    specs.forEach { spec ->
      if (includeInactive || spec.visibleWhen(c, s))
          spec.metaJson(c, s)?.let { meta ->
            meta.put("tier", if (SettingsPresentation.isAdvanced(id, spec.key)) "advanced" else "everyday")
            meta.put("shortHelp", SettingsPresentation.conciseHelp(id, spec.key, meta.optString("help")))
            meta.optJSONArray("options")?.let { options ->
              for (index in 0 until options.length()) {
                val option = options.getJSONObject(index)
                option.put("tier", if (SettingsPresentation.isAdvancedOption(
                    id, spec.key, option.getString("value"))) "advanced" else "everyday")
              }
            }
            sections[spec.key]?.let { meta.put("section", it) }
            if (defJson != null && defJson.has(spec.key)) meta.put("default", defJson.get(spec.key))
            controls.put(meta)
          }
    }
    return JSONObject().put("id", id).put("title", title).put("controls", controls)
  }

  /**
   * Apply every present key, then fire [onApplied] once. Returns the set of applied keys. Serialized
   * per-domain so two concurrent applies (two remote clients, or remote + on-device) can't interleave
   * their writes or have the post-apply read-back reflect a different writer's half-applied state.
   */
  fun apply(c: Context, body: JSONObject): Set<String> =
      synchronized(this) {
        val applied = applyValues(c, body)
        if (applied.isNotEmpty()) onApplied(c, applied)
        applied
      }

  /**
   * Removes the stored secret [key]. In [apply] a blank secret means "unchanged", because clients never see the value;
   * only a form on this Portal that was filled with it can tell that somebody emptied it on purpose.
   */
  fun clearSecret(c: Context, key: String): Boolean =
      synchronized(this) {
        val spec = specs.filterIsInstance<StringSpec<S>>().firstOrNull { it.secret && it.key == key }
            ?: return@synchronized false
        spec.set(c, "")
        valuesApplied?.invoke(c, id, setOf(key))
        changes.tryEmit(id)
        onApplied(c, setOf(key))
        true
      }

  /**
   * Apply every present key WITHOUT firing [onApplied]. For callers that already run their own
   * side effects (e.g. `FleetScreensaver.apply`, whose route handlers call `afterScreensaverApply`
   * themselves) — delegating their value writes here unifies the spec definitions without
   * double-firing the domain's hook. Most callers want [apply].
   */
  fun applyValues(c: Context, body: JSONObject): Set<String> =
      synchronized(this) {
        val applied = LinkedHashSet<String>()
        specs.forEach { if (it.applyFrom(c, body)) applied.add(it.key) }
        if (applied.isNotEmpty()) {
          valuesApplied?.invoke(c, id, applied)
          changes.tryEmit(id)
        }
        applied
      }

  companion object {
    /**
     * Observes every registry write (on-device, phone remote, fleet, and sync's own applies) after
     * the values are stored. Household settings sync installs it to notice local changes; it must
     * only hand off (it runs on the writer's thread, inside the domain lock).
     */
    @Volatile
    internal var valuesApplied: ((Context, String, Set<String>) -> Unit)? = null

    /**
     * The id of every domain a write just landed in, from any writer. Open Settings pages collect it so a phone,
     * fleet or sync write shows at once; only "immortal" was observed and the rest waited for a resume (2026-12-05).
     * Never suspends the writer (buffered, oldest dropped).
     */
    internal val changes = kotlinx.coroutines.flow.MutableSharedFlow<String>(
        extraBufferCapacity = 32, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
  }
}

/**
 * The single registry of every settings domain — the one source of truth the persistence layer,
 * the on-device settings UI, and the phone-remote PWA all read from. Domains are registered in
 * [SettingsDomains].
 */
object SettingsRegistry {
  val domains: List<SettingsDomain<*>>
    get() = SettingsDomains.all

  fun domain(id: String): SettingsDomain<*>? = domains.firstOrNull { it.id == id }

  /** Every domain's schema, for a client that renders all settings generically. */
  fun schemaJson(c: Context): JSONObject = schemaJson(c, domains)

  internal fun schemaJson(c: Context, domains: List<SettingsDomain<*>>,
      includeInactive: Boolean = false): JSONObject {
    val request = SettingsSchemaRequest(c)
    val arr = JSONArray()
    domains.forEach { arr.put(it.schemaJson(c, request, includeInactive)) }
    return JSONObject().put("domains", arr)
  }

  /** Apply a body to one domain by id; null if no such domain. */
  fun apply(c: Context, domainId: String, body: JSONObject): Set<String>? =
      domain(domainId)?.apply(c, body)

  /** The phone remote's apply: (applied, refused-as-portal-only); null if no such domain. */
  fun applyFromRemote(c: Context, domainId: String, body: JSONObject): Pair<Set<String>, Set<String>>? =
      domain(domainId)?.applyFromRemote(c, body)
}
