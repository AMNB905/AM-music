package com.am.music.playback

import com.am.music.data.model.Song
import com.am.music.data.online.OnlineMusicRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 汽水推荐流的进程级续载控制器。
 *
 * 之前续载逻辑放在 OnlineMusicViewModel 里：ViewModel 随导航出栈被销毁后 feedActive 一并丢失，
 * 表现为「切完 6 首就不再加载新歌」。挪到 AppContainer 常驻后与页面生命周期解耦——
 * 用户切 tab、进播放页、杀掉界面，只要进程活着就续载。
 *
 * 触发口径：
 * - 播放状态每次变化都检查一次（队尾剩 ≤ [PREFETCH_THRESHOLD] 首就拉下一批）；
 * - 另加一条周期兜底 tick：快进快切时 state 变化很密，但万一卡在阈值边界没触发，
 *   每 [TICK_MS] 也会补一次检查；
 * - 队列上下文被换掉（当前歌不在推荐流集合里）就自动退出，不污染正常播放。
 */
class QishuiFeedController(
    private val playbackManager: PlaybackManager,
    private val repository: OnlineMusicRepository,
    private val scope: CoroutineScope,
) {
    private var active = false
    private val fed = mutableListOf<Song>()
    private var inFlight = false

    init {
        scope.launch {
            playbackManager.state.collect { check(it) }
        }
        // 兜底 tick：常驻但 inactive 时 check 直接返回，零请求零开销
        scope.launch {
            while (true) {
                delay(TICK_MS)
                check(playbackManager.state.value)
            }
        }
    }

    /** 汽水推荐入口：拉第一批 → 整条入队起播 → 回调打开播放页。 */
    fun start(onError: (String) -> Unit, onReady: () -> Unit) {
        if (inFlight) return
        inFlight = true
        scope.scopeLaunch {
            val songs = fetch(emptyList(), 1)
            inFlight = false
            if (songs.isNullOrEmpty()) {
                onError("推荐流暂时取不到，检查网络")
                return@scopeLaunch
            }
            active = true
            fed.clear()
            fed.addAll(songs)
            playbackManager.playContext(songs, 0)
            onReady()
        }
    }

    private fun check(state: PlaybackState) {
        if (!active) return
        val current = state.currentSong
        // 用户去播别的歌（队列里已经没有推荐流成员）→ 退出续载，别把推荐混进正常队列
        if (current != null && fed.none { it.key == current.key }) {
            stop()
            return
        }
        val remaining = state.queue.size - state.currentIndex - 1
        if (remaining > PREFETCH_THRESHOLD || inFlight) return
        inFlight = true
        scope.scopeLaunch {
            val added = fetch(fed.map { it.id }, fed.size / FEED_BATCH + 1)
            inFlight = false
            if (!added.isNullOrEmpty()) {
                // 只接真正的新歌：服务端偶发重复时不去重会污染队列去重逻辑
                val known = fed.map { it.key }.toSet()
                val fresh = added.filter { it.key !in known }
                if (fresh.isNotEmpty()) {
                    fed.addAll(fresh)
                    playbackManager.playNextAll(fresh)
                }
            }
        }
    }

    private fun stop() {
        active = false
        fed.clear()
    }

    private suspend fun fetch(played: List<String>, session: Int): List<Song>? {
        var result: List<Song>? = null
        repeat(INITIAL_ATTEMPTS) { attempt ->
            result = runCatching { repository.feedSongs(played, session) }.getOrNull()
            if (result != null) return@repeat
            if (attempt < INITIAL_ATTEMPTS - 1) delay(RETRY_DELAY_MS * (attempt + 1))
        }
        return result
    }

    private companion object {
        const val FEED_BATCH = 6
        const val PREFETCH_THRESHOLD = 3
        const val INITIAL_ATTEMPTS = 3
        const val RETRY_DELAY_MS = 1200L

        /** 兜底 tick 周期：比轮询阈值松，只为补漏，不制造额外请求。 */
        const val TICK_MS = 8_000L
    }
}

private fun CoroutineScope.scopeLaunch(block: suspend () -> Unit): Job = launch { runCatching { block() } }
