package com.am.music.data.cover

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** 裁剪参数：以「正方形视窗」为基准，1f = 正好铺满；offsets 是视窗宽度的比例。 */
data class CoverTransform(
    val scale: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
)

/**
 * 一首歌的自定义封面（0.7.44）。
 *
 * 文件都复制进应用私有目录（`filesDir/covers/`），不长期持有相册的 content:// 权限：
 * 用户清相册、卸载图库都不影响播放页那张封面；卸载 App 时随私有目录一起清掉。
 */
data class CustomCover(
    val songKey: String,
    val path: String,
    val isVideo: Boolean,
    val transform: CoverTransform,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("path", path)
        .put("video", isVideo)
        .put("scale", transform.scale.toDouble())
        .put("dx", transform.offsetX.toDouble())
        .put("dy", transform.offsetY.toDouble())

    fun fileExists(): Boolean = runCatching { File(path).isFile }.getOrDefault(false)

    companion object {
        fun fromJson(songKey: String, o: JSONObject): CustomCover = CustomCover(
            songKey = songKey,
            path = o.optString("path"),
            isVideo = o.optBoolean("video"),
            transform = CoverTransform(
                scale = o.optDouble("scale", 1.0).toFloat(),
                offsetX = o.optDouble("dx", 0.0).toFloat(),
                offsetY = o.optDouble("dy", 0.0).toFloat(),
            ),
        )
    }
}

/**
 * 播放页「歌曲封面修改」的本地存储。
 *
 * 只按 songKey 存一条覆盖：同一首歌换了图再换就等于替换，恢复默认就删掉这一条。
 * 数据量很小（一条几十字节 + 一个文件），用 SharedPreferences 足够，不引数据库。
 */
class CoverOverrideStore(private val context: Context) {

    private companion object {
        const val PREFS = "am_custom_covers"
        const val KEY_MAP = "covers"
    }

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun get(songKey: String): CustomCover? {
        val map = readMap()
        val o = map.optJSONObject(songKey) ?: return null
        val cover = CustomCover.fromJson(songKey, o)
        if (cover.path.isBlank() || !cover.fileExists()) {
            // 文件被系统清理（或用户清了存储）时静默回落到默认封面
            map.remove(songKey)
            writeMap(map)
            return null
        }
        return cover
    }

    /** 把用户选的图片/视频复制进私有目录，返回落盘后的文件。 */
    fun importFile(uri: Uri, songKey: String, isVideo: Boolean): File? {
        val dir = File(context.filesDir, "covers").apply { mkdirs() }
        val ext = if (isVideo) "mp4" else "jpg"
        val target = File(dir, "${hash(songKey)}.$ext")
        val ok = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            } ?: return null
        }.isSuccess
        if (!ok) return null
        // 同一首歌换格式（图 → 视频）时把另一种后缀的旧文件清掉
        File(dir, "${hash(songKey)}.${if (isVideo) "jpg" else "mp4"}").delete()
        return target
    }

    /** 视频封面的首帧，用来做裁剪预览；拿不到就返回 null，预览退化成黑底。 */
    fun videoFrame(path: String): Bitmap? = runCatching {
        val retriever = android.media.MediaMetadataRetriever()
        try {
            retriever.setDataSource(path)
            retriever.getFrameAtTime(0, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } finally {
            runCatching { retriever.release() }
        }
    }.getOrNull()

    fun save(songKey: String, path: String, isVideo: Boolean, transform: CoverTransform) {
        val map = readMap()
        map.put(
            songKey,
            CustomCover(songKey, path, isVideo, transform).toJson(),
        )
        writeMap(map)
    }

    fun clear(songKey: String) {
        val map = readMap()
        val old = map.optJSONObject(songKey)
        map.remove(songKey)
        writeMap(map)
        old?.optString("path")?.takeIf { it.isNotBlank() }?.let { runCatching { File(it).delete() } }
    }

    private fun readMap(): JSONObject = runCatching {
        JSONObject(prefs.getString(KEY_MAP, "{}") ?: "{}")
    }.getOrDefault(JSONObject())

    private fun writeMap(map: JSONObject) {
        prefs.edit().putString(KEY_MAP, map.toString()).apply()
    }

    private fun hash(key: String): String {
        val bytes = MessageDigest.getInstance("MD5").digest(key.toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
