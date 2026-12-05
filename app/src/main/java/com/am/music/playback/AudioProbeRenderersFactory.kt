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
 * 渲染工厂。
 *
 * 0.7.47 这里挂过一条自定义音频后处理链（静音跳过 → 变速 → 出声探针），用来判断「在播但没声音」。
 * 0.7.51 把它停用：这条链是 0.7.47 之后唯一动过「每一首歌的出声路径」的改动，而用户反馈
 * 恰恰是「所有歌都放不出来、卸载重装也没用、后端正常」——先把这段风险整个摘掉，
 * 让音频走 ExoPlayer 原生 sink（和 0.7.46 之前完全一致）。
 *
 * 健康判定并不会因此失效：还有「时长 0 / 进度卡住」两条不依赖 PCM 的线索，
 * 只是少了「PCM 一直静音」这一条。等原生链路稳定下来，再把探针做成可开关的选项。
 */
@OptIn(UnstableApi::class)
class AudioProbeRenderersFactory(context: Context) : DefaultRenderersFactory(context) {

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink? {
        if (!PROBE_ENABLED) {
            return super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams)
        }
        return try {
            DefaultAudioSink.Builder(context)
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
        } catch (t: Throwable) {
            // 探针再重要也不能挡住出声：装不上就退回 ExoPlayer 原生 sink（只是量不到 PCM）
            android.util.Log.w("NovaPlay", "probe audio sink unavailable, fallback to default", t)
            super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams)
        }
    }

    private companion object {
        /** 出声探针开关：0.7.51 起默认关闭，见类注释。 */
        const val PROBE_ENABLED = false
    }
}
