/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import android.app.Application
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Movie
import app.opentv.data.model.Episode
import app.opentv.data.model.PlaybackPosition
import app.opentv.data.model.Download
import app.opentv.data.model.DownloadStatus
import app.opentv.data.model.Recording
import app.opentv.data.model.RecordingStatus
import app.opentv.data.model.Series
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.ui.vod.MovieCategoryRows
import app.opentv.ui.vod.SeriesCategoryRows
import app.opentv.ui.vod.EpisodeRows
import app.opentv.ui.paging.DownloadRows
import app.opentv.ui.paging.RecordingRows
import app.opentv.ui.paging.RowPrefetch
import app.opentv.ui.downloads.LibraryViewModel
import app.opentv.ui.recordings.RecordingsViewModel
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class VodCategoryPagingTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private lateinit var graph: ServiceLocator.Graph
    private var vm: VodViewModel? = null
    private val otherViewModels = mutableListOf<androidx.lifecycle.ViewModel>()

    @Before
    fun setUp() = runBlocking<Unit> {
        ServiceLocator.resetForTests()
        Dispatchers.setMain(UnconfinedTestDispatcher())
        graph = ServiceLocator.get(app)
        graph.database.sources().insert(
            Source(id = 1, name = "Provider", kind = SourceKind.XTREAM, url = "http://example.invalid"),
        )
    }

    @After
    fun close() {
        vm?.viewModelScope?.cancel()
        otherViewModels.forEach { it.viewModelScope.cancel() }
        ServiceLocator.resetForTests()
        Dispatchers.resetMain()
    }

    private fun movie(id: Long, name: String) = Movie(
        id = id, sourceId = 1, streamId = "$id", name = name, categoryId = "films",
        posterUrl = "http://example.invalid/poster/$id", rating = 7.0, year = 2025, plot = "Plot $id",
        durationSeconds = 7_200, containerExtension = "mp4", streamUrl = "http://example.invalid/movie/$id",
    )

    private fun series(id: Long) = Series(
        id = id, sourceId = 1, seriesId = "$id", name = "Show ${id.toString().padStart(3, '0')}",
        categoryId = "shows", posterUrl = "http://example.invalid/poster/$id",
        rating = 7.0, year = 2025, plot = "Plot $id",
    )

    private fun open() = VodViewModel(app).also { vm = it }

    @Test
    fun `favourite shelves load no full records until visible and discard distant pages`() = runBlocking<Unit> {
        graph.database.movies().upsertAll((1L..300L).map {
            movie(it, "Film ${it.toString().padStart(3, '0')}").copy(favourite = true)
        })
        graph.database.series().upsertAll((1L..300L).map { series(it).copy(favourite = true) })
        val vod = open()
        withTimeout(10_000) {
            val hidden = vod.favouriteMovies.first { it.size == 300 }
            assertThat(hidden.all { it.streamUrl.isEmpty() }).isTrue()
            vod.setFavouriteMovieViewport(250, 257)
            val shown = vod.favouriteMovies.first { it.size == 300 && it.last().streamUrl.isNotEmpty() }
            assertThat(shown.first().streamUrl).isEmpty()
            assertThat(shown.last().favourite).isTrue()
            vod.setFavouriteMovieViewport(-1, -1)
            assertThat(vod.favouriteMovies.first { it.last().streamUrl.isEmpty() }.last().plot).isNull()

            val hiddenSeries = vod.favouriteSeries.first { it.size == 300 }
            assertThat(hiddenSeries.all { it.plot == null }).isTrue()
            vod.setFavouriteSeriesViewport(250, 257)
            val shownSeries = vod.favouriteSeries.first { it.size == 300 && it.last().plot != null }
            assertThat(shownSeries.first().plot).isNull()
            assertThat((shownSeries as SeriesCategoryRows).loaded.size).isAtMost(150)
        }
    }

    @Test
    fun `switching category retains demand at the grid's existing scroll position`() = runBlocking<Unit> {
        graph.database.movies().upsertAll((1L..300L).flatMap {
            val name = "Film ${it.toString().padStart(3, '0')}"
            listOf(movie(it, name), movie(it + 300, name).copy(categoryId = "other"))
        })
        val vod = open()
        vod.selectMovieCategory("films")
        vod.setMovieViewport(250, 257)
        withTimeout(10_000) {
            vod.movies.first { it.size == 300 && it.last().streamUrl.isNotEmpty() }
            vod.selectMovieCategory("other")
            val switched = vod.movies.first {
                it.size == 300 && it.last().categoryId == "other" && it.last().streamUrl.isNotEmpty()
            }
            assertThat(switched.first().streamUrl).isEmpty()
            assertThat(switched.last().id).isEqualTo(600L)
        }
    }

    @Test
    fun `episode records follow the viewport and progress is scoped to the current show`() = runBlocking<Unit> {
        val show = series(1)
        graph.database.series().upsertAll(listOf(show))
        graph.database.episodes().upsertAll((1L..300L).map {
            Episode(id = it, sourceId = 1, seriesId = show.seriesId, episodeId = "$it",
                season = ((it - 1) / 100 + 1).toInt(), episodeNumber = ((it - 1) % 100 + 1).toInt(),
                title = "Episode $it", plot = "Plot $it", durationSeconds = 3_600, stillUrl = null,
                streamUrl = "http://example.invalid/episode/$it")
        } + Episode(id = 999, sourceId = 1, seriesId = "other", episodeId = "999", season = 1,
            episodeNumber = 1, title = "Other", plot = null, durationSeconds = null, stillUrl = null, streamUrl = "other"))
        graph.database.positions().upsertAll(listOf(
            PlaybackPosition(profileId = 10, mediaKey = "ep:1", positionMillis = 60_000,
                durationMillis = 3_600_000, updatedAtMillis = 1),
            PlaybackPosition(profileId = 10, mediaKey = "ep:999", positionMillis = 60_000,
                durationMillis = 3_600_000, updatedAtMillis = 1),
        ))
        val vod = open()
        val episodes = vod.episodes(show)
        withTimeout(10_000) {
            val hidden = episodes.first { it.size == 300 } as EpisodeRows
            assertThat(hidden.loaded).isEmpty()
            vod.setEpisodeViewport(250, 257)
            val shown = episodes.first { it.size == 300 && it.last().streamUrl.isNotEmpty() } as EpisodeRows
            assertThat(shown.loaded.size).isAtMost(150)
            assertThat(shown.first().streamUrl).isEmpty()
            assertThat(vod.episodeById(1)?.streamUrl).isEqualTo("http://example.invalid/episode/1")
            assertThat(vod.episodePositions(show, 10).first().keys).containsExactly("ep:1")
        }
    }

    @Test
    fun `saved downloads load only requested records while an active download stays available`() = runBlocking<Unit> {
        for (id in 1L..300L) graph.database.downloads().insert(Download(
            id = id, sourceId = 1, mediaKey = "movie:$id", title = "Film $id",
            status = DownloadStatus.COMPLETED, filePath = "file-$id.mp4", streamUrl = "http://example.invalid/$id",
        ))
        graph.database.downloads().insert(Download(id = 999, sourceId = 1, mediaKey = "movie:999", title = "Active",
            status = DownloadStatus.DOWNLOADING, filePath = "file-999.mp4", streamUrl = "http://example.invalid/999"))
        val library = LibraryViewModel(app).also { otherViewModels += it }
        withTimeout(10_000) {
            val initial = library.downloads.first { it.size == 301 && (it as DownloadRows).loaded.isNotEmpty() } as DownloadRows
            assertThat(initial.loaded.values.map { it.id }).containsExactly(999L)
            library.setDemand(setOf(1, 2))
            val shown = library.downloads.first {
                it.size == 301 && (it as DownloadRows).loaded.values.any { it.id == 1L }
            } as DownloadRows
            assertThat(shown.loaded.values.map { it.id }).containsExactly(1L, 2L, 999L)
            library.setDemand(setOf(299, 300))
            val scrolled = library.downloads.first {
                (it as DownloadRows).loaded.values.any { it.id == 300L }
            } as DownloadRows
            assertThat(scrolled.loaded.values.map { it.id }).containsExactly(299L, 300L, 999L)
        }
    }

    @Test
    fun `saved recordings load on demand and scheduled recordings are always retained`() = runBlocking<Unit> {
        for (id in 1L..300L) graph.database.recordings().insert(Recording(
            id = id, channelId = 1, sourceId = 1, channelName = "Station", title = "Recording $id",
            status = RecordingStatus.COMPLETED, filePath = "file-$id.ts", streamUrl = "http://example.invalid/$id",
        ))
        graph.database.recordings().insert(Recording(id = 999, channelId = 1, sourceId = 1, channelName = "Station",
            title = "Scheduled", status = RecordingStatus.SCHEDULED, filePath = "file-999.ts",
            streamUrl = "http://example.invalid/999", scheduledStartMillis = System.currentTimeMillis() + 60_000))
        val recordings = RecordingsViewModel(app).also { otherViewModels += it }
        withTimeout(10_000) {
            val initial = recordings.recordings.first {
                it.size == 301 && (it as RecordingRows).loaded.isNotEmpty()
            } as RecordingRows
            assertThat(initial.loaded.values.map { it.id }).containsExactly(999L)
            recordings.setDemand(setOf(1, 2))
            val shown = recordings.recordings.first {
                (it as RecordingRows).loaded.values.any { it.id == 1L }
            } as RecordingRows
            assertThat(shown.loaded.values.map { it.id }).containsExactly(1L, 2L, 999L)
            recordings.setDemand(emptySet())
            val hidden = recordings.recordings.first {
                (it as RecordingRows).loaded.size == 1
            } as RecordingRows
            assertThat(hidden.loaded.values.map { it.id }).containsExactly(999L)
        }
    }

    @Test
    fun `grouped library prefetch uses display order rather than distant database indices`() {
        val prefetch = RowPrefetch(listOf(1, 300, 2, 299, 3, 298, 4, 297), margin = 1)
        assertThat(prefetch.wanted(listOf(299))).containsExactly(2L, 299L, 3L)
        assertThat(prefetch.wanted(listOf(999))).isEmpty()
        assertThat(prefetch.wanted(emptyList())).isEmpty()
    }

    @Test
    fun `movie quality groups stay complete while full records follow the viewport`() = runBlocking<Unit> {
        graph.database.movies().upsertAll((0 until 300).flatMap { position ->
            val name = "Film ${position.toString().padStart(3, '0')}"
            listOf(movie(position * 2L + 1, "$name HD"), movie(position * 2L + 2, "$name 4K"))
        })
        val vod = open()
        vod.selectMovieCategory("films")
        withTimeout(10_000) {
            val initial = vod.movies.first { it.size == 300 && it.first().streamUrl.isNotEmpty() } as MovieCategoryRows
            assertThat(initial.group(0).variants.map { it.movie.id }).containsExactly(2L, 1L).inOrder()
            assertThat(initial.last().streamUrl).isEmpty()
            assertThat(initial.loaded.size).isAtMost(150)
            val key = initial.last().id
            vod.setMovieViewport(250, 257)
            val scrolled = vod.movies.first {
                it.size == 300 && it.last().streamUrl.isNotEmpty() && it.first().streamUrl.isEmpty()
            } as MovieCategoryRows
            assertThat(scrolled.last().id).isEqualTo(key)
            assertThat(scrolled.group(299).variants.map { it.movie.id }).containsExactly(600L, 599L).inOrder()
            assertThat(scrolled.loaded.size).isAtMost(150)
            assertThat(scrolled.last().plot).isEqualTo("Plot 600")
        }
    }

    @Test
    fun `movie page overlap and favourite updates retain loaded records`() = runBlocking<Unit> {
        graph.database.movies().upsertAll((1L..300L).map { movie(it, "Film ${it.toString().padStart(3, '0')}") })
        val vod = open()
        vod.selectMovieCategory("films")
        withTimeout(10_000) {
            vod.movies.first { it.size == 300 && it[50].streamUrl.isNotEmpty() }
            val loading = mutableListOf<Boolean>()
            val watching = launch(start = CoroutineStart.UNDISPATCHED) {
                vod.movies.collect { loading += it[50].streamUrl.isEmpty() }
            }
            try {
                vod.setMovieViewport(50, 57)
                vod.movies.first { it[140].streamUrl.isNotEmpty() }
                graph.database.movies().setFavourite(51, true)
                vod.movies.first { it[50].favourite }
            } finally {
                watching.cancelAndJoin()
            }
            assertThat(loading).doesNotContain(true)
        }
    }

    @Test
    fun `series metadata loads only near the viewport and clears on category exit`() = runBlocking<Unit> {
        graph.database.series().upsertAll((1L..300L).map(::series))
        val vod = open()
        vod.selectSeriesCategory("shows")
        withTimeout(10_000) {
            val initial = vod.series.first { it.size == 300 && it.first().plot != null } as SeriesCategoryRows
            assertThat(initial.first().plot).isEqualTo("Plot 1")
            assertThat(initial.last().plot).isNull()
            assertThat(initial.loaded.size).isAtMost(150)
            vod.setSeriesViewport(250, 257)
            val scrolled = vod.series.first {
                it.size == 300 && it.last().plot != null && it.first().plot == null
            } as SeriesCategoryRows
            assertThat(scrolled.last().plot).isEqualTo("Plot 300")
            assertThat(scrolled.loaded.size).isAtMost(150)
            vod.selectSeriesCategory(null)
            assertThat(vod.series.first { it.isEmpty() }).isEmpty()
        }
    }
}
