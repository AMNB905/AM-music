package com.am.music.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import java.math.BigInteger
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * 汽水音频解密下沉到客户端。
 *
 * 汽水的流是标准 MP4 CENC：enca box、逐样本 AES-128-CTR（IV 在 senc），
 * 密钥从 track_v2 的 spade_a/play_auth（一个固定混淆算法）派生，不绑设备。
 * 服务端 `qs/api/streaminfo` 只回「加密 CDN 直链 + 16 字节密钥 hex」，
 * 音频字节由手机直连腾讯 CDN，解密在这里边读边做——不再吃服务端带宽。
 *
 * 移植自服务端 soda_crypto.php（参照 guohuiyuan/music-lib，AGPL-3.0），个人学习自用。
 */
object QishuiStreams {

    /** 汽水加密直链 → AES-128 密钥 hex（MusicApi 拿到 streaminfo 时登记） */
    private val keys = ConcurrentHashMap<String, String>()

    /** moov 结构解析缓存：同一首切歌/seek 会反复 open，省掉重复拉头 */
    private val structures = ConcurrentHashMap<String, QishuiStreamStructure>()

    fun register(url: String, keyHex: String) {
        keys[url] = keyHex
    }

    fun isEncrypted(url: String): Boolean = keys.containsKey(url)

    fun keyHex(url: String): String? = keys[url]

    fun structure(url: String): QishuiStreamStructure? = structures[url]

    fun putStructure(url: String, s: QishuiStreamStructure) {
        structures[url] = s
    }

    fun clear() {
        keys.clear()
        structures.clear()
    }
}

// ---------------- 密钥提取（play_auth/spade_a → 16 字节 AES 密钥） ----------------

private fun popcount(n: Int): Int {
    var u = n
    u = u - ((u shr 1) and 0x55555555)
    u = (u and 0x33333333) + ((u shr 2) and 0x33333333)
    return (((u + (u shr 4)) and 0x0F0F0F0F) * 0x01010101) ushr 24
}

private fun decodeBase36(b: Int): Int = when (b) {
    in 48..57 -> b - 48
    in 97..122 -> b - 97 + 10
    else -> 0xFF
}

/** spade_a/play_auth → 32 个 hex 字符（16 字节密钥）。失败抛 IllegalStateException。 */
fun extractQishuiKeyHex(playAuth: String): String {
    val data = Base64.getDecoder().decode(playAuth)
    if (data.size < 3) error("auth data too short")
    val paddingLen =
        ((data[0].toInt() and 0xFF) xor (data[1].toInt() and 0xFF) xor (data[2].toInt() and 0xFF)) - 48
    if (paddingLen < 0 || data.size < paddingLen + 2) error("invalid padding length")
    val inner = data.copyOfRange(1, data.size - paddingLen)
    // spade 内层：v = (inner[i] ^ buff[i]) - popcount(i) - 21，负数循环加 255
    val buff = byteArrayOf(0xFA.toByte(), 0x55.toByte()) + inner
    val tmp = ByteArray(inner.size)
    for (i in inner.indices) {
        var v = ((inner[i].toInt() and 0xFF) xor (buff[i].toInt() and 0xFF)) - popcount(i) - 21
        while (v < 0) v += 255
        tmp[i] = (v and 0xFF).toByte()
    }
    val skip = decodeBase36(tmp[0].toInt() and 0xFF)
    val endIndex = 1 + (data.size - paddingLen - 2) - skip
    if (endIndex > tmp.size || endIndex < 1) error("spade index out of bounds")
    return String(tmp, 1, endIndex - 1, Charsets.ISO_8859_1)
}

fun hexToBytes(hex: String): ByteArray {
    val out = ByteArray(hex.length / 2)
    for (i in out.indices) {
        out[i] = ((Character.digit(hex[i * 2], 16) shl 4) + Character.digit(hex[i * 2 + 1], 16)).toByte()
    }
    return out
}

// ---------------- MP4 box 解析 ----------------

class QishuiStreamStructure(
    /** mdat 载荷起始绝对偏移（样本从这里连续排布） */
    val mdatPayloadStart: Long,
    val mdatPayloadLen: Long,
    /** 样本表：绝对偏移、iv（补零到 16B）、分段（明文段/密文段） */
    val samples: List<QishuiSample>,
    /** stsd 里 'enca' 标签的绝对偏移（-1 表示无需补丁）与其应替换成的原始格式 */
    val stsdPatchOffset: Long,
    val stsdPatchBytes: ByteArray,
) {
    fun sampleIndexFor(pos: Long): Int {
        // 样本连续排布：偏移单调，二分
        var lo = 0
        var hi = samples.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val s = samples[mid]
            when {
                pos < s.offset -> hi = mid - 1
                pos >= s.offset + s.size -> lo = mid + 1
                else -> return mid
            }
        }
        return -1
    }
}

class QishuiSample(
    val offset: Long,
    val size: Int,
    val iv: ByteArray,
    /** 分段按序排布：relStart 起的 len 字节；isEnc=false 明文直通，true 密文（encOffset 为样本内密文流偏移） */
    val segments: List<Segment>,
)

class Segment(val relStart: Int, val len: Int, val isEnc: Boolean, val encOffset: Int)

private class Box(val offset: Long, val size: Long, val header: Int, val declared: Long = size) {
    val dataStart: Long get() = offset + header
    val dataEnd: Long get() = offset + size
}

private class Bytes(private val a: ByteArray) {
    val size: Long get() = a.size.toLong()

    fun u32(at: Int): Long {
        check(at + 4 <= a.size)
        return ((a[at].toLong() and 0xFF) shl 24) or ((a[at + 1].toLong() and 0xFF) shl 16) or
            ((a[at + 2].toLong() and 0xFF) shl 8) or (a[at + 3].toLong() and 0xFF)
    }

    fun u64(at: Int): Long {
        check(at + 8 <= a.size)
        var v = 0L
        for (i in 0 until 8) v = (v shl 8) or (a[at + i].toLong() and 0xFF)
        return v
    }

    fun u16(at: Int): Int = ((a[at].toInt() and 0xFF) shl 8) or (a[at + 1].toInt() and 0xFF)

    fun u8(at: Int): Int = a[at].toInt() and 0xFF

    fun type(at: Int): String = String(a, at, 4, Charsets.ISO_8859_1)

    fun indexOf(needle: String, from: Int, to: Int): Int {
        val n = needle.toByteArray(Charsets.ISO_8859_1)
        var i = from
        outer@ while (i + n.size <= to) {
            for (j in n.indices) if (a[i + j] != n[j]) { i++; continue@outer }
            return i
        }
        return -1
    }
}

private fun findBox(b: Bytes, boxType: String, start: Long, end: Long): Box? {
    val e = minOf(end, b.size).toInt()
    var pos = start.toInt()
    while (pos + 8 <= e) {
        val size = b.u32(pos).toInt()
        if (size < 8) break
        if (b.type(pos + 4) == boxType) {
            // size 是头里声明的原始长度（可能远超当前缓冲），size 是钳到缓冲内的可见长度
            return Box(pos.toLong(), minOf((pos + size).toLong(), b.size) - pos, 8, size.toLong())
        }
        pos += size
    }
    return null
}

private fun childStartOf(type: String, offset: Long, headerSize: Int): Long? = when (type) {
    "moov", "trak", "mdia", "minf", "stbl", "sinf", "schi" -> offset + headerSize
    "stsd" -> offset + headerSize + 8
    "enca", "mp4a", "alac", "fLaC" -> offset + headerSize + 28
    else -> null
}

private fun findBoxDeep(b: Bytes, boxType: String, start: Long, end: Long): Box? {
    val e = minOf(end, b.size).toInt()
    var pos = start.toInt()
    while (pos + 8 <= e) {
        var size = b.u32(pos).toInt()
        var headerSize = 8
        if (size == 1) {
            if (pos + 16 > e) break
            size = b.u64(pos + 8).toInt()
            headerSize = 16
        }
        if (size < headerSize || pos + size > e) break
        val current = b.type(pos + 4)
        if (current == boxType) {
            return Box(pos.toLong(), size.toLong(), headerSize)
        }
        val childStart = childStartOf(current, pos.toLong(), headerSize)?.toInt()
        if (childStart != null && childStart < pos + size) {
            findBoxDeep(b, boxType, childStart.toLong(), (pos + size).toLong())?.let { return it }
        }
        pos += size
    }
    return null
}

private fun parseStsz(data: Bytes, start: Int, end: Int): List<Int> {
    if (end - start < 12) return emptyList()
    val fixed = data.u32(start + 4).toInt()
    val count = data.u32(start + 8).toInt()
    val sizes = ArrayList<Int>(count)
    if (fixed != 0) {
        repeat(count) { sizes.add(fixed) }
    } else {
        for (i in 0 until count) {
            val at = start + 12 + i * 4
            if (at + 4 <= end) sizes.add(data.u32(at).toInt())
        }
    }
    return sizes
}

/**
 * 从完整头部字节（ftyp + moov [+ senc …] 至少覆盖到 mdat 头）解析流结构。
 * 与服务端 soda_crypto.php 的 decryptAudio 同构，但只构建映射，不解密。
 */
fun parseQishuiStructure(head: ByteArray): QishuiStreamStructure {
    val b = Bytes(head)
    val moov = findBox(b, "moov", 0, b.size) ?: error("moov box not found")
    val stbl = findBoxDeep(b, "stbl", moov.offset, moov.dataEnd) ?: error("stbl box not found")
    val stsz = findBoxDeep(b, "stsz", stbl.offset, stbl.dataEnd) ?: error("stsz box not found")
    val sampleSizes = parseStsz(b, stsz.dataStart.toInt(), stbl.dataEnd.toInt())

    // senc：moov 直接子级 → stbl 子级（参照服务端两级查找）
    var senc = findBox(b, "senc", moov.dataStart, moov.dataEnd)
        ?: findBox(b, "senc", stbl.dataStart, stbl.dataEnd)
        ?: error("senc box not found")

    // tenc 的 default_per_sample_IV_size（缺省 8）
    var ivSize = 8
    findBoxDeep(b, "tenc", stbl.offset, stbl.dataEnd)?.let { tenc ->
        if (tenc.dataEnd - tenc.dataStart >= 8) {
            val v = b.u8(tenc.dataStart.toInt() + 7)
            if (v == 8 || v == 16) ivSize = v
        }
    }
    if (ivSize != 8 && ivSize != 16) ivSize = 8

    val mdat = findBox(b, "mdat", 0, b.size) ?: error("mdat box not found")
    val mdatPayloadStart = mdat.dataStart
    // mdat 载荷长度用「声明值」而不是钳到缓冲的可见值：流式播放时缓冲只有头部，
    // mdat 大部分内容还在网上。声明 0 = 一直到文件尾。
    val mdatPayloadLen = when {
        mdat.declared <= 8 -> Long.MAX_VALUE / 2
        else -> mdat.declared - 8
    }

    // senc 记录：flags(4) count(4) 后逐样本 iv[ivSize] +（可选）subsample 列表
    val sencStart = senc.dataStart.toInt()
    if (senc.dataEnd - senc.dataStart < 8) error("senc box too short")
    val flags = (b.u32(sencStart) and 0x00FFFFFF).toInt()
    val sencCount = b.u32(sencStart + 4).toInt()
    val hasSub = (flags and 0x02) != 0
    var p = sencStart + 8
    val sencEnd = senc.dataEnd.toInt()

    val samples = ArrayList<QishuiSample>(sampleSizes.size)
    var readPtr = mdatPayloadStart
    var sencIdx = 0
    // 样本表必须完整覆盖整个 mdat：流式播放时缓冲只有头部，不能用缓冲长度截断，
    // 否则后面的样本全走「明文直通」= 落到播放器手里还是密文（歌放到中后段就没声）。
    for (i in sampleSizes.indices) {
        val size = sampleSizes[i]
        if (sencIdx < sencCount) {
            if (p + ivSize > sencEnd) break
            val iv = ByteArray(16)
            System.arraycopy(head, p, iv, 0, ivSize)
            p += ivSize
            val segments = ArrayList<Segment>()
            if (hasSub) {
                if (p + 2 > sencEnd) break
                val subCount = b.u16(p)
                p += 2
                if (p + subCount * 6 > sencEnd) break
                var rel = 0
                var encOff = 0
                for (j in 0 until subCount) {
                    val clear = b.u16(p)
                    val enc = b.u32(p + 2).toInt()
                    p += 6
                    if (clear > 0) {
                        segments.add(Segment(rel, clear, isEnc = false, encOffset = 0))
                        rel += clear
                    }
                    if (enc > 0) {
                        segments.add(Segment(rel, enc, isEnc = true, encOffset = encOff))
                        rel += enc
                        encOff += enc
                    }
                }
                if (rel < size) segments.add(Segment(rel, size - rel, isEnc = false, encOffset = 0))
            } else {
                segments.add(Segment(0, size, isEnc = true, encOffset = 0))
            }
            samples.add(QishuiSample(readPtr, size, iv, segments))
            sencIdx++
        } else {
            samples.add(QishuiSample(readPtr, size, iv = ByteArray(16), segments = emptyList()))
        }
        readPtr += size
    }

    // stsd：enca → 原始编码格式（mp4a 等），播放期对 moov 字节做 4 字节补丁
    var patchOffset = -1L
    var patchBytes = ByteArray(0)
    val stsd = findBoxDeep(b, "stsd", stbl.offset, stbl.dataEnd)
    if (stsd != null) {
        val s0 = stsd.offset.toInt()
        val s1 = stsd.dataEnd.toInt()
        val idx = b.indexOf("enca", s0, s1)
        if (idx > s0 + 4) {
            // enca 的子 box 顺序不固定（esds 可能排在 sinf/frma 前面）：在 enca 数据段内
            // 逐个扫子 box 找 frma，原编码格式在 frma 数据里（[size][frma][format]）
            val encaEnd = idx - 4 + b.u32(idx - 4).toInt()
            var pos = idx + 8
            while (pos + 12 <= encaEnd && pos + 12 <= s1) {
                val csz = b.u32(pos).toInt()
                if (csz < 8) break
                if (b.type(pos + 4) == "frma") {
                    patchOffset = idx.toLong()
                    patchBytes = head.copyOfRange(pos + 8, pos + 12)
                    break
                }
                pos += csz
            }
            // frma 缺失时按 PHP 参照回退默认原始格式 mp4a（补丁本身照打：enca 必须还原）
            if (patchOffset < 0) {
                patchOffset = idx.toLong()
                patchBytes = "mp4a".toByteArray(Charsets.ISO_8859_1)
            }
        }
    }
    return QishuiStreamStructure(mdatPayloadStart, mdatPayloadLen, samples, patchOffset, patchBytes)
}

// ---------------- 逐段 CTR 解密（可任意偏移定位） ----------------

/** keystream 块 = AES-ECB(counter)，counter = ivPadded(128 位大端) + blockIndex */
private fun keystreamBlocks(key: ByteArray, iv: ByteArray, firstBlock: Long, count: Int): ByteArray {
    val cipher = Cipher.getInstance("AES/ECB/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
    val base = BigInteger(1, iv)
    val counters = ByteArray(count * 16)
    for (i in 0 until count) {
        val c = base.add(BigInteger.valueOf(firstBlock + i))
        var bytes = c.toByteArray()
        if (bytes.size > 16) bytes = bytes.copyOfRange(bytes.size - 16, bytes.size)
        val off = i * 16 + (16 - bytes.size)
        System.arraycopy(bytes, 0, counters, off, bytes.size)
    }
    return cipher.doFinal(counters)
}

/** 原位解密 dst[dstOff, dstOff+len)：对应流内绝对偏移 absStart 的 len 字节密文。 */
private fun decryptSegment(
    dst: ByteArray, dstOff: Int, len: Int,
    key: ByteArray, iv: ByteArray,
    encOffsetInSample: Int,
) {
    if (len <= 0) return
    val firstBlock = encOffsetInSample / 16L
    val firstByte = encOffsetInSample % 16
    val blockCount = ((firstByte + len) + 15) / 16
    val ks = keystreamBlocks(key, iv, firstBlock, blockCount)
    for (i in 0 until len) {
        dst[dstOff + i] = (dst[dstOff + i].toInt() xor ks[firstByte + i].toInt()).toByte()
    }
}

// ---------------- 通用变换：明文化任意缓冲段 ----------------

/** 对缓冲里 [absPos, absPos+n) 的密文段明文化：stsd 补丁 + mdat 载荷逐样本 CTR。 */
internal fun applyQishuiTransform(
    buf: ByteArray, off: Int, n: Int,
    absPos: Long, st: QishuiStreamStructure, key: ByteArray,
) {
    var i = 0
    while (i < n) {
        val abs = absPos + i
        val mdatEnd = st.mdatPayloadStart + st.mdatPayloadLen
        when {
            // stsd 的 enca → 原始格式（4 字节补丁，位于 moov 内）
            st.stsdPatchOffset >= 0 && abs >= st.stsdPatchOffset && abs < st.stsdPatchOffset + 4 -> {
                val k = (abs - st.stsdPatchOffset).toInt()
                buf[off + i] = st.stsdPatchBytes[k]
                i++
            }
            abs < st.mdatPayloadStart || abs >= mdatEnd -> {
                // 头部/尾部 box：明文直通，跳到下一段边界
                val limit = if (abs < st.mdatPayloadStart) {
                    val patch = if (st.stsdPatchOffset >= 0 && st.stsdPatchOffset > abs) st.stsdPatchOffset else Long.MAX_VALUE
                    (minOf(patch, st.mdatPayloadStart) - abs).toInt()
                } else {
                    n - i
                }
                i += maxOf(1, minOf(limit, n - i))
            }
            else -> {
                val idx = st.sampleIndexFor(abs)
                if (idx < 0) { i++; continue }
                val sample = st.samples[idx]
                val rel = (abs - sample.offset).toInt()
                val seg = sample.segments.firstOrNull { rel < it.relStart + it.len }
                if (seg == null || !seg.isEnc) {
                    // 明文段：直通到段尾
                    val segEndRel = seg?.let { it.relStart + it.len } ?: sample.size
                    i += minOf(segEndRel - rel, n - i)
                } else {
                    val segRel = rel - seg.relStart
                    val step = minOf(seg.len - segRel, n - i)
                    decryptSegment(buf, off + i, step, key, sample.iv, seg.encOffset + segRel)
                    i += step
                }
            }
        }
    }
}

/** 整文件解密（下载落盘前用）：汽水直链密文 → 明文 M4A，字节长度不变。 */
fun decryptQishuiAudioFile(file: java.io.File, keyHex: String) {
    val data = file.readBytes()
    val st = parseQishuiStructure(data)
    applyQishuiTransform(data, 0, data.size, 0L, st, hexToBytes(keyHex))
    file.writeBytes(data)
}

// ---------------- ExoPlayer DataSource ----------------

/**
 * 汽水加密流专用 DataSource：服务端只给 CDN 直链 + 密钥，
 * 这里拉原始密文流，按样本表边读边解，对上层（MP4 Extractor）呈现明文。
 * CacheDataSource 位于其上游侧（外层），磁盘缓存落的是解密后的明文。
 */
@OptIn(UnstableApi::class)
class QishuiDecryptingDataSource(private val upstreamFactory: DataSource.Factory) : BaseDataSource(true) {

    private var structure: QishuiStreamStructure? = null
    private var key: ByteArray? = null
    private var url: String? = null
    private var absPos = 0L
    private var remaining: Long = -1L
    private var http: DataSource? = null

    override fun getUri(): Uri? = url?.let { Uri.parse(it) }

    override fun open(dataSpec: DataSpec): Long {
        val u = dataSpec.uri.toString()
        val keyHex = QishuiStreams.keyHex(u) ?: error("no key registered for $u")
        url = u
        key = hexToBytes(keyHex)
        val st = QishuiStreams.structure(u) ?: run {
            val parsed = parseHead(u)
            QishuiStreams.putStructure(u, parsed)
            parsed
        }
        structure = st
        absPos = dataSpec.position
        remaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else -1L

        val ds = upstreamFactory.createDataSource()
        http = ds
        return ds.open(dataSpec)
    }

    /** 拉头部并解析 moov/senc/stsz 结构（独立短连接，不占用本次播放的流）。 */
    private fun parseHead(url: String): QishuiStreamStructure {
        val spec = DataSpec(Uri.parse(url))
        val ds = upstreamFactory.createDataSource()
        try {
            ds.open(spec)
            val buf = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(64 * 1024)
            var parsed: QishuiStreamStructure? = null
            var moovEnd = -1L
            while (true) {
                val n = ds.read(chunk, 0, chunk.size)
                if (n <= 0) break
                buf.write(chunk, 0, n)
                val bytes = buf.toByteArray()
                if (moovEnd < 0) {
                    // 用头里声明的 moov 总长判断（可见长度被钳到缓冲会提前误判完整）
                    if (bytes.size >= 36) {
                        val b = Bytes(bytes)
                        val moov = findBox(b, "moov", 0, b.size)
                        if (moov != null) moovEnd = moov.offset + moov.declared
                    }
                }
                if (moovEnd in 0..(bytes.size - 8)) {
                    // moov 已完整落进缓冲，且紧跟的 mdat 头（8 字节）也已在里面
                    parsed = runCatching { parseQishuiStructure(bytes) }.getOrNull()
                    if (parsed != null) break
                }
            }
            return parsed ?: error("parse qishui stream failed")
        } finally {
            runCatching { ds.close() }
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val st = structure ?: error("not opened")
        val httpDs = http ?: error("not opened")
        val want = if (remaining > 0) minOf(length.toLong(), remaining).toInt() else length
        val n = httpDs.read(buffer, offset, want)
        if (n <= 0) {
            if (remaining > 0) remaining = 0
            return n
        }
        applyQishuiTransform(buffer, offset, n, absPos, st, key ?: error("no key"))
        absPos += n
        if (remaining > 0) remaining -= n
        return n
    }

    override fun close() {
        http?.let { runCatching { it.close() } }
        http = null
        structure = null
        key = null
        absPos = 0
        remaining = -1
    }
}
