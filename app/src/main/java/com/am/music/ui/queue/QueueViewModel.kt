package com.am.music.ui.queue

import androidx.lifecycle.ViewModel
import com.am.music.AppContainer
import com.am.music.playback.PlaybackState
import kotlinx.coroutines.flow.StateFlow

class QueueViewModel(private val container: AppContainer) : ViewModel() {

    val playbackState: StateFlow<PlaybackState> = container.playbackManager.state

    fun playAt(index: Int) = container.playbackManager.playAt(index)
    fun removeAt(index: Int) = container.playbackManager.removeFromQueue(index)
    fun insert(index: Int, song: com.am.music.data.model.Song) =
        container.playbackManager.insertIntoQueue(song, index)
    /** 拖动途中：只重排本地队列，播放器等松手再对齐（否则每次换格都要打一轮 binder）。 */
    fun moveBy(from: Int, direction: Int) =
        container.playbackManager.moveInQueueLocal(from, (from + direction).coerceAtLeast(0))
    fun commitOrder() = container.playbackManager.commitQueueOrder()
    fun clear() = container.playbackManager.clearQueue()
}