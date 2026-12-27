package com.daoyingtv.tv.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.focus.FocusRequester
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.android.awaitFrame
import kotlinx.coroutines.launch

/** Vertical movement keeps the column, except when the final row has fewer items. */
internal fun verticalGridNeighbor(total: Int, columns: Int, index: Int, delta: Int): Int? {
    if (total <= 0 || columns <= 0 || index !in 0 until total || delta !in listOf(-1, 1)) return null
    val start = (index / columns + delta) * columns
    if (start !in 0 until total) return null
    return (start + index % columns).coerceAtMost(total - 1)
}

/** Registers only composed cells. If the target is off-screen, reveal the row before requesting it. */
internal class DirectionalGrid(
    private val list: LazyListState,
    private val scope: CoroutineScope,
    private val prefix: Int
) {
    private data class Cell(val requester: FocusRequester, val row: Int)
    private val attached = mutableMapOf<String, Cell>()
    private var focused: String? = null
    private var pending: Job? = null

    fun attach(key: String, row: Int, requester: FocusRequester) { attached[key] = Cell(requester, row) }
    fun detach(key: String, requester: FocusRequester) {
        if (attached[key]?.requester === requester) attached.remove(key)
    }
    fun onFocus(key: String, isFocused: Boolean) {
        if (isFocused) focused = key else if (focused == key) focused = null
    }

    fun move(origin: String, key: String, row: Int) {
        if (pending?.isActive == true) return
        pending = scope.launch {
            val item = prefix + row
            if (item !in 0 until list.layoutInfo.totalItemsCount) return@launch
            // Lazy layouts can compose upcoming rows before measuring them. Never focus a precomposed
            // cell unless its row is actually visible: that can remove the old focus without scrolling.
            if (list.layoutInfo.visibleItemsInfo.none { it.index == item }) list.scrollToItem(item)
            repeat(6) {
                awaitFrame()
                if (list.layoutInfo.visibleItemsInfo.any { it.index == item } &&
                    runCatching { attached[key]?.requester?.requestFocus() == true }.getOrDefault(false)) {
                    awaitFrame()
                    if (focused == key) return@launch
                }
            }
            // If the layout changed during a request, keep focus in the visible grid.
            val fallback = attached.entries.firstOrNull { it.value.row == row }?.key ?: origin
            runCatching { attached[fallback]?.requester?.requestFocus() }
        }
    }
}

@Composable
internal fun rememberDirectionalGrid(list: LazyListState, prefix: Int): DirectionalGrid {
    val scope = rememberCoroutineScope()
    return remember(list, scope, prefix) { DirectionalGrid(list, scope, prefix) }
}
