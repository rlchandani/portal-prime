/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.immortal.launcher

/**
 * How the Tools library lays its groups into rows (owner-approved 2026-12-04). A group that has
 * at least a full row of tools gets its own heading and rows. Neighbouring groups that are each
 * smaller than a row share one row, side by side under their own headings, while their tools fit
 * in [columns] — so Discover (2) and Advanced (1) fill one row of four instead of two half rows.
 */
internal object ToolsLibraryRows {
    sealed interface Block<T> {
        data class Group<T>(val section: String, val members: List<T>) : Block<T>
        data class Shared<T>(val groups: List<Pair<String, List<T>>>) : Block<T>
    }

    fun <T> pack(sections: List<Pair<String, List<T>>>, columns: Int): List<Block<T>> {
        val out = mutableListOf<Block<T>>()
        var run = mutableListOf<Pair<String, List<T>>>()
        fun flush() {
            when (run.size) {
                0 -> Unit
                1 -> out += Block.Group(run[0].first, run[0].second)
                else -> out += Block.Shared(run.toList())
            }
            run = mutableListOf()
        }
        for (section in sections.filter { it.second.isNotEmpty() }) {
            val small = columns > 1 && section.second.size < columns
            if (!small) { flush(); out += Block.Group(section.first, section.second); continue }
            if (run.sumOf { it.second.size } + section.second.size > columns) flush()
            run += section
        }
        flush()
        return out
    }

    /**
     * A group's cards as grid cells plus a stretched last row (owner-approved mock: Everyday's last
     * three span the width). Two or more leftover cards share the row by weight; a lone leftover
     * stays a grid cell, so a single search hit never becomes a full-width bar.
     */
    fun <T> stretchLastRow(members: List<T>, columns: Int): Pair<List<T>, List<T>> {
        val leftover = if (columns > 1) members.size % columns else 0
        if (leftover < 2) return members to emptyList()
        return members.dropLast(leftover) to members.takeLast(leftover)
    }
}
