package com.am.music.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor

/**
 * 带出声探针的渲染工厂（0.7.47）。
 *
 * ExoPlayer 没有现成的「播放中但没声音」回调，唯一可靠的观测点在 AudioSink：
 * 把 [AudioOutputMonitor] 挂进音频后处理链，解码后的 PCM 每帧都会经过它。
 * 处理顺序保持 ExoPlayer 默认的「静音跳过 → 变速 → 探针」，探针放在最后，
 * 因此量到的就是真正交给 AudioTrack 的那份数据（倍速、静音跳过都算过之后）。
 */
@OptIn(UnstableApi::class)
class AudioProbeRenderersFactory(context: Context) : DefaultRenderersFactory(context) {

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink = DefaultAudioSink.Builder(context)
        .setEnableFloatOutput(enableFloatOutput)
        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
        .setAudioProcessorChain(
            DefaultAudioSink.DefaultAudioProcessorChain(
                arrayOf<AudioProcessor>(AudioOutputMonitor),
                SilenceSkippingAudioProcessor(),
                SonicAudioProcessor(),
            ),
        )
        .build()
}
