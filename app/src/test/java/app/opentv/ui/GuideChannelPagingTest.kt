/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui

import android.app.Application
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import app.opentv.core.AppSettings
import app.opentv.core.ServiceLocator
import app.opentv.data.model.Category
import app.opentv.data.model.Channel
import app.opentv.data.model.Programme
import app.opentv.data.model.Source
import app.opentv.data.model.SourceKind
import app.opentv.data.model.StreamKind
import app.opentv.ui.channels.GuideChannelRows
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.CoroutineStart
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
class GuideChannelPagingTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private lateinit var graph: ServiceLocator.Graph
    private var vm: ChannelsViewModel? = null

    @Before
    fun setUp() = runBlocking<Unit> {
        ServiceLocator.resetForTests()
        Dispatchers.setMain(UnconfinedTestDispatcher())
        graph = ServiceLocator.get(app)
        graph.settings.setPlaylistMode(AppSettings.PlaylistMode.ORIGINAL)
        graph.settings.setStartOnFavourites(false)
        graph.database.sources().insert(Source(id = 1, name = "Provider", kind = SourceKind.M3U, url = "http://example.invalid"))
        graph.database.categories().upsertAll(listOf(Category("news", 1, "News", StreamKind.LIVE)))
    }

    @After
    fun close() {
        vm?.viewModelScope?.cancel()
        graph.settings.epgOffsets.value.keys.toList().forEach { graph.settings.setEpgOffset(it, 0) }
        graph.settings.setPlaylistMode(AppSettings.PlaylistMode.MERGED)
        ServiceLocator.resetForTests()
        Dispatchers.resetMain()
    }

    private fun channel(id: Long, group: String = "", rank: Int = 0, label: String = "") = Channel(
        id = id, sourceId = 1, streamId = "$id", name = "Station $id", groupKey = group,
        qualityRank = rank, qualityLabel = label, categoryId = "news", logoUrl = null,
        epgChannelId = null, number = null, streamUrl = "http://example.invalid/$id",
        sortIndex = id.toInt(),
    )

    private fun open() = ChannelsViewModel(app).also { vm = it }

    @Test
    fun `moving a favourite to the top uses every variant of an unloaded anchor`() = runBlocking<Unit> {
        graph.settings.setPlaylistMode(AppSettings.PlaylistMode.MERGED)
        graph.settings.setFavouriteOrder(emptyList())
        graph.database.channels().upsertAll((0 until 300).flatMap { position ->
            val id = position * 2L + 1
            listOf(channel(id, "group-$position", 200, "HD").copy(favourite = true),
                channel(id + 1, "group-$position", 400, "4K").copy(favourite = true))
        })
        val live = open()
        live.selectFavourites()
        live.setGuideViewport(250, 257)
        withTimeout(10_000) {
            val shown = live.rows.first { it.size == 300 && !it.last().loading && it.first().loading }
            live.moveFavourite(shown.last(), -1, toTop = true)
            val moved = live.rows.first { it.size == 300 && it.first().primary.id == 600L }
            assertThat(moved.first().variantIds).containsExactly(600L, 599L).inOrder()
            assertThat(graph.settings.favouriteOrder.value.take(2)).containsExactly(600L, 599L).inOrder()
        }
    }

    @Test
    fun `manager pages include hidden channels without loading the whole category`() = runBlocking<Unit> {
        graph.database.channels().upsertAll((1L..300L).map { channel(it).copy(hidden = it == 1L) })
        val live = open()
        withTimeout(10_000) {
            val categories = live.managerCategoryGroups.first { it.isNotEmpty() }
            live.selectManagerCategory(categories.first().key)
            val initial = live.managerRows.first { it.size == 300 && !it.first().loading }
            assertThat(initial.first().primary.hidden).isTrue()
            assertThat(initial.last().loading).isTrue()
            assertThat((initial as GuideChannelRows).loaded.size).isAtMost(150)
            graph.catalogRepository.setChannelHidden(1, false)
            val shown = live.managerRows.first { !it.first().loading && !it.first().primary.hidden }
            assertThat(shown.first().variants.all { !it.hidden }).isTrue()
            live.setManagerViewport(250, 257)
            val scrolled = live.managerRows.first { it.size == 300 && !it.last().loading && it.first().loading }
            assertThat(scrolled.last().primary.streamUrl).isEqualTo("http://example.invalid/300")
            assertThat((scrolled as GuideChannelRows).loaded.size).isAtMost(150)
            live.setManagerPinnedRow(initial.first().key)
            val pinned = live.managerRows.first { !it.first().loading && !it.last().loading }
            assertThat(pinned.first().primary.hidden).isFalse()
            assertThat((pinned as GuideChannelRows).loaded.size).isAtMost(151)
        }
    }

    @Test
    fun `full channels load only near the viewport and distant pages are discarded`() = runBlocking<Unit> {
        graph.database.channels().upsertAll((1L..300L).map { channel(it) })
        val live = open()
        withTimeout(10_000) {
            val initial = live.rows.first { it.size == 300 && !it.first().loading }
            assertThat(initial.first().primary.streamUrl).isEqualTo("http://example.invalid/1")
            assertThat(initial.last().loading).isTrue()
            assertThat((initial as GuideChannelRows).loaded.size).isAtMost(150)
            val changedSlot = initial.slots.last().let { slot ->
                val primary = slot.primary.copy(epgChannelId = "updated-guide")
                slot.copy(primary = primary, members = listOf(primary))
            }
            val changed = GuideChannelRows(initial.slots.dropLast(1) + changedSlot, initial.loaded, rawNames = true)
            assertThat(initial == changed).isFalse()
            assertThat(initial.toList() == changed.toList()).isFalse()
            assertThat(initial == initial.toList()).isTrue()

            live.setGuideViewport(250, 257)
            val scrolled = live.rows.first { it.size == 300 && !it.last().loading && it.first().loading }
            assertThat(scrolled[250].primary.streamUrl).isEqualTo("http://example.invalid/251")
            assertThat(scrolled.last().primary.streamUrl).isEqualTo("http://example.invalid/300")
            assertThat((scrolled as GuideChannelRows).loaded.size).isAtMost(150)
        }
    }

    @Test
    fun `the highlighted channel stays loaded outside the current pages`() = runBlocking<Unit> {
        val now = System.currentTimeMillis()
        graph.database.channels().upsertAll((1L..300L).map { channel(it).copy(epgChannelId = "guide-$it") })
        graph.database.programmes().upsertAll((1L..300L).map {
            Programme(feedId = 7, epgChannelId = "guide-$it", startUtcMillis = now - 60_000,
                endUtcMillis = now + 3_600_000, title = "Programme $it")
        })
        val live = open()
        withTimeout(10_000) {
            val initial = live.rows.first { it.size == 300 && it.first().now != null }
            live.setGuidePinnedRow(initial.first().key)
            live.setGuideViewport(250, 257)
            val scrolled = live.rows.first { it.size == 300 && it.last().now != null && it.first().now != null }
            assertThat(scrolled.first().primary.streamUrl).isEqualTo("http://example.invalid/1")
            assertThat(scrolled.first().now?.title).isEqualTo("Programme 1")
            assertThat(scrolled.last().now?.title).isEqualTo("Programme 300")
            assertThat(scrolled[150].loading).isTrue()
            assertThat((scrolled as GuideChannelRows).loaded.size).isAtMost(151)
        }
    }

    @Test
    fun `guide pages react immediately to time corrections`() = runBlocking<Unit> {
        val now = System.currentTimeMillis()
        graph.database.channels().upsertAll(listOf(channel(1).copy(epgChannelId = "shifted")))
        graph.database.programmes().upsertAll(listOf(
            Programme(feedId = 7, epgChannelId = "shifted", startUtcMillis = now - 7_260_000,
                endUtcMillis = now - 3_600_000, title = "Shifted programme"),
        ))
        graph.settings.setEpgOffset("shifted", 120)
        val live = open()
        withTimeout(10_000) {
            val corrected = live.rows.first { it.size == 1 && it.first().now != null }
            assertThat(corrected.first().now?.title).isEqualTo("Shifted programme")
            graph.settings.setEpgOffset("shifted", 0)
            val restored = live.rows.first { it.size == 1 && !it.first().loading && it.first().now == null }
            assertThat(restored.first().programmes).isEmpty()
        }
    }

    @Test
    fun `channel pages keep quality groups intact and collapse duplicate qualities`() = runBlocking<Unit> {
        graph.settings.setPlaylistMode(AppSettings.PlaylistMode.MERGED)
        graph.database.channels().upsertAll((0 until 300).flatMap { index ->
            val first = index * 3L + 1
            listOf(
                channel(first, "station-$index", 2, "HD"),
                channel(first + 1, "station-$index", 3, "FHD"),
                channel(first + 2, "station-$index", 3, "FHD"),
            )
        })
        val live = open()
        withTimeout(10_000) {
            val initial = live.rows.first { it.size == 300 && !it.first().loading }
            assertThat(initial.first().primary.id).isEqualTo(2L)
            assertThat(initial.first().variants.map { it.id }).containsExactly(2L, 1L).inOrder()
            val key = initial.last().key
            live.setGuideViewport(250, 257)
            val scrolled = live.rows.first { it.size == 300 && !it.last().loading }
            assertThat(scrolled.last().key).isEqualTo(key)
            assertThat(scrolled.last().variants.map { it.id }).containsExactly(899L, 898L).inOrder()
        }
    }

    @Test
    fun `equal rank variants retain catalogue order across cached page changes`() = runBlocking<Unit> {
        graph.settings.setPlaylistMode(AppSettings.PlaylistMode.MERGED)
        graph.database.channels().upsertAll(listOf(
            channel(20, "station", 400, "UHD").copy(sortIndex = 0),
            channel(10, "station", 400, "4K").copy(sortIndex = 1),
        ))
        val live = open()
        withTimeout(10_000) {
            val initial = live.rows.first { it.size == 1 && !it.first().loading }
            assertThat(initial.first().primary.id).isEqualTo(20L)
            assertThat(initial.first().variants.map { it.id }).containsExactly(20L, 10L).inOrder()
            val loading = mutableListOf<Boolean>()
            val watching = launch(start = CoroutineStart.UNDISPATCHED) {
                live.rows.collect { loading += it.first().loading }
            }
            try {
                graph.catalogRepository.setChannelFavourite(20, true)
                val updated = live.rows.first { !it.first().loading && it.first().primary.favourite }
                assertThat(updated.first().primary.id).isEqualTo(20L)
                assertThat(updated.first().variants.map { it.id }).containsExactly(20L, 10L).inOrder()
            } finally {
                watching.cancelAndJoin()
            }
            assertThat(loading).doesNotContain(true)
        }
    }

    @Test
    fun `overlapping pages and favourite updates do not blank loaded channels`() = runBlocking<Unit> {
        graph.database.channels().upsertAll((1L..300L).map { channel(it) })
        val live = open()
        withTimeout(10_000) {
            live.rows.first { it.size == 300 && !it[50].loading }
            val loading = mutableListOf<Boolean>()
            val watching = launch(start = CoroutineStart.UNDISPATCHED) {
                live.rows.collect { loading += it[50].loading }
            }
            try {
                live.setGuideViewport(50, 57)
                live.rows.first { !it[140].loading }
                graph.catalogRepository.setChannelFavourite(51, true)
                live.rows.first { !it[50].loading && it[50].primary.favourite }
            } finally {
                watching.cancelAndJoin()
            }
            assertThat(loading).doesNotContain(true)
        }
    }
}
