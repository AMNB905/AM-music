package com.am.music.ui.navigation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * App 外部的「打开播放页」请求（0.7.46）。
 *
 * 系统媒体通知 / 灵动岛 / 锁屏点一下时，用户期待的是直接进播放页，
 * 而不是打开 App 首页还要自己再点一次小播放条。
 *
 * 做法：通知的 session activity 带一个 extra 拉起 MainActivity；
 * Activity 每次收到（冷启动与热启动）就在这里把计数 +1，
 * AMMusicRoot 订阅计数并导航到播放页。用计数而不是布尔值，
 * 是为了「连续点两次也能各响一次」。
 */
object ExternalNavigation {

    private val _openPlayer = MutableStateFlow(0L)
    val openPlayer: StateFlow<Long> = _openPlayer.asStateFlow()

    fun requestOpenPlayer() {
        _openPlayer.value = _openPlayer.value + 1
    }
}
