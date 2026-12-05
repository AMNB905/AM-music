package com.am.music.playback

import android.content.Context
import android.os.SystemClock

/**
 * 定时关闭的「截止时刻」存档（0.7.38）。
 *
 * 为什么要把截止时间落到 SharedPreferences：原来只有 Application 里的一条协程在数秒，
 * App 一进后台（失焦、Doze、厂商省电冻结）协程就被挂起，到点了没人叫停——表现就是
 * 「只有 App 在前台，定时关闭才生效」。现在截止时刻是**进程外的真相**：
 *  - 播放服务每秒查一次（服务跟着播放活着，比 UI 协程可靠）；
 *  - 系统闹钟到点把进程叫醒后查一次；
 *  - 哪天 App 被冻住又解冻，下一次检查也能把该停的补上。
 *
 * 同时记两套时间：`elapsedRealtime` 不受用户改系统时间影响，是首选；设备重启后它归零，
 * 这时退回墙钟（wall）判断。超过 [STALE_MS] 还挂着的老截止时刻当作遗留垃圾直接丢掉，
 * 避免「昨天设的定时，今天一开播就被停」。
 */
private const val PREFS = "am_sleep_timer"
private const val KEY_WALL = "deadline_wall"
private const val KEY_ELAPSED = "deadline_elapsed"

/** 超过这么久的「已过期」视为上次运行留下的陈旧值。 */
private const val STALE_MS = 6 * 60 * 60 * 1000L

internal fun Context.setSleepDeadline(wallDeadlineMs: Long, elapsedDeadlineMs: Long) {
    getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        .putLong(KEY_WALL, wallDeadlineMs)
        .putLong(KEY_ELAPSED, elapsedDeadlineMs)
        .apply()
}

internal fun Context.clearSleepDeadline() {
    getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        .remove(KEY_WALL)
        .remove(KEY_ELAPSED)
        .apply()
}

/** 现在是否已经过了截止时刻；顺带清掉陈旧值。 */
internal fun Context.sleepDeadlineOverdue(): Boolean {
    val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val wall = prefs.getLong(KEY_WALL, 0L)
    val elapsed = prefs.getLong(KEY_ELAPSED, 0L)
    if (wall <= 0L && elapsed <= 0L) return false
    val nowWall = System.currentTimeMillis()
    // 隔了太久（比如 App 被杀了一夜）：当垃圾清掉，别拿旧账停今天的歌
    if (wall > 0L && nowWall > wall + STALE_MS) {
        clearSleepDeadline()
        return false
    }
    val nowElapsed = SystemClock.elapsedRealtime()
    // elapsed 走的是开机时长：重启后会变小，此时用墙钟兜底
    if (elapsed > 0L && nowElapsed >= elapsed) return true
    if (wall > 0L && nowWall >= wall) return true
    return false
}

/** 是否设过定时（还没到点）。 */
internal fun Context.hasSleepDeadline(): Boolean {
    val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    return prefs.getLong(KEY_WALL, 0L) > 0L || prefs.getLong(KEY_ELAPSED, 0L) > 0L
}
