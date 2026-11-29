package com.am.music.playback

enum class PlayMode(val label: String) {
    LIST_LOOP("列表循环"),
    SINGLE_LOOP("单曲循环"),
    SHUFFLE("随机播放"),
    SEQUENTIAL("顺序播放"),
}