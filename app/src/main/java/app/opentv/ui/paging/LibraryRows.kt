/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.paging

import app.opentv.data.db.DownloadBrowseIndex
import app.opentv.data.db.RecordingBrowseIndex
import app.opentv.data.model.Download
import app.opentv.data.model.Recording

internal class DownloadRows(index: List<DownloadBrowseIndex>, loaded: Map<Int, Download>) :
    PagedRows<DownloadBrowseIndex, Download>(index, loaded) {
    override fun placeholder(item: DownloadBrowseIndex) = Download(
        id = item.id, sourceId = item.sourceId, mediaKey = item.mediaKey, title = item.title,
        status = item.status, genre = item.genre, seriesTitle = item.seriesTitle,
        season = item.season, episodeNumber = item.episodeNumber, streamUrl = "", filePath = "",
    )

    fun select(wanted: (DownloadBrowseIndex) -> Boolean): DownloadRows {
        val (items, records) = selected(wanted)
        return DownloadRows(items, records)
    }
}

internal class RecordingRows(index: List<RecordingBrowseIndex>, loaded: Map<Int, Recording>) :
    PagedRows<RecordingBrowseIndex, Recording>(index, loaded) {
    override fun placeholder(item: RecordingBrowseIndex) = Recording(
        id = item.id, channelId = item.channelId, sourceId = item.sourceId, channelName = item.channelName,
        title = item.title, scheduledStartMillis = item.scheduledStartMillis,
        scheduledEndMillis = item.scheduledEndMillis, startedAtMillis = item.startedAtMillis,
        endedAtMillis = item.endedAtMillis, status = item.status, seriesRuleId = item.seriesRuleId,
        profileId = item.profileId, filePath = "", streamUrl = "",
    )

    fun select(wanted: (RecordingBrowseIndex) -> Boolean): RecordingRows {
        val (items, records) = selected(wanted)
        return RecordingRows(items, records)
    }
}

internal class RowPrefetch(private val orderedIds: List<Long>, private val margin: Int = 8) {
    private val positions = orderedIds.withIndex().associate { it.value to it.index }

    fun wanted(visible: List<Long>): Set<Long> = buildSet {
        for (id in visible) {
            val position = positions[id] ?: continue
            for (i in (position - margin).coerceAtLeast(0)..(position + margin).coerceAtMost(orderedIds.lastIndex)) {
                add(orderedIds[i])
            }
        }
    }
}
