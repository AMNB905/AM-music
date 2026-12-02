package com.am.music.data.account

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/**
 * 好友本地元数据：备注（显示名替换昵称）与置顶。
 *
 * 好友关系在服务端，但备注 / 置顶是「我对这个人的看法」，纯本地偏好，
 * 存 SharedPreferences 即可（账号内共用一份，按好友 uid 键控）。
 */
class FriendMetaStore(context: Context) {

    data class Meta(
        val aliases: Map<String, String> = emptyMap(),
        val pinned: Set<String> = emptySet(),
    )

    private val prefs = context.getSharedPreferences("friend_meta", Context.MODE_PRIVATE)

    private val _meta = MutableStateFlow(load())
    val meta: StateFlow<Meta> = _meta.asStateFlow()

    private fun load(): Meta {
        val aliasMap = JSONObject(prefs.getString(KEY_ALIASES, "{}") ?: "{}").let { json ->
            buildMap {
                for (key in json.keys()) put(key, json.optString(key))
            }.filterValues { it.isNotBlank() }
        }
        val pinned = prefs.getString(KEY_PINNED, "")?.split(',')?.filter { it.isNotBlank() }?.toSet() ?: emptySet()
        return Meta(aliasMap, pinned)
    }

    private fun persist(meta: Meta) {
        prefs.edit()
            .putString(KEY_ALIASES, JSONObject().apply { meta.aliases.forEach { (k, v) -> put(k, v) } }.toString())
            .putString(KEY_PINNED, meta.pinned.joinToString(","))
            .apply()
        _meta.value = meta
    }

    fun setAlias(uid: String, alias: String) {
        val current = _meta.value
        val aliases = current.aliases.toMutableMap()
        if (alias.isBlank()) aliases.remove(uid) else aliases[uid] = alias.trim()
        persist(current.copy(aliases = aliases))
    }

    fun aliasOf(uid: String): String = _meta.value.aliases[uid].orEmpty()

    fun togglePin(uid: String): Boolean {
        val current = _meta.value
        val pinned = if (uid in current.pinned) current.pinned - uid else current.pinned + uid
        persist(current.copy(pinned = pinned))
        return uid in pinned
    }

    fun isPinned(uid: String): Boolean = uid in _meta.value.pinned

    private companion object {
        const val KEY_ALIASES = "aliases_json"
        const val KEY_PINNED = "pinned_uids"
    }
}
