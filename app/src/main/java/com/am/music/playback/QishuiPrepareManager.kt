package com.am.music.playback

import android.content.Context
import android.net.Uri
import com.am.music.data.model.OnlinePlatform
import com.am.music.data.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * 汽水「整首解密再播」管理器。
 *
 * 之前汽水是边下边解边播：流式链路对大多数场景够用，但弱网下中后段容易卡顿，
 * 解密过程也吃 CPU 抢音频缓冲。现在起播前把密文整首拉下来、一次性解成明文 M4A
 * 落缓存，再交给播放器——播放阶段零网络零解密，seek 也不用等 CDN。
 *
 * 进度经 [states] 暴露给播放页：显示「正在解密汽水音源 · 45%」这类等待文案。
 * 解密失败时 resolve 返回 null，调用方回退到原来的流式解密链路，播不会断。
 *
 * 缓存目录 cacheDir/qishui_play：同一首歌（同一 key）第二次播放直接复用，
 * 目录超过 [MAX_DIR_BYTES] 时按最后修改时间从旧到新清理。
 */
class QishuiPrepareManager(context: Context) {

    /** 单首歌的解密准备进度：progress ∈ 0..1，stage 是给用户看的一句话。 */
    data class PrepareState(
        val songKey: String,
        val progress: Float,
        val stage: String,
    )

    // filesDir（持久）：与网易/QQ 的下载、缓存同一待遇，不随系统清缓存消失，离线可听
    private val dir = File(context.filesDir, "qishui_music").apply { mkdirs() }

    private val _states = MutableStateFlow<Map<String, PrepareState>>(emptyMap())
    val states: StateFlow<Map<String, PrepareState>> = _states.asStateFlow()

    private val mutex = Mutex()

    /** 汽水密文直链 → 已解密的本地文件 Song；失败返回 null（回退流式）。 */
    suspend fun resolveFull(song: Song, url: String, keyHex: String): Song? {
        if (song.platform != OnlinePlatform.QISHUI) return null
        val final = fileFor(song)
        if (final.exists() && final.length() > 0) return songAt(song, final)
        // 成功后不再回写 100% 状态：prepare 的 finally 已经清掉等待卡，
        // 这里再 update 会把「解密完成 100%」永久留在 states 里，播放页卡片关不掉
        return runCatching { mutex.withLock { prepare(song, url, keyHex, final) } }.getOrNull()
    }

    private suspend fun prepare(song: Song, url: String, keyHex: String, final: File): Song? =
        withContext(Dispatchers.IO) {
            val part = File(dir, final.name + ".part")
            part.delete()

            update(song.key, 0f, "连接汽水音源")
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 10_000
                conn.readTimeout = 20_000
                conn.instanceFollowRedirects = true
                val total = conn.contentLengthLong.takeIf { it > 0 } ?: -1L

                conn.inputStream.use { input ->
                    java.io.FileOutputStream(part).use { out ->
                        val buf = ByteArray(128 * 1024)
                        var read = 0L
                        var lastTick = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            read += n
                            // 进度节流：每 200ms 报一次，别把 StateFlow 刷出花
                            val now = System.currentTimeMillis()
                            if (now - lastTick > 200) {
                                lastTick = now
                                val p = if (total > 0) (read.toFloat() / total).coerceIn(0f, 1f) else 0f
                                update(song.key, p * 0.9f, "下载整首音源")
                            }
                        }
                    }
                }

                update(song.key, 0.92f, "整体解密中")
                decryptQishuiAudioFile(part, keyHex)
                if (!part.renameTo(final)) {
                    part.copyTo(final, overwrite = true)
                    part.delete()
                }
                prune()
                songAt(song, final)
            } finally {
                conn.disconnect()
                _states.value = _states.value - song.key
            }
        }

    /**
     * 离线首选：这首歌解密好的本地文件在不在。在就把 file:// 的 Song 直接给播放器，
     * resolve 不再碰网络——断网也能听（与网易/QQ 命中缓存/下载同一待遇）。
     */
    fun cachedSong(song: Song): Song? {
        if (song.platform != OnlinePlatform.QISHUI) return null
        val file = fileFor(song)
        if (!file.exists() || file.length() <= 0) return null
        return songAt(song, file)
    }

    private fun songAt(song: Song, file: File): Song = song.copy(
        uri = Uri.fromFile(file),
        streamUrl = null,
        cachedQuality = null,
    )

    private fun fileFor(song: Song): File =
        File(dir, song.key.replace(':', '_').replace('/', '_') + ".m4a")

    private fun update(key: String, progress: Float, stage: String) {
        _states.value = _states.value + (key to PrepareState(key, progress, stage))
    }

    /** 缓存超出上限时从旧到新删，正在播的（刚写入的）天然最晚被删。 */
    private fun prune() {
        val files = dir.listFiles() ?: return
        var total = files.sumOf { it.length() }
        if (total <= MAX_DIR_BYTES) return
        files.sortedBy { it.lastModified() }.forEach { f ->
            if (total <= MAX_DIR_BYTES) return
            val size = f.length()
            if (f.delete()) total -= size
        }
    }

    private companion object {
        const val MAX_DIR_BYTES = 512L * 1024 * 1024
    }
}
