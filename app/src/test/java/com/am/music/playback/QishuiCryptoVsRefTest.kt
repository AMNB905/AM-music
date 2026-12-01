package com.am.music.playback

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 解密算法与服务端参照逐字节比对（参照 = soda_crypto.php 对同一首 q=auto 的整文件解密输出）。
 * 跑法：gradle testDebugUnitTest --tests "com.am.music.playback.QishuiCryptoVsRefTest"
 */
class QishuiCryptoVsRefTest {

    private fun httpGet(urlStr: String, accept: String? = null): Pair<Int, ByteArray> {
        val conn = URL(urlStr).openConnection() as HttpURLConnection
        return try {
            conn.instanceFollowRedirects = true
            accept?.let { conn.setRequestProperty("Accept", it) }
            conn.connectTimeout = 15_000
            conn.readTimeout = 60_000
            conn.setRequestProperty("User-Agent", "AMMusic-Test/1.0")
            val code = conn.responseCode
            val bytes = if (code in 200..299) {
                conn.inputStream.use { it.readBytes() }
            } else ByteArray(0)
            code to bytes
        } finally {
            conn.disconnect()
        }
    }

    @Test
    fun decryptMatchesServerReference() {
        // 1) 拿加密直链 + 密钥（同一首歌 q=auto，与参照同档）
        val (infoCode, infoBytes) = httpGet(
            "https://music.xiaorou.top/qs/api/streaminfo?id=7146240707408168993&q=auto",
        )
        assertTrue("streaminfo HTTP $infoCode", infoCode == 200)
        val info = String(infoBytes, Charsets.UTF_8)
        val url = Regex(""""url"\s*:\s*"([^"]+)"""").find(info)?.groupValues?.get(1)
            ?: error("no url in streaminfo: $info")
        val keyHex = Regex(""""key"\s*:\s*"([0-9a-f]{32})"""").find(info)?.groupValues?.get(1)
            ?: error("no key in streaminfo: $info")

        // 2) 下载密文（CDN 直链，跟随重定向）到文件
        val cipherFile = File.createTempFile("qs_cipher", ".bin")
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = true
        conn.connectTimeout = 15_000
        conn.readTimeout = 120_000
        conn.setRequestProperty("User-Agent", "AMMusic-Test/1.0")
        assertTrue("cdn file HTTP ${conn.responseCode}", conn.responseCode == 200)
        conn.inputStream.use { input -> cipherFile.outputStream().use { input.copyTo(it) } }
        conn.disconnect()
        assertTrue("cipher too small: ${cipherFile.length()}", cipherFile.length() > 1_000_000)

        // 3) 结构自检：样本表必须覆盖整个 mdat（防截断回归）
        val head = cipherFile.inputStream().use { input ->
            val buf = ByteArray(256 * 1024)
            val n = input.read(buf)
            buf.copyOf(n)
        }
        val st = parseQishuiStructure(head)
        val sampleSum = st.samples.sumOf { it.size.toLong() }
        assertTrue(
            "sample table incomplete: sum=$sampleSum mdat=${st.mdatPayloadLen} samples=${st.samples.size}",
            sampleSum == st.mdatPayloadLen,
        )
        println("structure OK: samples=${st.samples.size} mdat=$sampleSum patch=${st.stsdPatchOffset}")

        // 4) 整文件解密（原位：cipherFile 变成明文）
        decryptQishuiAudioFile(cipherFile, keyHex)

        // 5) 与服务端参照逐字节比对
        val out = cipherFile
        val ref = File(javaClass.classLoader!!.getResource("ref-decrypted.m4a")!!.toURI())
        assertTrue("size mismatch: got ${out.length()} ref ${ref.length()}", out.length() == ref.length())
        val a = out.inputStream()
        val b = ref.inputStream()
        val bufA = ByteArray(64 * 1024)
        val bufB = ByteArray(64 * 1024)
        var pos = 0L
        var diffAt = -1L
        while (true) {
            val ra = a.read(bufA)
            val rb = b.read(bufB)
            if (ra != rb) { diffAt = pos; break }
            if (ra <= 0) break
            for (i in 0 until ra) {
                if (bufA[i] != bufB[i]) { diffAt = pos + i; break }
            }
            if (diffAt >= 0) break
            pos += ra
        }
        a.close(); b.close()
        assertTrue("first byte diff at $diffAt", diffAt < 0)
    }
}
