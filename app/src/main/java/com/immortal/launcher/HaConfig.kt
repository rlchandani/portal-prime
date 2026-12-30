/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */

package com.immortal.launcher

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Home Assistant connection + the entities the user pinned to the control widget. Distinct from the
 * existing MQTT integration ([MqttConfig]), which is publish-only (the Portal announces *itself* to
 * HA) — this is the read/control path: HA's REST API with a long-lived access token.
 *
 * Base URL + token are stored in plain SharedPreferences (matching [MqttConfig]/[AlpacaConfig];
 * the app has no encrypted-prefs dependency). The token is a bearer credential — treated like the
 * other secrets: never logged, never hardcoded.
 *
 * Pinned entities are a JSON array of (entity_id, friendly name) so the widget renders toggle tiles
 * without a full entity discovery on every open.
 */
object HaConfig {

  private const val PREFS = "immortal_ha"
  private const val KEY_URL = "base_url"
  private const val KEY_TOKEN = "token"
  private const val KEY_ENTITIES = "entities"
  private const val TAG = "HaConfig"

  /** A pinned controllable entity. [entityId] is HA's id (e.g. "light.kitchen"); [name] is the label. */
  data class Entity(val entityId: String, val name: String)

  private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  /** Base URL without a trailing slash, e.g. "http://homeassistant.local:8123". */
  fun baseUrl(context: Context): String = prefs(context).getString(KEY_URL, "").orEmpty().trimEnd('/')

  fun token(context: Context): String = prefs(context).getString(KEY_TOKEN, "").orEmpty()

  private val mutableRevision = MutableStateFlow(0L)

  /** Bumped on every connection change, so a surface already on screen (Home header, widget) re-reads it. */
  val revision: StateFlow<Long> = mutableRevision.asStateFlow()

  fun setConnection(context: Context, url: String, token: String) {
    prefs(context).edit()
        .putString(KEY_URL, url.trim().trimEnd('/'))
        .putString(KEY_TOKEN, token.trim())
        .apply()
    mutableRevision.value++
  }

  fun isConfigured(context: Context): Boolean =
      baseUrl(context).isNotBlank() && token(context).isNotBlank()

  /** Bearer auth headers for every HA REST call, or empty if not configured. */
  fun authHeaders(context: Context): Map<String, String> {
    val t = token(context)
    if (t.isBlank()) return emptyMap()
    return mapOf("Authorization" to "Bearer $t", "Content-Type" to "application/json")
  }

  // --- pinned entities --------------------------------------------------------

  /** One saved twice counts once: ids are row keys. */
  fun entities(context: Context): List<Entity> =
      SavedRows.read(prefs(context).getString(KEY_ENTITIES, null), ::entity).rows
          .filter { it.entityId.isNotBlank() }.distinctBy { it.entityId }

  private fun entity(o: JSONObject): Entity? =
      if (o.has("id")) Entity(o.optString("id", "").trim(), o.optString("name", "").trim()) else null

  private fun saveEntities(context: Context, entities: List<Entity>, removal: Boolean = false) {
    SavedRows.keepDamaged(prefs(context), KEY_ENTITIES, TAG, ::entity, removal)
    val arr = JSONArray()
    entities.forEach { e -> arr.put(JSONObject().put("id", e.entityId).put("name", e.name)) }
    prefs(context).edit().putString(KEY_ENTITIES, arr.toString()).apply()
  }

  fun addEntity(context: Context, entityId: String, name: String) {
    val clean = entityId.trim()
    if (clean.isBlank()) return
    val current = entities(context)
    if (current.any { it.entityId == clean }) return
    saveEntities(context, current + Entity(clean, name.trim().ifBlank { clean }))
  }

  fun removeEntity(context: Context, entityId: String) {
    val current = entities(context)
    val updated = current.filterNot { it.entityId == entityId.trim() }
    saveEntities(context, updated, removal = updated.size < current.size)
  }
}
