/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.vod

import app.opentv.data.db.MovieBrowseIndex
import app.opentv.data.db.SeriesBrowseIndex
import app.opentv.data.model.Movie
import app.opentv.data.model.Series
import app.opentv.data.repo.MovieVariant
import app.opentv.data.repo.MovieVariantGroup
import app.opentv.data.repo.collapseMovieVariants
import app.opentv.ui.paging.PagedRows

internal data class MovieCategoryVariant(val movie: MovieBrowseIndex, val label: String, val rank: Int)
internal data class MovieCategorySlot(val primary: MovieBrowseIndex, val variants: List<MovieCategoryVariant>)

internal fun movieCategorySlots(index: List<MovieBrowseIndex>): List<MovieCategorySlot> {
    val byId = index.associateBy { it.id }
    return collapseMovieVariants(index.map(::browseMovie)).map { group ->
        MovieCategorySlot(byId.getValue(group.primary.id), group.variants.map {
            MovieCategoryVariant(byId.getValue(it.movie.id), it.qualityLabel, it.qualityRank)
        })
    }
}

internal class MovieCategoryRows(index: List<MovieCategorySlot>, loaded: Map<Int, Movie>) :
    PagedRows<MovieCategorySlot, Movie>(index, loaded) {
    override fun placeholder(item: MovieCategorySlot): Movie = browseMovie(item.primary)

    fun group(position: Int): MovieVariantGroup {
        val primary = get(position)
        return MovieVariantGroup(primary, index[position].variants.map {
            val movie = if (it.movie.id == primary.id) primary else browseMovie(it.movie)
            MovieVariant(movie, it.label, it.rank)
        })
    }
}

internal class SeriesCategoryRows(index: List<SeriesBrowseIndex>, loaded: Map<Int, Series>) :
    PagedRows<SeriesBrowseIndex, Series>(index, loaded) {
    override fun placeholder(item: SeriesBrowseIndex) = Series(
        id = item.id, sourceId = item.sourceId, seriesId = "", name = item.name, categoryId = item.categoryId,
        posterUrl = null, rating = null, year = item.year, plot = null,
    )
}

internal class MovieFavouriteRows(index: List<MovieBrowseIndex>, loaded: Map<Int, Movie>) :
    PagedRows<MovieBrowseIndex, Movie>(index, loaded) {
    override fun placeholder(item: MovieBrowseIndex): Movie = browseMovie(item).copy(favourite = true)
}

private fun browseMovie(item: MovieBrowseIndex) = Movie(
    id = item.id, sourceId = item.sourceId, streamId = "", name = item.name, categoryId = item.categoryId,
    posterUrl = null, rating = null, year = item.year, plot = null, durationSeconds = null,
    containerExtension = null, streamUrl = "",
)
