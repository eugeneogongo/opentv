/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.channels

/**
 * Which guide rows get their programmes read into memory.
 *
 * Every row of the guide is a channel, and every channel is cheap: a name, a logo URL, a few ids.
 * Its programmes are not — a day of them, titles and descriptions included, is the bulk of the
 * guide's memory. "All channels" on a 6,000-channel provider held every programme of the day for
 * every channel (300,000 of them, twice over while a Refresh rebuilt the list) and a TV stick's
 * heap ran out (0.15.2).
 *
 * Every list loads programmes only for the rows on screen plus a margin either side, in pages so
 * that moving one row does not re-read the guide. A category is not an exception: loading hundreds
 * of off-screen channels still delays startup and repeats work during an XML refresh.
 * The highlighted row is always loaded too, so the info pane, the channel menu and
 * "Record what's on now" never see an empty row.
 */
object GuideLoadWindow {

    /** Rows per page; the loaded range only moves when the viewport crosses a page boundary. */
    const val PAGE_ROWS = 50

    /** Rows read ahead of the viewport in each direction, so a d-pad scroll lands on filled rows. */
    const val MARGIN_ROWS = 50

    /** The rows to load: a contiguous [range], plus one [pinned] row outside it (-1 when none). */
    data class Load(val range: IntRange, val pinned: Int = -1) {
        operator fun contains(index: Int): Boolean = index in range || index == pinned

        /** Every loaded index, in order. */
        fun indices(): List<Int> = buildList {
            if (pinned >= 0 && pinned < range.first) add(pinned)
            addAll(range)
            if (pinned > range.last) add(pinned)
        }

        val size: Int get() = (if (range.isEmpty()) 0 else range.last - range.first + 1) + (if (pinned >= 0) 1 else 0)
    }

    /**
     * The rows to load for a list of [size] rows whose visible rows are [firstVisible]..[lastVisible],
     * with [pinnedIndex] the highlighted row (-1 for none).
     */
    fun load(firstVisible: Int, lastVisible: Int, size: Int, pinnedIndex: Int = -1): Load {
        if (size <= 0) return Load(IntRange.EMPTY)
        val last = size - 1
        // The viewport can be stale for a moment (the list just changed under it): clamp, never fail.
        val first = firstVisible.coerceIn(0, last)
        val end = lastVisible.coerceIn(first, last)
        val fromPage = (first - MARGIN_ROWS).coerceAtLeast(0) / PAGE_ROWS
        val toPage = (end + MARGIN_ROWS).coerceAtMost(last) / PAGE_ROWS
        val range = (fromPage * PAGE_ROWS)..((toPage + 1) * PAGE_ROWS - 1).coerceAtMost(last)
        val pinned = pinnedIndex.takeIf { it in 0..last && it !in range } ?: -1
        return Load(range, pinned)
    }
}
