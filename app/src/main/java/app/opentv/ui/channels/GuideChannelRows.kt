/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.channels

import app.opentv.data.db.GuideChannelIndex
import app.opentv.data.model.Channel
import app.opentv.data.model.shownName
import app.opentv.player.PlaybackQueue
import app.opentv.data.repo.distinctByQuality
import app.opentv.diagnostics.CopyPicker
import app.opentv.diagnostics.DiagnosticsRepository
import app.opentv.diagnostics.StreamStrength
import app.opentv.ui.ChannelsViewModel.Row

internal data class GuideChannelSlot(
    val key: Any,
    val members: List<GuideChannelIndex>,
    val primary: GuideChannelIndex,
    val variantIds: List<Long>,
)

internal fun guideChannelSlots(
    channels: List<GuideChannelIndex>,
    merged: Boolean,
    picks: Map<Long, StreamStrength>,
): List<GuideChannelSlot> {
    val groups = channels.groupBy { if (merged) it.groupKey.ifEmpty { it.id } else it.id }
    return groups.values.map { members ->
        val sorted = if (merged) members.sortedWith(
            compareByDescending<GuideChannelIndex> { it.qualityRank }
                .thenByDescending { CopyPicker.sortWeight(picks[it.id]) },
        ) else members
        val variants = if (merged) sorted.distinctBy { "${it.qualityRank}|${it.qualityLabel.lowercase()}" } else sorted
        val first = variants.first()
        val primary = if (merged && variants.any { it.id in picks }) {
            val copies = distinctByQuality(variants.map { it.navigationChannel(includeGuide = true) })
            val chosen = DiagnosticsRepository.preferredAmong(copies.first(), copies, picks)
            variants.first { it.id == chosen.id }
        } else first
        val key = if (primary.groupKey.isEmpty() || variants.size <= 1) primary.id else primary.groupKey
        GuideChannelSlot(key, members, primary, variants.map { it.id })
    }
}

/** Full channel rows are retained only for the current pages; other entries are navigation placeholders. */
internal class GuideChannelRows(
    val slots: List<GuideChannelSlot>,
    val loaded: Map<Int, Row>,
    private val rawNames: Boolean,
) : AbstractList<Row>() {
    override val size: Int get() = slots.size

    override fun get(index: Int): Row {
        loaded[index]?.let { return it }
        val slot = slots[index]
        val channel = slot.primary.navigationChannel()
        return Row(channel, listOf(channel), null, null, emptyList(), rawNames,
            loading = true, guideKey = slot.key, channelIndex = slot)
    }

    fun withLoaded(rows: Map<Int, Row>) = GuideChannelRows(slots, rows, rawNames)

    fun indexOfChannel(id: Long): Int? =
        slots.indexOfFirst { slot -> slot.members.any { it.id == id } }.takeIf { it >= 0 }

    fun countsPlaces(): Boolean = slots.none { it.primary.number != null }

    fun playbackQueue(): List<PlaybackQueue.Item> = PlaybackQueue.lazyItems(slots, { it.primary.id }) {
        val channel = it.primary.navigationChannel()
        PlaybackQueue.Item(channel.id, channel.shownName(rawNames), channel.logoUrl, channel.channelNumber)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other is GuideChannelRows) {
            return rawNames == other.rawNames && slots == other.slots && loaded == other.loaded
        }
        return super.equals(other)
    }

    override fun hashCode(): Int = super.hashCode()
}

internal fun List<Row>.guideIndexOf(key: Any?): Int =
    if (this is GuideChannelRows) slots.indexOfFirst { it.key == key } else indexOfFirst { it.key == key }

internal fun List<Row>.guideRow(key: Any?): Row? = guideIndexOf(key).takeIf { it >= 0 }?.let(::get)

private fun GuideChannelIndex.navigationChannel(includeGuide: Boolean = false) = Channel(
    id = id, sourceId = sourceId, streamId = "", name = name, displayName = displayName,
    customName = customName, groupKey = groupKey, qualityRank = qualityRank, qualityLabel = qualityLabel,
    categoryId = categoryId, logoUrl = logoUrl, epgChannelId = epgChannelId.takeIf { includeGuide }, number = number,
    numberMinor = numberMinor, streamUrl = "", favourite = favourite, hidden = hidden,
)
