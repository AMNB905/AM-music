package com.am.music.playback

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.upstream.BandwidthMeter
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max

/**
 * 出声探针（0.7.47）：直接量**真正送进 AudioTrack 的 PCM**，回答「到底有没有声音」。
 *
 * 为什么需要它：播放失败并不总以错误的形式出现。汽水那条解密链路坏掉时，
 * 进度条照走、歌词照能解析、播放器自认为 STATE_READY，只是 PCM 全是 0——
 * 从「接口返回值」或「歌词有没有」根本看不出来，用户听到的却是死寂。
 *
 * 这里挂在音频后处理链的最后一环（Sonic 之后、AudioTrack 之前），只读不写：
 * - [silentForMs]：这一段音频已经连续静音多久；
 * - [isProducing]：PCM 是否还在流（暂停 / 缓冲 / 解码停摆时为 false，避免误判）；
 * - [networkKbps]：ExoPlayer 的带宽估算，用来区分「网慢」和「没声音」。
 */
@OptIn(UnstableApi::class)
object AudioOutputMonitor : BaseAudioProcessor() {

    /** 判定「有声音」的峰值阈值（约 -48dBFS）。纯数字静音是 0，正常音乐远高于此。 */
    private const val LOUD_THRESHOLD = 0.004f

    /** 超过这么久没有 PCM 进来，就认为音频流停了（暂停、切歌、缓冲、解码停摆）。 */
    private const val FLOW_TIMEOUT_MS = 2_000L

    /** 这一段音频第一次拿到 PCM 的时刻。 */
    @Volatile
    private var firstDataAt = 0L

    /** 最后一次拿到 PCM 的时刻。 */
    @Volatile
    private var lastDataAt = 0L

    /** 最后一次测到「有声音」的时刻；0 表示这段音频还没响过。 */
    @Volatile
    private var lastLoudAt = 0L

    /** 播放器挂在服务里的带宽估算器；只读，用来判断网速。 */
    @Volatile
    var bandwidthMeter: BandwidthMeter? = null

    /** 探针是否真的挂在解码链上。没挂上（退回原生 sink）时，PCM 判定必须停用，否则会误杀。 */
    @Volatile
    var attached: Boolean = false
        private set

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        // 只测量、不改音频：格式原样透传，遇到非 PCM 编码也不影响播放（只是测不到）
        attached = true
        return inputAudioFormat
    }

    override fun onFlush() = clearMarks()

    override fun onReset() = clearMarks()

    private fun clearMarks() {
        firstDataAt = 0L
        lastDataAt = 0L
        lastLoudAt = 0L
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size > 0) {
            val now = SystemClock.elapsedRealtime()
            if (firstDataAt == 0L) firstDataAt = now
            lastDataAt = now
            if (peakOf(inputBuffer) >= LOUD_THRESHOLD) lastLoudAt = now
        }
        // 原样交给下一个处理器 / AudioTrack
        val out = replaceOutputBuffer(size)
        out.put(inputBuffer)
        out.flip()
    }

    /** 只读峰值：用 duplicate 看，不动原 buffer 的读指针。抽 1/4 采样已足够判断有无声音。 */
    private fun peakOf(buffer: ByteBuffer): Float {
        val dup = buffer.duplicate()
        val limit = dup.limit()
        var i = dup.position()
        var peak = 0f
        if (inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT) {
            while (i + 4 <= limit) {
                val v = abs(dup.getFloat(i))
                if (v > peak) peak = v
                i += 16
            }
        } else {
            while (i + 2 <= limit) {
                val lo = dup.get(i).toInt() and 0xFF
                val hi = (dup.get(i + 1).toInt() and 0xFF) shl 8
                val v = abs((lo or hi).toShort().toInt()) / 32768f
                if (v > peak) peak = v
                i += 8
            }
        }
        return peak
    }

    /** PCM 是否还在流：最近 2 秒内还有数据送进来。 */
    fun isProducing(): Boolean =
        lastDataAt != 0L && SystemClock.elapsedRealtime() - lastDataAt < FLOW_TIMEOUT_MS

    /** 这一段音频已经连续静音多久（从开始出声或最后一次有声算起）。 */
    fun silentForMs(): Long {
        if (firstDataAt == 0L) return 0L
        val from = max(firstDataAt, lastLoudAt)
        return (SystemClock.elapsedRealtime() - from).coerceAtLeast(0L)
    }

    /** 带宽估算（kbps）；-1 表示还测不出来。 */
    fun networkKbps(): Long {
        val bps = runCatching { bandwidthMeter?.bitrateEstimate ?: -1L }.getOrDefault(-1L)
        return if (bps <= 0L) -1L else bps / 1000L
    }
}
