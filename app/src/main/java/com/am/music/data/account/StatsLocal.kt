package com.am.music.data.account

import org.json.JSONArray
import org.json.JSONObject

/**
 * 本地徽章规则 + 成就快照编解码（0.7.45）。
 *
 * 动机：成就页以前每次进都要等 `profile-stats` 一次网络往返，断网或服务抖动时
 * 就只能看到「正在统计…」。现在先渲染「上次云端快照 + 本地收藏/歌单实时计数」，
 * 云端回来再整块替换（[AchievementSection]），用户永远不用盯着转圈。
 *
 * 规则与服务端 `internal/accounts/handlers_stats.go` 的 badgeSpecs **逐字一致**，
 * 两边各算一遍必须得出同样的徽章，否则会出现「本地显示已解锁、云端又变灰」。
 */
object BadgeSpecs {

    data class Spec(
        val id: String,
        val emoji: String,
        val name: String,
        val desc: String,
        val target: Int,
        val field: String,
    )

    val ALL: List<Spec> = listOf(
        Spec("first", "🌱", "初听", "播放第一首歌", 1, "playCount"),
        Spec("songs100", "📀", "百曲藏家", "听过 100 首不同的歌", 100, "totalSongs"),
        Spec("songs500", "💿", "曲库猎人", "听过 500 首不同的歌", 500, "totalSongs"),
        Spec("plays1000", "🎧", "千曲不倦", "累计播放 1000 次", 1000, "playCount"),
        Spec("hours10", "⏱️", "十小时", "累计收听 10 小时", 10 * 3600, "listenSec"),
        Spec("hours100", "🌙", "百小时", "累计收听 100 小时", 100 * 3600, "listenSec"),
        Spec("fav50", "💜", "收藏家", "收藏 50 首歌", 50, "favorites"),
        Spec("pl5", "🗂️", "歌单匠", "创建 5 个歌单", 5, "playlists"),
        Spec("friends10", "🤝", "社交达人", "拥有 10 位好友", 10, "friendsCount"),
        Spec("visitors100", "🔥", "人气主页", "主页被访问 100 次", 100, "visits"),
        Spec("days30", "🎂", "满月", "加入 Nova 满 30 天", 30, "days"),
    )

    /** 按 counts / listen 重算徽章（value/progress/unlocked 全按服务端口径）。 */
    fun build(listen: ListenTotals?, counts: StatsCounts): List<AchievementBadge> = ALL.map { spec ->
        val value = when (spec.field) {
            "playCount" -> listen?.playCount ?: 0
            "totalSongs" -> listen?.totalSongs ?: 0
            "listenSec" -> (listen?.listenSec ?: 0L).toInt()
            "favorites" -> counts.favorites
            "playlists" -> counts.playlists
            "friendsCount" -> counts.friendsCount
            "visits" -> counts.visits
            "days" -> counts.days
            else -> 0
        }
        val unlocked = value >= spec.target
        val progress = if (spec.target > 0) (value.toFloat() / spec.target).coerceIn(0f, 1f) else 1f
        AchievementBadge(
            id = spec.id,
            emoji = spec.emoji,
            name = spec.name,
            desc = spec.desc,
            target = spec.target,
            value = value,
            unlocked = unlocked,
            progress = progress,
        )
    }
}

/**
 * 成就快照的 JSON 往返。
 *
 * 形状刻意与后端返回一致，这样同一份 `fromJson` 既解析网络响应也解析本地缓存。
 */
object StatsCodec {

    fun toJson(stats: UserStats): JSONObject = JSONObject().apply {
        stats.listen?.let { listen ->
            put(
                "listen",
                JSONObject()
                    .put("playCount", listen.playCount)
                    .put("listenSec", listen.listenSec)
                    .put("totalSongs", listen.totalSongs),
            )
        }
        put(
            "counts",
            JSONObject()
                .put("favorites", stats.counts.favorites)
                .put("playlists", stats.counts.playlists)
                .put("friendsCount", stats.counts.friendsCount)
                .put("visits", stats.counts.visits)
                .put("likes", stats.counts.likes)
                .put("days", stats.counts.days),
        )
        put("unlockedCount", stats.unlockedCount)
        put("historyPublic", stats.historyPublic)
        put("badges", JSONArray().apply {
            stats.badges.forEach {
                put(
                    JSONObject()
                        .put("id", it.id)
                        .put("emoji", it.emoji)
                        .put("name", it.name)
                        .put("desc", it.desc)
                        .put("target", it.target)
                        .put("value", it.value)
                        .put("unlocked", it.unlocked)
                        .put("progress", it.progress.toDouble()),
                )
            }
        })
        put("topSongs", JSONArray().apply {
            stats.topSongs.forEach {
                put(
                    JSONObject()
                        .put("source", it.source)
                        .put("id", it.id)
                        .put("name", it.name)
                        .put("artist", it.artist)
                        .put("album", it.album)
                        .put("cover", it.cover)
                        .put("duration", it.duration)
                        .put("count", it.count),
                )
            }
        })
        put("topArtists", JSONArray().apply {
            stats.topArtists.forEach {
                put(
                    JSONObject()
                        .put("artist", it.artist)
                        .put("count", it.count)
                        .put("listenSec", it.listenSec),
                )
            }
        })
    }

    /** 本地收藏/歌单数是最新鲜的：把快照里的这两项和 days 换成当前值并重算徽章。 */
    fun patchLocal(
        base: UserStats,
        favorites: Int?,
        playlists: Int?,
        days: Int?,
    ): UserStats {
        val counts = base.counts.copy(
            favorites = favorites ?: base.counts.favorites,
            playlists = playlists ?: base.counts.playlists,
            days = days ?: base.counts.days,
        )
        val badges = BadgeSpecs.build(base.listen, counts)
        return base.copy(
            counts = counts,
            badges = badges,
            unlockedCount = badges.count { it.unlocked },
        )
    }
}
