package com.am.music.playback

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * 定时关闭到点的兜底通道：SleepTimer 的协程倒计时在部分 ROM 上会被后台限制
 * （Doze / 厂商省电冻结后台协程），表现为「设置了定时关闭，到点音乐还在放」。
 *
 * 所以到点这一拍改走系统闹钟：[SleepTimer.start] 时排一个 allowWhileIdle 的
 * 精确闹钟，到点由系统唤醒本 Receiver，直接调暂停——闹钟不依赖 App 进程活着。
 * 精确闹钟权限（SCHEDULE_EXACT_ALARM）没授予时降级 setAndAllowWhileIdle，
 * Doze 下最多延迟到下一个维护窗口，照样会停。
 */
class SleepTimerReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_EXPIRE) return
        val app = context.applicationContext as? com.am.music.AMMusicApp ?: return
        app.container.playbackManager.pauseForSleepTimer()
    }

    companion object {
        const val ACTION_EXPIRE = "com.am.music.action.SLEEP_TIMER_EXPIRE"

        fun pendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context,
            1001,
            Intent(context, SleepTimerReceiver::class.java).setAction(ACTION_EXPIRE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

/** 闹钟排期/取消的封装：SleepTimer 持有 context 后直接调这两个。 */
internal fun Context.scheduleSleepAlarm(triggerAtElapsedMs: Long) {
    val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
    val pi = SleepTimerReceiver.pendingIntent(this)
    val exactAllowed = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
    runCatching {
        if (exactAllowed) {
            am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAtElapsedMs, pi)
        } else {
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAtElapsedMs, pi)
        }
    }
}

internal fun Context.cancelSleepAlarm() {
    val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
    runCatching { am.cancel(SleepTimerReceiver.pendingIntent(this)) }
}
