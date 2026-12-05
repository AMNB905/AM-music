package com.am.music.playback

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * 定时关闭到点的兜底通道：SleepTimer 的协程倒计时在部分 ROM 上会被后台限制
 * （Doze / 厂商省电冻结后台协程），表现为「设置了定时关闭，到点音乐还在放」。
 *
 * 所以到点这一拍改走系统闹钟：[SleepTimer.start] 时排一个 allowWhileIdle 的
 * 精确闹钟，到点由系统唤醒本 Receiver，直接调暂停——闹钟不依赖 App 进程活着。
 * 精确闹钟权限（SCHEDULE_EXACT_ALARM / USE_EXACT_ALARM）没授予时降级
 * setAndAllowWhileIdle，Doze 下最多延迟到下一个维护窗口，照样会停。
 *
 * 0.7.38 起广播里做了两件事：
 *  1. 先清掉截止时刻存档，避免和播放服务里的看门狗重复暂停；
 *  2. **等控制器连上再暂停**：进程刚被闹钟叫醒时 MediaController 还在异步连接，
 *     立刻调 pause 会打在 null 上直接返回，表现同样是「到点没停」。
 */
class SleepTimerReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_EXPIRE) return
        context.clearSleepDeadline()
        val app = context.applicationContext as? com.am.music.AMMusicApp ?: return
        val manager = app.container.playbackManager
        if (manager.isConnected) {
            manager.pauseForSleepTimer()
            return
        }
        // 控制器还没连上：用 goAsync 把这条广播多留几秒，等它连上再暂停。
        val pending = goAsync()
        val handler = Handler(Looper.getMainLooper())
        var tries = 0
        val attempt = object : Runnable {
            override fun run() {
                tries++
                if (manager.isConnected) {
                    manager.pauseForSleepTimer()
                    pending.finish()
                    return
                }
                if (tries >= MAX_RETRIES) {
                    pending.finish()
                    return
                }
                handler.postDelayed(this, RETRY_INTERVAL_MS)
            }
        }
        handler.post(attempt)
    }

    companion object {
        const val ACTION_EXPIRE = "com.am.music.action.SLEEP_TIMER_EXPIRE"

        private const val MAX_RETRIES = 20
        private const val RETRY_INTERVAL_MS = 250L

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
