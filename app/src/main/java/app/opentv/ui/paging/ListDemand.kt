/*
 * This file is part of OpenTV.
 * Copyright (C) 2026 The OpenTV Contributors
 * Licensed under the GNU General Public License v3.0 or later.
 */
package app.opentv.ui.paging

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.remember
import kotlinx.coroutines.flow.distinctUntilChanged

@Composable
internal fun ListDemand(state: LazyListState, orderedIds: List<Long>, onDemand: (Set<Long>) -> Unit) {
    val prefetch = remember(orderedIds) { RowPrefetch(orderedIds) }
    LaunchedEffect(state, orderedIds, onDemand) {
        snapshotFlow { state.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? Long } }
            .distinctUntilChanged().collect { onDemand(prefetch.wanted(it)) }
    }
    DisposableEffect(onDemand) {
        onDispose { onDemand(emptySet()) }
    }
}
