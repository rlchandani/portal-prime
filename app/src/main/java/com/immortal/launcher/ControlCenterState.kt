/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

import androidx.compose.runtime.Immutable
/**
 * Everything a Control Center screen renders, as one immutable snapshot published by
 * [ControlCenter.state] (at most a few times a second). Screens derive rooms/alerts/the car from
 * it with the pure helpers ([CcRooms], [CcAlerts], [CcTeslaCar]); they never mutate it.
 */
@Immutable
internal data class CcUiState(
    val connection: CcConnection = CcConnection(),
    /** HA state with optimistic overrides applied. */
    val entities: Map<String, CcEntity> = emptyMap(),
    /** Entities with a call in flight (tiles show a soft progress ring). */
    val pending: Set<String> = emptySet(),
    /** Last-known entities an open restored that HA hasn't confirmed yet ([CcLastKnown]); never alert sources. */
    val unconfirmed: Set<String> = emptySet(),
    val registry: CcRegistry? = null,
    /** Null until the plan has been looked up; [CcPlan.EMPTY] = no plan yet (editor CTA). */
    val plan: CcPlan? = null,
    val planSource: CcPlanSource = CcPlanSource.NONE,
    val settings: ControlCenterConfig.Settings = ControlCenterConfig.Settings(),
    val toast: CcToast? = null,
    /** Home charging per day this week (recorder statistics), loaded while the Tesla screen shows. */
    val chargeWeek: CcChargeWeek? = null,
    /** Appliances that finished recently: entity id → when (for "Washer is done"). */
    val appliancesDone: Map<String, Long> = emptyMap(),
    /** Dismissed/snoozed alert ids → until (epoch ms). */
    val dismissed: Map<String, Long> = emptyMap(),
    val sceneRun: CcSceneRun? = null,
    val now: Long = 0L,
    /** Bumped by the engine whenever [entities] or [pending] change; equality uses it instead of the map. */
    val entitiesVersion: Long = 0L,
    /** "Dry run · Test plan" while operator test switches are on (see [CcDebugStore]); null normally. */
    val debug: String? = null,
    /**
     * Each floor's plan model, built by the engine off the main thread ([CcPlanModelCache]) while
     * someone looks. Compared by instance ([samePlanModels]): the cache reuses a floor's model while nothing it
     * shows changed, but the models arriving when Control Center becomes visible must still publish.
     */
    val planModels: Map<String, CcPlanModel> = emptyMap(),
    /** Presence and recognitions from the household ([RoomSignals]); fused into [occupancy] by the engine. */
    val signals: CcRoomSignals = CcRoomSignals.NONE,
    /** Who is where, by plan room ([CcOccupancyFusion]); already filtered by [CcPeoplePolicy]. */
    val occupancy: CcOccupancy = CcOccupancy.NONE,
) {
  /**
   * Cheap equality for Compose skipping: the entity map is compared by [entitiesVersion] (the
   * engine reuses the same map instance until it changes) and [now] only to the minute, so a
   * snapshot that changed nothing a screen shows compares equal and its readers skip.
   */
  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is CcUiState) return false
    return entitiesVersion == other.entitiesVersion && minute == other.minute && connection == other.connection &&
        registry === other.registry && plan == other.plan && planSource == other.planSource && settings == other.settings &&
        toast == other.toast && chargeWeek == other.chargeWeek && appliancesDone == other.appliancesDone && dismissed == other.dismissed &&
        sceneRun == other.sceneRun && debug == other.debug && occupancy == other.occupancy && samePlanModels(other)
  }

  /**
   * Found 2026-12-04: when Control Center became visible the models went from none to built while every other field
   * stayed equal, the StateFlow dropped that snapshot, and the overview built its plan inside a frame instead.
   */
  private fun samePlanModels(other: CcUiState): Boolean =
      planModels === other.planModels || (planModels.size == other.planModels.size &&
          planModels.all { (id, model) -> other.planModels[id] === model })

  override fun hashCode(): Int = (entitiesVersion * HASH_PRIME + minute).hashCode()

  /** [now] to the minute — what durations ("open 17 min") and the clock line need. */
  val minute: Long get() = now / MS_PER_MINUTE

  val ready: Boolean get() = plan != null && (entities.isNotEmpty() || connection.phase != CcPhase.CONNECTING)

  fun entity(id: String): CcEntity? = entities[id]

  /**
   * [entities] and the covers and helpers only the registry knows (hidden in Home Assistant, off the plan, or over the
   * subscription's limit), with their class or name and no state: what [CcPolicy.sensitive] looks a scene's members up in.
   */
  val sceneMembers: Map<String, CcEntity> by lazy(LazyThreadSafetyMode.PUBLICATION) {
    entities + registry?.covers.orEmpty().filter { it !in entities }.mapNotNull { id ->
      registry?.classOf(id)?.let { id to CcEntity(id, "", mapOf("device_class" to it)) }
    } + registry?.helpers.orEmpty().filter { it.key !in entities }.mapValues { (id, name) -> CcEntity(id, "", mapOf("friendly_name" to name)) }
  }

  /** Entities grouped by domain, computed once per snapshot (screens ask many times per frame). */
  private val byDomain: Map<String, List<CcEntity>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
    // Sort keys are lowercased once per entity, not on every comparison (this runs per HA update).
    entities.values.groupBy { it.domain }.mapValues { (_, list) ->
      list.map { it.name.lowercase() to it }.sortedBy { it.first }.map { it.second }
    }
  }
  private val activeAlerts: List<CcAlert> by lazy(LazyThreadSafetyMode.PUBLICATION) { computeAlerts() }

  /** Entities of [domain], kids-mode hiding applied. */
  fun ofDomain(domain: String): List<CcEntity> =
      byDomain[domain].orEmpty().let { list -> if (settings.kids) list.filter { !CcPolicy.hidden(it, settings) } else list }

  /** Active alerts (kids mode hides the hidden kinds; criticals always remain). Cached per snapshot. */
  fun alerts(): List<CcAlert> = activeAlerts

  private fun computeAlerts(): List<CcAlert> {
    val roomName: (String) -> String? = { id -> plan?.roomOf(id)?.name ?: registry?.areaName(id) }
    // The car isn't the house: its battery level and doors belong on the Tesla screen, not in alerts.
    val car = registry?.tesla?.all.orEmpty()
    val house = if (car.isEmpty()) entities else entities.filterKeys { it !in car }
    return CcAlerts.active(house, now, settings.warningAfterMin, roomName, appliancesDone)
        .filter { a -> (dismissed[a.id] ?: 0L) < now }
        .filter { a -> unconfirmed.isEmpty() || a.entityId !in unconfirmed }
        .filter { a -> a.severity == CcSeverity.CRITICAL || entities[a.entityId]?.let { !CcPolicy.hidden(it, settings) } != false }
  }

  /** The Alerts screen's active cards, derived once per snapshot ([warm] does it off the main thread). */
  val alertCards: CcAlertCards by lazy(LazyThreadSafetyMode.PUBLICATION) {
    CcAlertRules.cards(alerts(), entities, { id -> plan?.roomOf(id)?.id }, connection.canControl, now, ::ccTime)
  }

  /** The overview's side column, derived once per snapshot ([warm] does it off the main thread). */
  val side: CcSideSlices by lazy(LazyThreadSafetyMode.PUBLICATION) { CcSideSlices.of(this) }

  /**
   * Computes the per-snapshot derivations ([ofDomain] grouping, [alerts], [alertCards], [fahrenheit], [side])
   * now. The engine calls it on its own thread before publishing, so screens reading them on
   * the main thread find them ready instead of building them inside a frame.
   */
  fun warm(): CcUiState {
    byDomain; alerts(); alertCards; fahrenheit; weather; side
    return this
  }

  /** The household alarm panel, when HA has one (and kids mode doesn't hide it). */
  val alarm: CcEntity? get() = ofDomain("alarm_control_panel").firstOrNull()

  val people: List<CcEntity> get() = ofDomain("person")

  val weather: CcEntity? by lazy(LazyThreadSafetyMode.PUBLICATION) { entities.values.firstOrNull { it.domain == "weather" } }

  /** Uses °F when HA reports temperatures in °F. Worked out once per snapshot (asked many times per frame). */
  val fahrenheit: Boolean by lazy(LazyThreadSafetyMode.PUBLICATION) {
    entities.values.firstOrNull { CcKind.of(it) == CcKind.TEMPERATURE }?.unit?.contains("F") == true ||
        entities.values.firstOrNull { it.domain == "weather" }?.attrs?.get("temperature_unit")?.toString()?.contains("F") == true
  }
}

private const val MS_PER_MINUTE = 60_000L
private const val HASH_PRIME = 31L

internal enum class CcPlanSource { NONE, HOME_ASSISTANT, THIS_PORTAL }

/** A short message at the bottom of the screen; [undo] offers the 5 s Undo. */
@Immutable
internal data class CcToast(val id: Long, val text: String, val undo: Boolean = false, val error: Boolean = false)

/**
 * A scene being walked through the house: a soft light visits [rooms] in order over [durationMs]
 * (~10 s), so the household can watch it work. [open] lists what was still open at the start.
 */
@Immutable
internal data class CcSceneRun(
    val sceneId: String,
    val name: String,
    val rooms: List<String>,
    val startedAt: Long,
    val durationMs: Long,
    val open: List<String> = emptyList(),
    val canUndo: Boolean = false,
) {
  fun progress(now: Long): Float = ((now - startedAt).toFloat() / durationMs).coerceIn(0f, 1f)
  fun finished(now: Long): Boolean = now - startedAt >= durationMs

  companion object {
    const val STEP_MS = 1_400L
    const val MIN_MS = 4_000L
    const val MAX_MS = 12_000L

    /** Rooms touched by the scene's members, ordered floor by floor, left to right. */
    fun rooms(plan: CcPlan?, members: List<String>): List<String> {
      if (plan == null) return emptyList()
      return plan.floors.flatMap { f -> f.rooms.filter { r -> r.devices.any { it.entityId in members } }.sortedBy { it.rect.x * 100 + it.rect.y } }
          .map { it.id }
    }

    fun duration(rooms: Int): Long = (rooms * STEP_MS).coerceIn(MIN_MS, MAX_MS)
  }
}
