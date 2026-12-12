/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher.jarvis.wake

/**
 * One enrolled household member: [explicit] = the padded rows of their five "Teach Jarvis your voice" takes,
 * [implicit] = the padded rows ([SpeakerAugment.COPIES] per wake, oldest first) of wakes adopted afterwards
 * ([SpeakerProfiles.adopt]). Rows are raw model embeddings; the scorer L2-normalises them. [adopted] counts every wake
 * ever adopted (it seeds the next wake's padding slot, so a replaced row is never re-drawn with the same room).
 * Only embeddings are kept: raw audio never reaches storage.
 */
internal class SpeakerProfile(
    val id: String,
    val name: String,
    val explicit: List<DoubleArray>,
    val implicit: List<DoubleArray> = emptyList(),
    val adopted: Int = 0,
) {
  init {
    require(id.isNotBlank()) { "profile id is blank" }
    require(explicit.isNotEmpty()) { "profile $id has no enrollment" }
    require(implicit.size % SpeakerAugment.COPIES == 0) { "profile $id implicit rows not in whole wakes" }
    require(implicit.size <= SpeakerProfiles.IMPLICIT_CAP * SpeakerAugment.COPIES) { "profile $id over the implicit cap" }
    require(adopted >= implicit.size / SpeakerAugment.COPIES) { "profile $id adopted count too small" }
  }

  /** Every row the scorer averages over. */
  val rows: List<DoubleArray> get() = explicit + implicit

  val implicitWakes: Int get() = implicit.size / SpeakerAugment.COPIES

  fun copy(name: String = this.name, implicit: List<DoubleArray> = this.implicit, adopted: Int = this.adopted) =
      SpeakerProfile(id, name, explicit, implicit, adopted)
}

/** The best-matching person for one probe: their [score], and the second-best person's ([runnerUp], null if alone). */
internal data class SpeakerMatch(val id: String, val score: Double, val runnerUp: Double?, val threshold: Double) {
  val accepted: Boolean get() = score >= threshold
}

/**
 * Everyone enrolled on this Portal, scored against the shared AS-norm [cohort] at the frozen PREREG [threshold].
 * Scoring takes the best-matching person: a wake passes iff any one profile scores at or above the threshold (each
 * profile alone is exactly the validated mean-cosine + AS-norm check). Immutable: every change returns a new value.
 */
internal class SpeakerProfiles(
    val cohort: List<DoubleArray>,
    val threshold: Double,
    val topN: Int,
    val people: List<SpeakerProfile>,
) {
  init {
    require(people.map { it.id }.toSet().size == people.size) { "duplicate profile id" }
  }

  /** One scorer per person, in [people] order (built once: the enrollment-side cohort stats are fixed per person). */
  val scorers: List<SpeakerScorer> = people.map { p ->
    SpeakerScorer(p.rows.mapIndexed { i, r -> unit(r, "${p.id}[$i]") }, cohort, threshold, topN)
  }

  val dim: Int get() = cohort[0].size

  fun person(id: String): SpeakerProfile? = people.firstOrNull { it.id == id }

  /** The best-matching person for raw [embedding], or null when nobody is enrolled. */
  fun match(embedding: FloatArray): SpeakerMatch? {
    if (people.isEmpty()) return null
    val probe = SpeakerScore.l2Normalize(embedding)
    val scores = scorers.map { it.scoreNormalized(probe) }
    val order = scores.indices.sortedByDescending { scores[it] }
    return SpeakerMatch(people[order[0]].id, scores[order[0]], order.getOrNull(1)?.let { scores[it] }, threshold)
  }

  /** [profile] added, or replacing the person with the same id (a re-enrollment starts their adoption afresh). */
  fun with(profile: SpeakerProfile): SpeakerProfiles =
      SpeakerProfiles(cohort, threshold, topN, people.filter { it.id != profile.id } + profile)

  /** The person [id] forgotten ("Forget my voice"). */
  fun without(id: String): SpeakerProfiles = SpeakerProfiles(cohort, threshold, topN, people.filter { it.id != id })

  /**
   * One wake's padded [rows] ([SpeakerAugment.COPIES]) adopted into [id]'s profile: appended, with the oldest adopted
   * wake dropped beyond [IMPLICIT_CAP]. The explicit rows are never touched. Unknown id: unchanged.
   */
  fun adopt(id: String, rows: List<DoubleArray>): SpeakerProfiles {
    require(rows.size == SpeakerAugment.COPIES) { "one wake is ${SpeakerAugment.COPIES} rows" }
    val p = person(id) ?: return this
    val kept = (p.implicit + rows).takeLast(IMPLICIT_CAP * SpeakerAugment.COPIES)
    return SpeakerProfiles(cohort, threshold, topN, people.map { if (it.id == id) p.copy(implicit = kept, adopted = p.adopted + 1) else it })
  }

  /** The padding slot the next adopted wake of [id] uses (after the five explicit takes). */
  fun nextSlot(id: String): Int = SpeakerEnroll.TAKES + (person(id)?.adopted ?: 0)

  companion object {
    /** Adopt only wakes at least this far above the threshold; never adapt on a borderline score. */
    const val IMPLICIT_MARGIN = 2.0
    /** Adopted wakes kept per person; the oldest is replaced beyond this. */
    const val IMPLICIT_CAP = 40

    /** True when [match] is safe to adopt: a clear pass for one person, and no other person also passing. */
    fun adoptable(match: SpeakerMatch): Boolean =
        match.score >= match.threshold + IMPLICIT_MARGIN && (match.runnerUp == null || match.runnerUp < match.threshold)

    private fun unit(row: DoubleArray, what: String): DoubleArray =
        runCatching { SpeakerScore.l2Normalize(row) }.getOrElse { throw IllegalArgumentException("$what: ${it.message}") }
  }
}
