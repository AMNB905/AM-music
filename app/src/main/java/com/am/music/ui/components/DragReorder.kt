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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** 行高的默认值：拖动排序靠它换算「挪了几格」。 */
val DRAG_ROW_HEIGHT = 68.dp

/** 手指进到这个距离以内，就开始自动滚屏。 */
private val DRAG_EDGE = 96.dp

/** 自动滚屏每帧走多远：约 4 行/秒，快但不飘。 */
private val AUTO_SCROLL_STEP = 11.dp

/**
 * 长按拎起一行的拖拽排序现场。
 *
 * 播放队列和歌单详情本来各写一套：队列是长按整行拎起来、跟着手指走、
 * 越半行换一格、到边缘自己滚，歌单那边是拖右边的小把手、换格还是库里的默认动画。
 * 同一个动作两种手感，用户一眼就看出来。这里把「拎起来」的那套收成一份，
 * 两处共用：以后调手感只改这里，不会再跑偏。
 *
 * **拖动期间列表顺序一点不动**。早期做法是「越半行就真换一格」，于是那一格要跟着
 * 列表重排走一遍动画，动画还没落位时被拎的行就已经跳到新格子，看上去就是「卡片被
 * 交换动画拽走、不跟手」。现在的做法是：
 *
 * - 被拎那行原地不动，位移就是手指走的那一段（[offsetFor]），不掺任何列表动画；
 * - 起点到落点之间的行整体让开一行（[shiftFor]），瞬间让位，不做交换动画；
 * - 松手才把「从第几格挪到第几格」一次性交给 [onMove]，再由 [onFinished] 落库。
 *
 * 副作用是列表在拖动期间根本不需要重组顺序，也就不存在「一格位置追着动画跑」。
 */
class DragReorderState internal constructor(
    private val listState: LazyListState,
    rowHeightPx: Float,
    private val edgePx: Float,
    private val scrollStepPx: Float,
    private val haptics: HapticFeedback,
    private val itemCount: () -> Int,
    private val onMove: (from: Int, to: Int) -> Unit,
    private val onFinished: () -> Unit,
) {
    /**
     * 一行的实际高度。默认值只是个起点，真值由行自己量出来
     * （[updateRowHeight]）：差 2dp 看着无所谓，连挪十行就会让卡片和手指错开半格。
     */
    private var rowHeightPx by mutableFloatStateOf(rowHeightPx)

    /** 行量到自己的高度后回填，让「挪一格」= 一行，不多不少。 */
    internal fun updateRowHeight(px: Float) {
        if (px > 0f && px != rowHeightPx) rowHeightPx = px
    }
    /** 正在被拎着的那一行的 key（同一个列表里同曲重复时带后缀，别用 song.key）。 */
    var draggingKey by mutableStateOf<String?>(null)
        private set

    /** 拎起来时它在第几格；拖动期间这个下标不变。 */
    private var startIndex by mutableIntStateOf(-1)

    /** 手指相对按下点走过的像素，含自动滚屏补进来的那部分。 */
    private var dragOffset by mutableFloatStateOf(0f)

    /** 松手会落在第几格。 */
    private var targetIndex by mutableIntStateOf(-1)

    /** 拖到列表上下边缘时自动滚屏的方向：-1 往上、1 往下、0 不滚。 */
    var autoScrollDir by mutableIntStateOf(0)
        private set

    val isDragging: Boolean get() = draggingKey != null

    fun dragging(key: String): Boolean = draggingKey == key

    /** 被拎那行要叠的位移：纯手指位移，别的行是 0。 */
    fun offsetFor(key: String): Float = if (draggingKey == key) dragOffset else 0f

    /** 拎起来那一刻它在视口里的顶部（px），用来把空中的卡片接到手指上。 */
    private var startTopPx = 0f

    /**
     * 被拎那行此刻应该出现在视口里的顶部。
     *
     * 拖动层直接按这个值画卡片，不经过 LazyColumn 排版：列表怎么滚、别的行怎么让位，
     * 都动不到它——上一版就是因为卡片还挂在列表格子里，格子的位置一变（哪怕没有动画）
     * 看起来就是「卡片上下跳一下」。
     */
    val overlayTopPx: Float get() = startTopPx + dragOffset

    /**
     * 其它行给被拎那行让出的空位：起点到落点之间的整段各让一行，
     * 其余的 0。瞬间生效，不做插值动画。
     */
    fun shiftFor(index: Int): Float {
        if (draggingKey == null || index == startIndex) return 0f
        return when {
            targetIndex > startIndex && index in (startIndex + 1)..targetIndex -> -rowHeightPx
            targetIndex < startIndex && index in targetIndex until startIndex -> rowHeightPx
            else -> 0f
        }
    }

    internal fun start(key: String, index: Int) {
        draggingKey = key
        startIndex = index
        targetIndex = index
        dragOffset = 0f
        autoScrollDir = 0
        // 记下它此刻在视口里的真实顶部：空中的卡片从这里起步，之后只听手指的
        startTopPx = listState.layoutInfo.visibleItemsInfo
            .firstOrNull { it.key == key }?.offset?.toFloat() ?: 0f
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
    }

    internal fun drag(deltaY: Float) {
        if (startIndex < 0) return
        dragOffset += deltaY
        clampOffset()
        retarget()
        updateAutoScroll()
    }

    internal fun stop() {
        if (draggingKey == null) return
        val from = startIndex
        val to = targetIndex
        // 先把拖动现场收掉：位移归零和顺序变更在同一次重组里生效，落位才不会闪一下
        draggingKey = null
        startIndex = -1
        targetIndex = -1
        dragOffset = 0f
        autoScrollDir = 0
        if (from >= 0 && to >= 0 && from != to) onMove(from, to)
        // 松手才落库：一次提交，而不是每挪一格提交一次
        onFinished()
    }

    /** 不让卡片被拎出列表首尾之外。 */
    private fun clampOffset() {
        val count = itemCount()
        if (startIndex < 0 || count <= 0) return
        val min = -startIndex.toFloat() * rowHeightPx
        val max = (count - 1 - startIndex).toFloat() * rowHeightPx
        dragOffset = dragOffset.coerceIn(min, max)
    }

    /** 按手指走过的距离换算落点：过一行就换一格，全程不改列表顺序。 */
    private fun retarget() {
        val count = itemCount()
        if (startIndex < 0 || count <= 0) return
        val steps = (dragOffset / rowHeightPx).roundToInt()
        val next = (startIndex + steps).coerceIn(0, count - 1)
        if (next != targetIndex) {
            targetIndex = next
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    /** 按被拎那行此刻在屏幕上的位置，决定要不要开始滚屏。 */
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

    /** 滚屏一帧：列表滚走的距离补进位移，卡片才钉在手指下不动。 */
    internal suspend fun scrollOneFrame() {
        if (autoScrollDir == 0) return
        val consumed = listState.scrollBy(scrollStepPx * autoScrollDir)
        if (consumed == 0f) {
            // 已经滚到头了，别再空转
            autoScrollDir = 0
            return
        }
        dragOffset += consumed
        clampOffset()
        retarget()
    }
}

/**
 * 建一份拖拽排序现场。[itemCount] 是「当前列表长度」的实时读取。
 * [onMove] 松手时调一次，用 from/to 两个绝对下标表达「这一行挪到那一格」。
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
        this
            // 行高以量出来的为准：写死的 68dp 与真实行差 2dp，连拖十来行卡片就会和手指错开
            .onSizeChanged { state.updateRowHeight(it.height.toFloat()) }
            .pointerInput(key) {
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
