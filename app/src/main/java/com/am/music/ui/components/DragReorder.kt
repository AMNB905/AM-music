package com.am.music.ui.components

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 行高的默认值：拖动排序靠它换算「挪了几格」。 */
val DRAG_ROW_HEIGHT = 68.dp

/** 手指进到这个距离以内，就开始自动滚屏。 */
private val DRAG_EDGE = 96.dp

/** 自动滚屏每帧走多远：约 4 行/秒，快但不飘。 */
private val AUTO_SCROLL_STEP = 11.dp

/** 一帧里最多补几次位，防止极端滚动下一直循环。 */
private const val MAX_SWAPS_PER_FRAME = 6

/**
 * 长按拎起一行的拖拽排序现场。
 *
 * 播放队列和歌单详情本来各写一套：队列是长按整行拎起来、跟着手指走、
 * 越半行换一格、到边缘自己滚，歌单那边是拖右边的小把手、换格还是库里的默认动画。
 * 同一个动作两种手感，用户一眼就看出来。这里把「拎起来」的那套收成一份，
 * 两处共用：以后调手感只改这里，不会再跑偏。
 *
 * 状态只描述「谁被拎着、偏了多少」；真正的顺序变更交给 [onMove]，
 * 松手才落库交给 [onFinished]——和队列原来的做法一致。
 */
class DragReorderState internal constructor(
    private val listState: LazyListState,
    private val rowHeightPx: Float,
    private val edgePx: Float,
    private val scrollStepPx: Float,
    private val haptics: HapticFeedback,
    private val itemCount: () -> Int,
    private val onMove: (from: Int, to: Int) -> Unit,
    private val onFinished: () -> Unit,
) {
    /** 正在被拎着的那一行的 key（同一个列表里同曲重复时带后缀，别用 song.key）。 */
    var draggingKey by mutableStateOf<String?>(null)
        private set

    /** 它此刻停在第几格——拖动期间以屏幕顺序为准。 */
    private var dragIndex by mutableIntStateOf(-1)

    /** 相对自己那一格偏了多少像素。 */
    private var dragOffset by mutableFloatStateOf(0f)

    /** 拖到列表上下边缘时自动滚屏的方向：-1 往上、1 往下、0 不滚。 */
    var autoScrollDir by mutableIntStateOf(0)
        private set

    val isDragging: Boolean get() = draggingKey != null

    fun dragging(key: String): Boolean = draggingKey == key

    /** 被拖那行要叠的位移；其它行是 0，交给列表自己做落位动画。 */
    fun offsetFor(key: String): Float = if (draggingKey == key) dragOffset else 0f

    internal fun start(key: String, index: Int) {
        draggingKey = key
        dragIndex = index
        dragOffset = 0f
        autoScrollDir = 0
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
    }

    internal fun drag(deltaY: Float) {
        if (dragIndex < 0) return
        dragOffset += deltaY
        settle()
        updateAutoScroll()
    }

    internal fun stop() {
        if (draggingKey == null) return
        // 松手才把新顺序同步出去：一次提交，而不是每换一格一次
        onFinished()
        draggingKey = null
        dragIndex = -1
        dragOffset = 0f
        autoScrollDir = 0
    }

    /** 越半行就真的换一格：换完把偏移折算回去，手感还是「拎在手里」。 */
    private fun settle() {
        var guard = 0
        while (guard++ < MAX_SWAPS_PER_FRAME) {
            val count = itemCount()
            if (dragIndex < 0) return
            if (dragOffset > rowHeightPx / 2f && dragIndex < count - 1) {
                onMove(dragIndex, dragIndex + 1)
                dragIndex++
                dragOffset -= rowHeightPx
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            } else if (dragOffset < -rowHeightPx / 2f && dragIndex > 0) {
                onMove(dragIndex, dragIndex - 1)
                dragIndex--
                dragOffset += rowHeightPx
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            } else {
                return
            }
        }
    }

    /** 按被拖那行当前在屏幕上的位置，决定要不要开始滚屏。 */
    private fun updateAutoScroll() {
        val key = draggingKey
        if (key == null) {
            autoScrollDir = 0
            return
        }
        val info = listState.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.key == key } ?: return
        val viewportH = info.viewportSize.height
        if (viewportH <= 0) return
        val top = item.offset + dragOffset
        val bottom = top + rowHeightPx
        autoScrollDir = when {
            top < edgePx -> -1
            bottom > viewportH - edgePx -> 1
            else -> 0
        }
    }

    /** 滚屏一帧：滚过的像素补给被拖那行，它才不会掉队。 */
    internal suspend fun scrollOneFrame() {
        val consumed = listState.scrollBy(scrollStepPx * autoScrollDir)
        if (consumed == 0f) return
        dragOffset += consumed
        settle()
    }
}

/**
 * 建一份拖拽排序现场。[itemCount] 必须是「当前列表长度」的实时读取（拖动中会变），
 * [onMove] 用 from/to 两个绝对下标表达「相邻互换」。
 */
@Composable
fun rememberDragReorderState(
    listState: LazyListState,
    itemCount: () -> Int,
    onMove: (from: Int, to: Int) -> Unit,
    onFinished: () -> Unit,
    rowHeight: Dp = DRAG_ROW_HEIGHT,
): DragReorderState {
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    // 排序一变，回调就是新的一份：手势节点不重启，但要一直拿到最新的那几个 lambda
    val countState = rememberUpdatedState(itemCount)
    val moveState = rememberUpdatedState(onMove)
    val finishState = rememberUpdatedState(onFinished)

    val state = remember(listState, rowHeight, density, haptics) {
        DragReorderState(
            listState = listState,
            rowHeightPx = with(density) { rowHeight.toPx() },
            edgePx = with(density) { DRAG_EDGE.toPx() },
            scrollStepPx = with(density) { AUTO_SCROLL_STEP.toPx() },
            haptics = haptics,
            itemCount = { countState.value() },
            onMove = { from, to -> moveState.value(from, to) },
            onFinished = { finishState.value() },
        )
    }

    // 滚屏循环：手指停在边缘就不动，列表自己走
    LaunchedEffect(state.autoScrollDir, state.draggingKey) {
        if (state.draggingKey == null || state.autoScrollDir == 0) return@LaunchedEffect
        while (state.draggingKey != null) {
            if (state.autoScrollDir == 0) break
            state.scrollOneFrame()
            withFrameNanos { }
        }
    }

    return state
}

/**
 * 长按整行拎起来拖动。[index] 跟着行一起更新，手势节点不重启也能拿到新下标。
 */
@Composable
fun Modifier.dragToReorder(
    state: DragReorderState,
    key: String,
    index: Int,
    enabled: Boolean = true,
): Modifier {
    val indexState = rememberUpdatedState(index)
    return if (!enabled) {
        this
    } else {
        pointerInput(key) {
            detectDragGesturesAfterLongPress(
                onDragStart = { state.start(key, indexState.value) },
                onDrag = { change, amount ->
                    change.consume()
                    state.drag(amount.y)
                },
                onDragEnd = { state.stop() },
                onDragCancel = { state.stop() },
            )
        }
    }
}
