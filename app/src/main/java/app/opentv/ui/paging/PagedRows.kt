/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.paging

import app.opentv.data.repo.coalescedReads
import app.opentv.ui.channels.GuideLoadWindow
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart

internal abstract class PagedRows<I, T>(
    val index: List<I>,
    val loaded: Map<Int, T>,
) : AbstractList<T>() {
    override val size: Int get() = index.size
    override fun get(index: Int): T = loaded[index] ?: placeholder(this.index[index])
    protected abstract fun placeholder(item: I): T

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other is PagedRows<*, *> && javaClass == other.javaClass) {
            return index == other.index && loaded == other.loaded
        }
        return super.equals(other)
    }

    override fun hashCode(): Int = super.hashCode()
}

/** Complete navigation with full records retained only for the current demand. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun <I, T, R : PagedRows<I, T>> pagedRows(
    index: Flow<List<I>>,
    changes: Flow<*>,
    viewport: Flow<Pair<Int, Int>>,
    id: (I) -> Long,
    recordId: (T) -> Long,
    matches: (I, T) -> Boolean,
    read: suspend (List<Long>) -> List<T>,
    rows: (List<I>, Map<Int, T>) -> R,
    requested: Flow<Set<Long>>? = null,
    alwaysLoaded: (I) -> Boolean = { false },
): Flow<R> {
    val previous = AtomicReference<Map<Long, T>>(emptyMap())
    return index.distinctUntilChanged().flatMapLatest { navigation ->
        val positions = if (requested == null) {
            viewport.map { (first, last) ->
                if (first < 0 || last < first) emptyList()
                else GuideLoadWindow.load(first, last, navigation.size).indices()
            }
        } else {
            val byId = navigation.withIndex().associate { id(it.value) to it.index }
            val pinned = navigation.indices.filter { alwaysLoaded(navigation[it]) }
            requested.map { wanted -> (wanted.mapNotNull(byId::get) + pinned).distinct().sorted() }
        }
        positions.distinctUntilChanged().flatMapLatest { demand ->
            if (demand.isEmpty()) {
                previous.set(emptyMap())
                return@flatMapLatest flowOf(rows(navigation, emptyMap()))
            }
            val ids = demand.map { id(navigation[it]) }
            changes.coalescedReads {
                ids.chunked(900).flatMap { read(it) }.associateBy(recordId)
            }.map { records ->
                rows(navigation, buildMap {
                    for (position in demand) records[id(navigation[position])]?.let { put(position, it) }
                })
            }.onStart {
                val cached = previous.get()
                emit(rows(navigation, buildMap {
                    for (position in demand) {
                        val item = navigation[position]
                        cached[id(item)]?.takeIf { matches(item, it) }?.let { put(position, it) }
                    }
                }))
            }.onEach { previous.set(it.loaded.values.associateBy(recordId)) }
        }
    }
}

internal fun <I, T> PagedRows<I, T>.selected(
    wanted: (I) -> Boolean,
): Pair<List<I>, Map<Int, T>> {
    val positions = index.indices.filter { wanted(index[it]) }
    return positions.map { index[it] } to buildMap {
        positions.forEachIndexed { target, original -> loaded[original]?.let { put(target, it) } }
    }
}
