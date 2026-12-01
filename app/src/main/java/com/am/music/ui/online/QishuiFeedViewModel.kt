package com.am.music.ui.online

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.am.music.AppContainer
import com.am.music.data.model.Song
import kotlinx.coroutines.flow.MutableStateFlow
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
 */
class QishuiFeedViewModel(private val container: AppContainer) : ViewModel() {

    data class UiState(
        val songs: List<Song> = emptyList(),
        val loading: Boolean = false,
        /** 首屏 6 首都没拉到（断网/签名失败）：给整页错误态，区别于「还有下一页在加载」。 */
        val initialFailed: Boolean = false,
        val refreshing: Boolean = false,
    )

    private val _state = MutableStateFlow(UiState())
    val state = _state.asStateFlow()

    /** 是否还有下一轮：由最近一次请求的结果决定（服务端 has_more 恒 true，本轮空了就当没了）。 */
    private var exhausted = false

    init {
        loadMore()
    }

    /**
     * 追加下一轮 6 首。剩余 ≤ [PREFETCH_THRESHOLD] 首时由 UI 调用；
     * [playedIds] 传当前已加载的全部 id——服务端按它去重，天然不会拿到重复歌。
     */
    fun loadMore() {
        val current = _state.value
        if (exhausted) return
        if (current.loading || current.refreshing) return
        _state.update { it.copy(loading = true, initialFailed = current.songs.isEmpty()) }
        viewModelScope.launch {
            val playedIds = _state.value.songs.map { it.id }
            val session = playedIds.size / FEED_BATCH + 1
            val added = runCatching {
                container.onlineMusicRepository.feedSongs(playedIds, session)
            }.getOrDefault(emptyList())
            _state.update {
                if (it.songs.isEmpty() && added.isEmpty()) {
                    it.copy(loading = false, initialFailed = true)
                } else {
                    it.copy(
                        songs = it.songs + added,
                        loading = false,
                        initialFailed = false,
                    )
                }
            }
            if (added.isEmpty()) exhausted = true
        }
    }

    /** 用户手动换一批：清空重来，重新起播。 */
    fun refresh() {
        if (_state.value.refreshing) return
        exhausted = false
        _state.update { it.copy(refreshing = true, initialFailed = false) }
        viewModelScope.launch {
            val added = runCatching {
                container.onlineMusicRepository.feedSongs(emptyList(), 1)
            }.getOrDefault(emptyList())
            _state.update {
                it.copy(
                    songs = added,
                    refreshing = false,
                    initialFailed = added.isEmpty(),
                )
            }
        }
    }

    companion object {
        const val FEED_BATCH = 6
        const val PREFETCH_THRESHOLD = 3
    }
}
