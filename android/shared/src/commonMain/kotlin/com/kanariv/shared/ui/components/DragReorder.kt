package com.kanariv.shared.ui.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.hypot

/**
 * Shared flag provided by [com.kanariv.shared.ui.screens.KanarivAppShell] so the shell's
 * global tab/menu swipe detector immediately yields whenever a list drag-to-reorder is active.
 */
val LocalDragReorderActive = staticCompositionLocalOf<MutableState<Boolean>?> { null }

/**
 * Wrapper preserving a constant lazy-list key for each entry across live in-place
 * drag swaps (even when duplicate track IDs exist in the same queue or playlist).
 */
data class ReorderEntry<T>(
    val key: String,
    val value: T,
)

/**
 * Live in-place drag-to-reorder controller for a [LazyListState].
 *
 * All pointer tracking runs on the **stationary** `LazyColumn` container via [dragReorderContainer]
 * (never inside a moving, scaled, or recyclable item row), so pointer coordinates are always in
 * `LazyColumn`'s own stationary coordinate space:
 * - Zero coordinate feedback from `graphicsLayer`, `scaleX/scaleY`, or `animateItem`.
 * - Gesture can never be cancelled if an item shifts or scrolls near viewport edges.
 * - Clamps the dragged card cleanly inside the unobstructed content window between floating docks.
 * - Preserves `LazyColumn` scroll anchoring when swapping across `firstVisibleItemIndex`.
 * - Drives progressive edge auto-scroll (gentle start, smooth ramp-up, comfortable speed cap)
 *   and stays alive even if `requestScrollToItem` interrupts an in-flight `scrollBy`.
 */
@Stable
class DragReorderState<T>(
    val listState: LazyListState,
    internal val headerItemCount: Int,
    private val activeDragFlag: MutableState<Boolean>?,
    private val onSwapTick: () -> Unit,
    private val onCommitMove: (fromIndex: Int, toIndex: Int) -> Unit,
) {
    var workingItems by mutableStateOf<List<ReorderEntry<T>>?>(null)
        private set

    var draggingKey by mutableStateOf<String?>(null)
        private set

    var dragStartIndex by mutableIntStateOf(-1)
        private set

    var draggingIndex by mutableIntStateOf(-1)
        private set

    /** Live pointer Y in stationary `LazyColumn` local coordinates (0 = top of LazyColumn). */
    var pointerY by mutableFloatStateOf(0f)
        private set

    /** Distance from the dragged item's top edge to the touch point at initial touch-down. */
    private var fingerOffsetInItem: Float = 0f

    val isDragging: Boolean
        get() = draggingKey != null

    fun startDrag(
        entries: List<ReorderEntry<T>>,
        index: Int,
        downPointerY: Float,
        currentPointerY: Float,
    ) {
        if (index !in entries.indices) return
        val key = entries[index].key
        val layoutInfo = listState.layoutInfo
        val draggedInfo = layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }
        val itemTopInList = if (draggedInfo != null) {
            (layoutInfo.beforeContentPadding + draggedInfo.offset).toFloat()
        } else {
            downPointerY
        }
        fingerOffsetInItem = downPointerY - itemTopInList
        pointerY = currentPointerY
        workingItems = entries.toList()
        draggingKey = key
        dragStartIndex = index
        draggingIndex = index
        activeDragFlag?.value = true
    }

    fun onPointerY(newPointerY: Float) {
        if (!isDragging) return
        pointerY = newPointerY
        checkAndSwap()
    }

    fun endDrag() {
        val from = dragStartIndex
        val to = draggingIndex
        draggingKey = null
        dragStartIndex = -1
        draggingIndex = -1
        workingItems = null
        activeDragFlag?.value = false
        if (from >= 0 && to >= 0 && from != to) {
            onCommitMove(from, to)
        }
    }

    fun cancelDrag() {
        draggingKey = null
        dragStartIndex = -1
        draggingIndex = -1
        workingItems = null
        activeDragFlag?.value = false
    }

    /** Unclamped desired top edge of the dragged item in LazyList item-offset coordinates (0 = below top padding). */
    internal fun rawDesiredTopInList(layoutInfo: LazyListLayoutInfo): Float =
        (pointerY - fingerOffsetInItem) - layoutInfo.beforeContentPadding

    /**
     * Desired top edge clamped near the unobstructed content window so the dragged card
     * never vanishes behind floating docks or scrolls out of `visibleItemsInfo`, while still
     * allowing easy swaps into the very first and last visible slots.
     */
    internal fun clampedDesiredTopInList(layoutInfo: LazyListLayoutInfo, draggedSize: Int): Float {
        val raw = rawDesiredTopInList(layoutInfo)
        val visibleBottom = (layoutInfo.viewportEndOffset - layoutInfo.afterContentPadding)
            .toFloat()
            .coerceAtLeast(1f)
        val minTop = -draggedSize * 0.35f
        val maxTop = (visibleBottom - draggedSize * 0.65f).coerceAtLeast(minTop)
        return raw.coerceIn(minTop, maxTop)
    }

    /**
     * Exact draw-phase `translationY` that pins the dragged item directly under the user's finger
     * regardless of swaps, layout passes, or edge auto-scrolling.
     */
    fun currentTranslationY(key: String): Float {
        if (draggingKey != key) return 0f
        val layoutInfo = listState.layoutInfo
        val draggedInfo = layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: return 0f
        return clampedDesiredTopInList(layoutInfo, draggedInfo.size) - draggedInfo.offset
    }

    internal fun checkAndSwap() {
        val currentList = workingItems ?: return
        val key = draggingKey ?: return
        val layoutInfo = listState.layoutInfo
        val visibleItems = layoutInfo.visibleItemsInfo
        val draggedInfo = visibleItems.firstOrNull { it.key == key } ?: return

        // Wait for Compose's layout pass to reflect the latest swap before measuring neighbors.
        val curIdx = draggingIndex
        if (draggedInfo.index != curIdx + headerItemCount) return

        val desiredTop = clampedDesiredTopInList(layoutInfo, draggedInfo.size)
        val desiredCenter = desiredTop + draggedInfo.size * 0.5f
        val deltaFromSlot = desiredTop - draggedInfo.offset

        val targetIdx = when {
            deltaFromSlot > 0f && curIdx + 1 < currentList.size -> {
                val nextInfo = visibleItems.firstOrNull { it.key == currentList[curIdx + 1].key }
                if (nextInfo != null &&
                    nextInfo.index == curIdx + 1 + headerItemCount &&
                    desiredCenter > nextInfo.offset + nextInfo.size * 0.5f
                ) {
                    curIdx + 1
                } else {
                    -1
                }
            }
            deltaFromSlot < 0f && curIdx - 1 >= 0 -> {
                val prevInfo = visibleItems.firstOrNull { it.key == currentList[curIdx - 1].key }
                if (prevInfo != null &&
                    prevInfo.index == curIdx - 1 + headerItemCount &&
                    desiredCenter < prevInfo.offset + prevInfo.size * 0.5f
                ) {
                    curIdx - 1
                } else {
                    -1
                }
            }
            else -> -1
        }

        if (targetIdx < 0) return

        val mutable = currentList.toMutableList()
        val moved = mutable.removeAt(curIdx)
        mutable.add(targetIdx, moved)

        val firstVisIdx = listState.firstVisibleItemIndex
        val firstVisOff = listState.firstVisibleItemScrollOffset
        val touchesAnchor = (curIdx + headerItemCount == firstVisIdx) ||
            (targetIdx + headerItemCount == firstVisIdx)

        draggingIndex = targetIdx
        workingItems = mutable
        if (touchesAnchor) {
            listState.requestScrollToItem(firstVisIdx, firstVisOff)
        }
        onSwapTick()
    }
}

/**
 * Attaches drag-to-reorder pointer tracking directly to the **stationary** `LazyColumn`.
 * Only touches starting inside the left drag-handle strip (`x <= handleHitWidth`) and within
 * the unobstructed content band (between `beforeContentPadding` and `afterContentPadding`)
 * initiate a drag, leaving normal list scrolling, row clicks, long-presses, and floating docks
 * completely untouched.
 */
fun <T> Modifier.dragReorderContainer(
    state: DragReorderState<T>,
    enabled: Boolean,
    entries: List<ReorderEntry<T>>,
    handleHitWidth: Dp = 56.dp,
    onDragStartHaptic: () -> Unit,
): Modifier = composed {
    val latestEnabled by rememberUpdatedState(enabled)
    val latestEntries by rememberUpdatedState(entries)
    val latestHaptic by rememberUpdatedState(onDragStartHaptic)
    val density = LocalDensity.current
    val handleHitWidthPx = with(density) { handleHitWidth.toPx() }
    val dragSlopPx = with(density) { 4.dp.toPx() }

    pointerInput(state, handleHitWidthPx, dragSlopPx) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (!latestEnabled || latestEntries.size < 2) return@awaitEachGesture
            if (down.position.x > handleHitWidthPx) return@awaitEachGesture

            val layoutInfo = state.listState.layoutInfo
            val contentTop = layoutInfo.beforeContentPadding.toFloat()
            val contentBottom = (layoutInfo.viewportSize.height - layoutInfo.afterContentPadding).toFloat()
            if (down.position.y < contentTop || down.position.y > contentBottom) return@awaitEachGesture

            val contentY = down.position.y - contentTop
            val hitItem = layoutInfo.visibleItemsInfo.firstOrNull { item ->
                contentY >= item.offset && contentY <= item.offset + item.size
            } ?: return@awaitEachGesture

            val entryIdx = hitItem.index - state.headerItemCount
            val currentEntries = latestEntries
            if (entryIdx !in currentEntries.indices || currentEntries[entryIdx].key != hitItem.key) {
                return@awaitEachGesture
            }

            // Wait for a small 4dp movement so quick taps on the handle don't trigger a drag.
            var started = false
            while (!started) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                if (!change.pressed || change.isConsumed) return@awaitEachGesture
                val dx = change.position.x - down.position.x
                val dy = change.position.y - down.position.y
                if (hypot(dx, dy) >= dragSlopPx) {
                    started = true
                    latestHaptic()
                    state.startDrag(currentEntries, entryIdx, down.position.y, change.position.y)
                    change.consume()
                }
            }

            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    change.consume()
                    if (!change.pressed) {
                        state.endDrag()
                        break
                    }
                    state.onPointerY(change.position.y)
                }
            } finally {
                if (state.isDragging) {
                    state.endDrag()
                }
            }
        }
    }
}

@Composable
fun <T> rememberDragReorderState(
    listState: LazyListState,
    headerItemCount: Int = 0,
    onSwapTick: () -> Unit,
    onCommitMove: (fromIndex: Int, toIndex: Int) -> Unit,
): DragReorderState<T> {
    val latestSwapTick by rememberUpdatedState(onSwapTick)
    val latestCommit by rememberUpdatedState(onCommitMove)
    val activeDragFlag = LocalDragReorderActive.current
    val state = remember(listState, headerItemCount, activeDragFlag) {
        DragReorderState<T>(
            listState = listState,
            headerItemCount = headerItemCount,
            activeDragFlag = activeDragFlag,
            onSwapTick = { latestSwapTick() },
            onCommitMove = { from, to -> latestCommit(from, to) },
        )
    }

    val density = LocalDensity.current
    val edgeZonePx = with(density) { 68.dp.toPx() }
    val minSpeedPx = with(density) { 95.dp.toPx() }
    val maxSpeedPx = with(density) { 620.dp.toPx() }

    // Progressive edge auto-scroll loop while dragging near top or bottom of visible content area.
    LaunchedEffect(state.draggingKey) {
        val key = state.draggingKey ?: return@LaunchedEffect
        var lastFrameNanos = 0L
        var holdSec = 0f
        var lastDir = 0

        while (state.draggingKey == key) {
            val dtSec = withFrameNanos { frameNanos ->
                val dt = if (lastFrameNanos == 0L) 0f else ((frameNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                lastFrameNanos = frameNanos
                dt
            }
            if (dtSec <= 0f) continue

            val layoutInfo = listState.layoutInfo
            val draggedInfo = layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }
            if (draggedInfo == null) {
                holdSec = 0f
                lastDir = 0
                continue
            }
            // Wait for Compose layout to reflect any swap from the previous frame before scrolling further.
            if (draggedInfo.index != state.draggingIndex + headerItemCount) {
                continue
            }

            val visibleTop = 0f
            val visibleBottom = (layoutInfo.viewportEndOffset - layoutInfo.afterContentPadding)
                .toFloat()
                .coerceAtLeast(visibleTop + 1f)
            // Use raw (unclamped) finger position so holding at or past the dock gives full proximity.
            val draggedTop = state.rawDesiredTopInList(layoutInfo)
            val draggedBottom = draggedTop + draggedInfo.size

            var dir = 0
            var proximity = 0f
            if (draggedTop < visibleTop + edgeZonePx && listState.canScrollBackward) {
                dir = -1
                proximity = ((visibleTop + edgeZonePx - draggedTop) / edgeZonePx).coerceIn(0.15f, 1f)
            } else if (draggedBottom > visibleBottom - edgeZonePx && listState.canScrollForward) {
                dir = 1
                proximity = ((draggedBottom - (visibleBottom - edgeZonePx)) / edgeZonePx).coerceIn(0.15f, 1f)
            }

            if (dir != 0) {
                if (dir != lastDir) {
                    holdSec = 0f
                    lastDir = dir
                }
                holdSec += dtSec
                // Smoothstep acceleration from gentle start (95 dp/s) to capped max (620 dp/s) over ~2.4s.
                val t = (holdSec / 2.4f).coerceIn(0f, 1f)
                val eased = t * t * (3f - 2f * t)
                val speed = (minSpeedPx + (maxSpeedPx - minSpeedPx) * eased) * (0.45f + 0.55f * proximity)
                val consumed = try {
                    listState.scrollBy(dir * speed * dtSec)
                } catch (_: CancellationException) {
                    // Stay alive if requestScrollToItem interrupted scrollBy; rethrow if scope cancelled.
                    currentCoroutineContext().ensureActive()
                    0f
                }
                if (consumed != 0f) {
                    state.checkAndSwap()
                }
            } else {
                holdSec = 0f
                lastDir = 0
            }
        }
    }

    return state
}
