package com.am.music.ui.online

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.am.music.AppContainer
import com.am.music.data.model.Song
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 汽水推荐流（刷音乐）。
 *
 * 数据口径（对齐汽水 `luna/pc/feed/song-tab`，经服务端 `qs/api/feed` 签名直调）：
 * - 每轮固定 6 首，无 cursor：把已拿到的 track id 全量回传（played），服务端去重换新；
 * - [session] 对应客户端 mix_session_count，随轮次递增；
 * - 会话内累积、顺序播放：整个列表就是一条「刷音乐」队列，上滑=下一首。
 *
 * 可靠性口径：
 * - **失败 ≠ 没有更多**。请求失败（null）永远不置 exhausted，首屏自动重连
 *   [INITIAL_ATTEMPTS] 次、追加失败由 UI 提示并可重试——以前失败一次就永久停载，
 *   6 首刷完就只剩播放器自己的列表循环，是这次最伤体验的坑；
 * - 只有服务端明确返回空轮（成功但 0 首）才认为流真的到头了。
 */
class QishuiFeedViewModel(private val container: AppContainer) : ViewModel() {

    data class UiState(
        val songs: List<Song> = emptyList(),
        val loading: Boolean = false,
        /** 首屏连 [INITIAL_ATTEMPTS] 次都没拉到：给整页错误态，区别于「还有下一页在加载」。 */
        val initialFailed: Boolean = false,
        /** 首屏自动重连进行到第几次（1 起），错误页/加载页都能看到进度。 */
        val initialRetry: Int = 0,
        val refreshing: Boolean = false,
        /** 追加下一轮失败：页脚提示可重试，不影响当前页播放。 */
        val loadMoreFailed: Boolean = false,
    )

    private val _state = MutableStateFlow(UiState())
    val state = _state.asStateFlow()

    /** 新一轮 6 首入队完成；UI 收到后若正在播队尾，就把它们接进播放队列。 */
    private val _appended = MutableSharedFlow<List<Song>>(extraBufferCapacity = 1)
    val appended = _appended.asSharedFlow()

    /** 会话代次：refresh 换一批时 +1，旧代的迟到结果直接丢弃，防止和 refresh 抢写。 */
    private var generation = 0

    /** 是否还有下一轮：只有服务端成功返回空轮才置真。 */
    private var exhausted = false

    private var inFlight = false

    init {
        loadMore()
    }

    /**
     * 追加下一轮 6 首。剩余 ≤ [PREFETCH_THRESHOLD] 首时由 UI 调用；
     * played 传当前已加载的全部 id——服务端按它去重，天然不会拿到重复歌。
     */
    fun loadMore() {
        if (exhausted) return
        if (inFlight || _state.value.refreshing) return
        inFlight = true
        val gen = generation
        viewModelScope.launch {
            val initial = _state.value.songs.isEmpty()
            if (initial) {
                _state.update { it.copy(loading = true, initialFailed = false, initialRetry = 0) }
            } else {
                _state.update { it.copy(loading = true, loadMoreFailed = false) }
            }

            // 首屏多试几次：进页第一次请求经常撞上服务端冷启动/网络抖动，
            // 直接弹错误页太伤——自动重连，界面能看到「第 n 次」。
            val attempts = if (initial) INITIAL_ATTEMPTS else 1
            var result: List<Song>? = null
            for (attempt in 1..attempts) {
                if (initial) _state.update { it.copy(initialRetry = attempt) }
                val played = _state.value.songs.map { it.id }
                val session = played.size / FEED_BATCH + 1
                result = runCatching {
                    container.onlineMusicRepository.feedSongs(played, session)
                }.getOrNull()
                if (result != null) break
                if (attempt < attempts) delay(RETRY_DELAY_MS * attempt)
            }

            if (gen != generation) return@launch  // 中途被 refresh 作废
            inFlight = false
            when {
                // 请求失败：绝不置 exhausted，留给 UI 重试入口和下一次翻页再试
                result == null -> _state.update {
                    if (it.songs.isEmpty()) {
                        it.copy(loading = false, initialFailed = true, initialRetry = 0)
                    } else {
                        it.copy(loading = false, loadMoreFailed = true)
                    }
                }
                // 服务端确认没有更多：这才算真的刷到头
                result.isEmpty() -> _state.update { it.copy(loading = false) }.also { exhausted = true }
                else -> {
                    _state.update {
                        it.copy(
                            songs = it.songs + result,
                            loading = false,
                            initialFailed = false,
                            initialRetry = 0,
                            loadMoreFailed = false,
                        )
                    }
                    _appended.tryEmit(result)
                }
            }
        }
    }

    /** 用户手动换一批：清空重来，重新起播。 */
    fun refresh() {
        if (_state.value.refreshing) return
        generation++
        exhausted = false
        inFlight = false
        _state.update { it.copy(refreshing = true, initialFailed = false, loadMoreFailed = false) }
        viewModelScope.launch {
            val result = runCatching {
                container.onlineMusicRepository.feedSongs(emptyList(), 1)
            }.getOrNull()
            _state.update {
                it.copy(
                    songs = result ?: it.songs,
                    refreshing = false,
                    initialFailed = result != null && result.isEmpty(),
                )
            }
            if (result != null && result.isNotEmpty()) _appended.tryEmit(result)
        }
    }

    companion object {
        const val FEED_BATCH = 6
        const val PREFETCH_THRESHOLD = 3
        const val INITIAL_ATTEMPTS = 3
        const val RETRY_DELAY_MS = 1200L
    }
}
