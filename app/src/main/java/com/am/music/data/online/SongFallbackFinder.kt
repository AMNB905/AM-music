package com.am.music.data.online

import com.am.music.data.model.OnlinePlatform
import com.am.music.data.model.Song
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * 「这首在别的音源也有」的兜底探测（0.7.45）。
 *
 * 场景：歌单/队列里存的都是 QQ 音源，QQ 的直链断了（版权下架、接口抽风、会员到期），
 * 以前只能提示「这首放不了」，用户得自己跑去搜索再换一首加进队列。
 *
 * 现在：按「歌名 + 主歌手」去其余三个音源搜，挑标题一模一样、歌手对得上的那一首，
 * 解析出能播的地址，交给播放器弹窗问用户要不要切过去（**不自动切**，
 * 因为不同平台的码率/版本可能不同，替用户决定容易挨骂）。
 *
 * 几个刻意的取舍：
 * - 只搜前 [SEARCH_PLATFORMS] 个平台、每个平台只看前几条：这是播放失败时的补救，
 *   不能让用户为了听下一首等上十几秒；
 * - 结果按 songKey 缓存 [CACHE_TTL_MS]：一首歌连着失败两次不必再搜一遍；
 * - 匹配宁缺毋滥：标题必须全等（去掉括号里的 Live/伴奏等后缀后），
 *   歌手只要有一方包含另一方就算对上——避免把翻唱/同名不同曲塞给用户。
 */
class SongFallbackFinder(private val repository: OnlineMusicRepository) {

    private companion object {
        /** 什么时候按「同名但版本不同」算同一首：标题归一化后必须全等。 */
        const val CACHE_TTL_MS = 10 * 60 * 1000L
        const val MAX_CANDIDATES_PER_PLATFORM = 8
    }

    private data class Hit(val candidate: Song, val at: Long)

    private val cache = HashMap<String, Hit?>()

    /** 找到并解析好一首可播的同款；找不到返回 null。 */
    suspend fun find(song: Song): Song? {
        if (song.platform == null) return null
        cache[song.key]?.let { hit ->
            if (System.currentTimeMillis() - hit.at < CACHE_TTL_MS) return hit.candidate
        }
        val keyword = "${cleanTitle(song.title)} ${primaryArtist(song.artist)}".trim()
        if (keyword.isBlank()) return null

        val platforms = OnlinePlatform.entries
            .filter { it != song.platform }
            .sortedBy { order(it, song.platform) }

        val found = coroutineScope {
            platforms.map { platform ->
                async {
                    val list = runCatching { repository.search(keyword, platform) }
                        .getOrDefault(emptyList())
                    bestMatch(song, list)?.let { runCatching { repository.resolve(it) }.getOrNull() }
                }
            }.awaitAll().firstOrNull { it != null }
        }
        cache[song.key] = found?.let { Hit(it, System.currentTimeMillis()) }
        return found
    }

    /** 优先顺序：网易 → 汽水 → 波点（QQ 是常见默认源，通常已经失败）。 */
    private fun order(platform: OnlinePlatform, origin: OnlinePlatform?): Int = when {
        platform == origin -> 99
        platform == OnlinePlatform.NETEASE -> 0
        platform == OnlinePlatform.QISHUI -> 1
        platform == OnlinePlatform.BODIAN -> 2
        else -> 3
    }

    private fun bestMatch(song: Song, candidates: List<Song>): Song? {
        val targetTitle = cleanTitle(song.title)
        val targetArtist = primaryArtist(song.artist)
        return candidates
            .take(MAX_CANDIDATES_PER_PLATFORM)
            .filter { cleanTitle(it.title) == targetTitle }
            .filter { artistMatches(targetArtist, primaryArtist(it.artist)) }
            .maxByOrNull { if (it.durationMs > 0 && song.durationMs > 0) -kotlin.math.abs(it.durationMs - song.durationMs) else 0L }
    }

    private fun artistMatches(a: String, b: String): Boolean {
        if (a.isBlank() || b.isBlank()) return true
        return a.contains(b, ignoreCase = true) || b.contains(a, ignoreCase = true)
    }

    private fun primaryArtist(raw: String): String =
        raw.split("/", "、", ",", "&", "feat.", "Feat.").firstOrNull()?.trim().orEmpty()

    /** 去掉「(Live)」「【伴奏】」「- Remix」这类版本后缀与全部空白标点，只留主体歌名。 */
    private fun cleanTitle(raw: String): String {
        var text = raw
        listOf(
            Regex("[(（\\[【].*?[)）\\]】]"),
            Regex("\\s-\\s.*$"),
        ).forEach { text = text.replace(it, "") }
        return text.replace(Regex("[\\s\\p{Punct}·、，。！？!?.,'\"“”‘’]"), "").lowercase()
    }
}
