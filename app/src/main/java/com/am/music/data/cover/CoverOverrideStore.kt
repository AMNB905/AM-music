package com.am.music.data.cover

import android.content.Context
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
 *
 * 0.7.45 起只支持图片：0.7.44 的视频封面用 TextureView 播放，不同机型上取景会错位，
 * 已整体移除；旧版本留下的 `.mp4` 文件在读取时当没配过封面处理并顺手清掉。
 */
data class CustomCover(
    val songKey: String,
    val path: String,
    val transform: CoverTransform,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("path", path)
        .put("scale", transform.scale.toDouble())
        .put("dx", transform.offsetX.toDouble())
        .put("dy", transform.offsetY.toDouble())

    fun fileExists(): Boolean = runCatching { File(path).isFile }.getOrDefault(false)

    companion object {
        fun fromJson(songKey: String, o: JSONObject): CustomCover? {
            // 0.7.44 存的视频封面（video=true）直接视为无效
            if (o.optBoolean("video")) return null
            val path = o.optString("path")
            if (path.isBlank()) return null
            return CustomCover(
                songKey = songKey,
                path = path,
                transform = CoverTransform(
                    scale = o.optDouble("scale", 1.0).toFloat(),
                    offsetX = o.optDouble("dx", 0.0).toFloat(),
                    offsetY = o.optDouble("dy", 0.0).toFloat(),
                ),
            )
        }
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
        if (cover == null || !cover.fileExists()) {
            // 文件被系统清理（或用户清了存储 / 是旧版视频封面）时静默回落到默认封面
            map.remove(songKey)
            writeMap(map)
            o.optString("path").takeIf { it.isNotBlank() }?.let { runCatching { File(it).delete() } }
            return null
        }
        return cover
    }

    /** 把用户选的图片复制进私有目录，返回落盘后的文件。 */
    fun importFile(uri: Uri, songKey: String): File? {
        val dir = File(context.filesDir, "covers").apply { mkdirs() }
        val target = File(dir, "${hash(songKey)}.jpg")
        val ok = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            } ?: return null
        }.isSuccess
        if (!ok) return null
        // 顺手清掉旧版视频封面留下的 mp4
        File(dir, "${hash(songKey)}.mp4").delete()
        return target
    }

    fun save(songKey: String, path: String, transform: CoverTransform) {
        val map = readMap()
        map.put(songKey, CustomCover(songKey, path, transform).toJson())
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
