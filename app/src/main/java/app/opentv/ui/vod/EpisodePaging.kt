/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.vod

import app.opentv.data.db.EpisodeBrowseIndex
import app.opentv.data.model.Episode
import app.opentv.ui.paging.PagedRows

internal class EpisodeRows(index: List<EpisodeBrowseIndex>, loaded: Map<Int, Episode>) :
    PagedRows<EpisodeBrowseIndex, Episode>(index, loaded) {
    override fun placeholder(item: EpisodeBrowseIndex) = Episode(
        id = item.id, sourceId = item.sourceId, seriesId = item.seriesId, episodeId = "",
        season = item.season, episodeNumber = item.episodeNumber, title = item.title,
        plot = null, durationSeconds = null, stillUrl = null, streamUrl = "",
    )
}
