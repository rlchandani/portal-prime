/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * What the Home Routines widget shows, read in one go. [doc] is null when the stored document is
 * unreadable: that is not the same as having no routines, and the widget says so.
 */
internal data class RoutinesHomeRead(val doc: RoutineDoc?, val runs: Map<String, RoutineRun>, val now: Long) {
  val routines: List<Routine> get() = doc?.routines.orEmpty()

  companion object {
    fun read(repo: RoutineRepository): RoutinesHomeRead {
      val doc = try {
        repo.docOrThrow()
      } catch (_: RoutineRepository.Unreadable) {
        null
      }
      return RoutinesHomeRead(doc, repo.runs(), repo.clock.nowLocalMs())
    }

    /** Headline and hint when there is nothing to list; null when routines are listed. */
    fun emptyCopy(read: RoutinesHomeRead): Pair<String, String>? = when {
      read.doc == null -> "Couldn't read routines" to "Nothing was deleted"
      read.doc.routines.isEmpty() -> "No routines yet" to "Make one in Portal Toolkit on your phone"
      else -> null
    }
  }
}
