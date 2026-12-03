package com.am.music.data.account

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 账户服务客户端（accounts.xiaorou.top）。
 *
 * 服务端是 AMBFQ Accounts 的 Node 改写版，接口形制与 PHP 原版逐字段对齐
 * （`api.php?action=…`，除注册/登录外都带 `Authorization: Bearer <token>`）。
 * 这里只做「HTTP + JSON」两件事，不碰存储与会话状态——那些归 [AccountManager]。
 *
 * 网络口径与 MusicApi 一致：HttpURLConnection + org.json，全部跑在 IO 线程。
 * 这个服务是公开的账户服务，不含任何需要隐藏的密钥，地址直接写常量即可
 * （区别于音乐后端那套 Secrets 混淆——那边藏的是带配额的签名密钥）。
 */
class AccountApi {

    companion object {
        private const val ENDPOINT = "https://accounts.xiaorou.top/api.php"
        private const val TIMEOUT_MS = 15_000

        /** 用户名规则与服务端一致：3-32 位字母/数字/下划线。 */
        val USERNAME_REGEX = Regex("^[A-Za-z0-9_]{3,32}$")

        fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")
    }

    /** 登录态：token + 用户资料（来自 register/login/me 的 `user` 字段）。 */
    data class Session(val token: String, val user: AccountUser)

    /** 同步结果：服务端合并后的完整云库。 */
    data class SyncResult(val library: CloudLibrary)

    // ── 认证 ────────────────────────────────────────────────

    suspend fun register(username: String, password: String): Session =
        authAction("register", username, password)

    suspend fun login(username: String, password: String): Session =
        authAction("login", username, password)

    private suspend fun authAction(action: String, username: String, password: String): Session {
        val body = JSONObject().put("username", username).put("password", password)
        val json = postJson("$ENDPOINT?action=$action", body, token = null)
        if (!json.has("token")) throw AccountException(json.messageOrNull ?: "服务端没有返回会话")
        return Session(
            token = json.getString("token"),
            user = AccountUser.fromJson(json.optJSONObject("user") ?: JSONObject()),
        )
    }

    /** 校验 token 并刷新资料；401 时抛 [AccountUnauthorized]，由上层清会话。 */
    suspend fun me(token: String): AccountUser {
        val json = getJson("$ENDPOINT?action=me", token)
        return AccountUser.fromJson(json.optJSONObject("user") ?: JSONObject())
    }

    suspend fun heartbeat(token: String) {
        getJson("$ENDPOINT?action=heartbeat", token)
    }

    suspend fun logout(token: String) {
        runCatching { getJson("$ENDPOINT?action=logout", token) }
    }

    /** 资料更新：只提交调用方给过的字段，其余一律不带（服务端按字段覆盖）。 */
    suspend fun updateProfile(token: String, fields: ProfileFields): AccountUser {
        val body = JSONObject()
        fields.nickname?.let { body.put("nickname", it) }
        fields.bio?.let { body.put("bio", it) }
        fields.statusEmoji?.let { body.put("statusEmoji", it) }
        fields.statusText?.let { body.put("statusText", it) }
        val json = postJson("$ENDPOINT?action=profile", body, token)
        return AccountUser.fromJson(json.optJSONObject("user") ?: JSONObject())
    }

    /**
     * 云库同步：把本地序列化好的 library JSON 交给服务端合并，拿回合并结果。
     *
     * `libraryPayload` 由 [CloudLibraryCodec.toServerJson] 产出，服务端会与云端
     * 现有内容按 songKey（source:id）做并集合并，删除过的歌单靠墓碑过滤。
     */
    suspend fun sync(token: String, libraryPayload: JSONObject): CloudLibrary {
        val body = JSONObject().put("library", libraryPayload)
        val json = postJson("$ENDPOINT?action=sync", body, token)
        return CloudLibrary.fromJson(json.optJSONObject("library") ?: JSONObject())
    }

    suspend fun library(token: String): CloudLibrary {
        val json = getJson("$ENDPOINT?action=library", token)
        return CloudLibrary.fromJson(json.optJSONObject("library") ?: JSONObject())
    }

    /** 公开歌单完整曲目（拉自己的私有歌单也走这条，服务端对本人放行）。 */
    fun playlistSongsUrl(username: String, playlistId: String): String =
        "$ENDPOINT?action=public-playlist-songs&username=${encode(username)}&playlistId=${encode(playlistId)}"

    /** 一次性 GET（同步拉云端歌单明细用；调用方负责在 IO 线程）。 */
    fun getPublic(url: String, token: String): JSONObject = getJson(url, token)

    // ── 头像 / 社交 / 一起听 ───────────────────────────────

    /**
     * 头像上传（multipart/form-data，字段名 avatar，≤2MB）。
     * 服务端按魔数判类型，所以这里交给它校验，客户端只负责压到 2MB 以内。
     */
    suspend fun uploadAvatar(token: String, bytes: ByteArray, fileName: String): AccountUser {
        val boundary = "----am" + System.nanoTime()
        val head = buildString {
            append("--").append(boundary).append("\r\n")
            append("Content-Disposition: form-data; name=\"avatar\"; filename=\"").append(fileName).append("\"\r\n")
            append("Content-Type: ").append(mimeOf(fileName)).append("\r\n\r\n")
        }.toByteArray(Charsets.UTF_8)
        val tail = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
        val body = head + bytes + tail
        val json = request(
            url = "$ENDPOINT?action=avatar",
            method = "POST",
            body = body,
            token = token,
            contentType = "multipart/form-data; boundary=$boundary",
        )
        return AccountUser.fromJson(json.optJSONObject("user") ?: JSONObject())
    }

    private fun mimeOf(fileName: String): String = when (fileName.substringAfterLast('.', "jpg").lowercase()) {
        "png" -> "image/png"
        "webp" -> "image/webp"
        else -> "image/jpeg"
    }

    suspend fun searchUsers(keyword: String): List<UserSummary> =
        items("$ENDPOINT?action=search-users&keyword=${encode(keyword)}", token = null)

    suspend fun friends(token: String): List<UserSummary> =
        items("$ENDPOINT?action=friends", token)

    suspend fun friendRequests(token: String): List<FriendRequest> {
        val json = getJson("$ENDPOINT?action=friend-requests", token)
        val arr = json.optJSONArray("items") ?: JSONArray()
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                add(
                    FriendRequest(
                        fromUid = o.optString("fromUid"),
                        username = o.optString("fromUsername"),
                        nickname = o.optString("fromNickname"),
                        avatar = o.optString("fromAvatar"),
                        ts = o.optLong("ts"),
                    ),
                )
            }
        }
    }

    /** 发起好友申请。返回 friendStatus：pending_out / friends；已是好友会抛错由 UI 展示。 */
    suspend fun friendRequest(token: String, username: String): String =
        postJson("$ENDPOINT?action=friend-request", JSONObject().put("username", username), token)
            .optString("friendStatus")

    suspend fun friendHandle(token: String, username: String, accept: Boolean): String =
        postJson(
            "$ENDPOINT?action=friend-handle",
            JSONObject().put("username", username).put("accept", accept),
            token,
        ).optString("friendStatus")

    suspend fun friendRemove(token: String, username: String) {
        postJson("$ENDPOINT?action=friend-remove", JSONObject().put("username", username), token)
    }

    private fun items(url: String, token: String?): List<UserSummary> {
        val json = getJson(url, token)
        val arr = json.optJSONArray("items") ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { add(UserSummary.fromJson(it)) }
            }
        }
    }

    // ── 一起听 ─────────────────────────────────────────────

    suspend fun listenCreate(token: String, name: String): ListenRoom =
        ListenRoom.fromJson(
            postJson("$ENDPOINT?action=listen-create", JSONObject().put("name", name), token)
                .getJSONObject("room"),
        )

    suspend fun listenJoin(token: String, code: String): ListenRoom =
        ListenRoom.fromJson(
            postJson("$ENDPOINT?action=listen-join", JSONObject().put("code", code), token)
                .getJSONObject("room"),
        )

    suspend fun listenLeave(token: String, code: String) {
        runCatching { postJson("$ENDPOINT?action=listen-leave", JSONObject().put("code", code), token) }
    }

    /** listen-state 的返回：房间（可为 null）+ 发给我的未处理邀请。 */
    suspend fun listenState(token: String, code: String?): ListenStateSnapshot {
        val url = if (code.isNullOrBlank()) "$ENDPOINT?action=listen-state"
        else "$ENDPOINT?action=listen-state&code=${encode(code)}"
        val json = getJson(url, token)
        val invites = buildList {
            json.optJSONArray("invites")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { add(ListenInvite.fromJson(it)) }
                }
            }
        }
        return ListenStateSnapshot(
            room = json.optJSONObject("room")?.let { ListenRoom.fromJson(it) },
            invites = invites,
        )
    }

    suspend fun listenPush(token: String, code: String, song: JSONObject?, positionMs: Long, playing: Boolean): ListenRoom =
        ListenRoom.fromJson(
            postJson(
                "$ENDPOINT?action=listen-push",
                JSONObject().apply {
                    put("code", code)
                    if (song != null) put("song", song)
                    put("positionMs", positionMs)
                    put("playing", playing)
                },
                token,
            ).getJSONObject("room"),
        )

    /** 所有人可加歌：追加到房车队尾。 */
    suspend fun listenAddSong(token: String, code: String, song: JSONObject): ListenRoom =
        ListenRoom.fromJson(
            postJson(
                "$ENDPOINT?action=listen-addsong",
                JSONObject().put("code", code).put("song", song),
                token,
            ).getJSONObject("room"),
        )

    suspend fun listenRemoveSong(token: String, code: String, index: Int): ListenRoom =
        ListenRoom.fromJson(
            postJson(
                "$ENDPOINT?action=listen-removesong",
                JSONObject().put("code", code).put("index", index),
                token,
            ).getJSONObject("room"),
        )

    /** 队列拖动排序：songKeys = 全量新顺序（服务端 songKey = "id|source"）。 */
    suspend fun listenReorder(token: String, code: String, songKeys: List<String>): ListenRoom =
        ListenRoom.fromJson(
            postJson(
                "$ENDPOINT?action=listen-reorder",
                JSONObject().put("code", code).put("songIds", JSONArray(songKeys)),
                token,
            ).getJSONObject("room"),
        )

    /** 跳到队列第 index 首（任何人可跳）。 */
    suspend fun listenSkip(token: String, code: String, index: Int): ListenRoom =
        ListenRoom.fromJson(
            postJson(
                "$ENDPOINT?action=listen-skip",
                JSONObject().put("code", code).put("index", index),
                token,
            ).getJSONObject("room"),
        )

    /** 0.7.33：房主切换「强制跟听」（服务端仅房主可改）。 */
    suspend fun listenForceFollow(token: String, code: String, force: Boolean): ListenRoom =
        ListenRoom.fromJson(
            postJson(
                "$ENDPOINT?action=listen-forcefollow",
                JSONObject().put("code", code).put("force", force),
                token,
            ).getJSONObject("room"),
        )

    suspend fun listenInvite(token: String, code: String, username: String) {
        postJson(
            "$ENDPOINT?action=listen-invite",
            JSONObject().put("code", code).put("username", username),
            token,
        )
    }

    /** 处理邀请；accept=true 且房间还在时返回房间（已自动进房）。 */
    suspend fun listenInviteHandle(token: String, inviteId: String, accept: Boolean): ListenRoom? {
        val json = postJson(
            "$ENDPOINT?action=listen-invite-handle",
            JSONObject().put("inviteId", inviteId).put("accept", accept),
            token,
        )
        return json.optJSONObject("room")?.let { ListenRoom.fromJson(it) }
    }

    suspend fun listenList(token: String): List<ListenRoomBrief> {
        val json = getJson("$ENDPOINT?action=listen-list", token)
        val arr = json.optJSONArray("items") ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                add(
                    ListenRoomBrief(
                        code = o.optString("code"),
                        name = o.optString("name"),
                        hostName = o.optString("hostName"),
                        memberCount = o.optInt("memberCount"),
                        songName = o.optString("songName"),
                    ),
                )
            }
        }
    }

    // ── HTTP 底座 ───────────────────────────────────────────

    private fun getJson(url: String, token: String?): JSONObject =
        request(url, method = "GET", body = null, token = token)

    private fun postJson(url: String, body: JSONObject, token: String?): JSONObject =
        request(url, method = "POST", body = body.toString().toByteArray(Charsets.UTF_8), token = token)

    private fun request(
        url: String,
        method: String,
        body: ByteArray?,
        token: String?,
        contentType: String = "application/json; charset=utf-8",
    ): JSONObject {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                if (token != null) setRequestProperty("Authorization", "Bearer $token")
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", contentType)
                    setRequestProperty("Content-Length", body.size.toString())
                }
            }
            if (body != null) conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            if (code == 401) throw AccountUnauthorized(jsonMessageOrNull(text) ?: "登录已过期，请重新登录")
            if (code !in 200..299) {
                throw AccountException(jsonMessageOrNull(text) ?: "服务异常（$code）")
            }
            JSONObject(text)
        } catch (e: AccountException) {
            throw e
        } catch (e: Exception) {
            throw AccountException("网络不通（${e.javaClass.simpleName}），检查网络后重试", e)
        } finally {
            conn?.disconnect()
        }
    }

    private fun jsonMessageOrNull(text: String): String? = runCatching {
        JSONObject(text).messageOrNull
    }.getOrNull()

    // ── 编解码小件 ─────────────────────────────────────────

    private val JSONObject.messageOrNull: String?
        get() = optString("message").takeIf { it.isNotBlank() }
}

/** 带业务语义的失败：`message` 已经是给人读的中文（服务端原文或本地兜底文案）。 */
open class AccountException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** token 失效（401）：上层要清掉本地会话回到未登录。 */
class AccountUnauthorized(message: String) : AccountException(message)

/**
 * 资料编辑的「增量」：null = 这个字段这次不动。
 * 服务端 profile 是逐字段覆盖，只有调用方给过的字段才允许进 body。
 */
data class ProfileFields(
    val nickname: String? = null,
    val bio: String? = null,
    val statusEmoji: String? = null,
    val statusText: String? = null,
)

/** 轻量用户概要（好友 / 搜索结果 / 房间成员共用）。 */
data class UserSummary(
    val id: String,
    val username: String,
    val nickname: String,
    val avatar: String,
    val statusEmoji: String,
    val statusText: String,
    val online: Boolean,
    val lastActiveAt: String,
    val friendStatus: String,
) {
    val displayName: String get() = nickname.ifBlank { username }

    /** 「在线」或「最后上线 X」，好友列表右侧那行字。 */
    val presenceText: String
        get() = if (online) "在线" else formatLastSeen(lastActiveAt)

    companion object {
        fun fromJson(o: JSONObject): UserSummary = UserSummary(
            id = o.optString("id"),
            username = o.optString("username"),
            nickname = o.optString("nickname").ifBlank { o.optString("username") },
            avatar = o.optString("avatar"),
            statusEmoji = o.optString("statusEmoji", "🎧"),
            statusText = o.optString("statusText"),
            online = o.optBoolean("online"),
            lastActiveAt = o.optString("lastActiveAt"),
            friendStatus = o.optString("friendStatus"),
        )
    }
}

/** 服务端 lastActiveAt 是 ISO8601（+00:00），转成「刚刚 / 5 分钟前 / 昨天 / 3 天前」。 */
fun formatLastSeen(iso: String): String {
    if (iso.isBlank()) return "从未上线"
    val ts = runCatching {
        val normalized = iso.replace(" ", "T").replace(Regex("([+-]\\d{2}:\\d{2})$"), "$1")
        java.time.OffsetDateTime.parse(normalized).toInstant().toEpochMilli()
    }.getOrNull() ?: return "从未上线"
    val diff = System.currentTimeMillis() - ts
    if (diff < 0) return "刚刚"
    val minutes = diff / 60_000
    return when {
        minutes < 1 -> "刚刚"
        minutes < 60 -> "${minutes} 分钟前"
        minutes < 60 * 24 -> "${minutes / 60} 小时前"
        minutes < 60 * 24 * 2 -> "昨天"
        minutes < 60 * 24 * 30 -> "${minutes / (60 * 24)} 天前"
        else -> java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault()).format(java.util.Date(ts))
    }
}

/** 收到的好友申请。 */
data class FriendRequest(
    val fromUid: String,
    val username: String,
    val nickname: String,
    val avatar: String,
    val ts: Long,
)

/** 一起听房间（含成员、队列与当前曲目）。 */
data class ListenRoom(
    val code: String,
    val name: String,
    val hostUid: String,
    val hostName: String,
    val members: List<UserSummary>,
    val song: com.am.music.data.model.Song?,
    val queue: List<com.am.music.data.model.Song>,
    val queueIndex: Int,
    val positionMs: Long,
    val playing: Boolean,
    val pushedAtMs: Long,
    val revision: Int,
    /** 0.7.33：房主开启的强制跟听；成员本地 follow 被锁定为 true。 */
    val forceFollow: Boolean = false,
) {
    /** 服务端 songKey（"id|source"）：拖动排序回传用。 */
    fun queueKeyAt(index: Int): String {
        val song = queue.getOrNull(index) ?: return ""
        return song.id + "|" + (song.platform?.key ?: "local")
    }
    /** 按服务端锚点外推当前播放位置：pushedAtMs 之后每过 1 秒，进度 +1 秒。 */
    fun projectedPositionMs(): Long {
        if (!playing || pushedAtMs <= 0L) return positionMs
        return positionMs + (System.currentTimeMillis() - pushedAtMs).coerceAtLeast(0L)
    }

    companion object {
        fun fromJson(o: JSONObject): ListenRoom {
            val arr = o.optJSONArray("members") ?: JSONArray()
            val members = buildList {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { add(UserSummary.fromJson(it)) }
                }
            }
            val queue = buildList {
                o.optJSONArray("queue")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { CloudLibraryCodec.songFromJson(it) }?.let { add(it) }
                    }
                }
            }
            return ListenRoom(
                code = o.optString("code"),
                name = o.optString("name"),
                hostUid = o.optString("hostUid"),
                hostName = o.optString("hostName"),
                members = members,
                song = o.optJSONObject("song")?.let { CloudLibraryCodec.songFromJson(it) }
                    ?: queue.getOrNull(o.optInt("queueIndex")),
                queue = queue,
                queueIndex = o.optInt("queueIndex"),
                positionMs = o.optLong("positionMs"),
                playing = o.optBoolean("playing"),
                pushedAtMs = o.optLong("pushedAtMs"),
                revision = o.optInt("revision"),
                forceFollow = o.optBoolean("forceFollow"),
            )
        }
    }
}

/** listen-state 返回：房间 + 发给我的未处理邀请。 */
data class ListenStateSnapshot(
    val room: ListenRoom?,
    val invites: List<ListenInvite>,
)

/** 房内成员发来的「一起听」邀请（1 小时有效）。 */
data class ListenInvite(
    val id: String,
    val code: String,
    val roomName: String,
    val fromUid: String,
    val fromName: String,
    val createdAtMs: Long,
) {
    companion object {
        fun fromJson(o: JSONObject): ListenInvite = ListenInvite(
            id = o.optString("id"),
            code = o.optString("code"),
            roomName = o.optString("roomName"),
            fromUid = o.optString("fromUid"),
            fromName = o.optString("fromName"),
            createdAtMs = o.optLong("createdAtMs"),
        )
    }
}

/** 房间列表里的一行。 */
data class ListenRoomBrief(
    val code: String,
    val name: String,
    val hostName: String,
    val memberCount: Int,
    val songName: String,
)

/** 用户资料（与服务端 `publicUser` 对齐，客户端只留会用到的字段）。 */
data class AccountUser(
    val id: String,
    val username: String,
    val nickname: String,
    val avatar: String,
    val bio: String,
    val statusEmoji: String,
    val statusText: String,
    val banner: String,
    val wallpaper: String,
    val createdAt: String,
    val favoritesCount: Int,
    val playlistsCount: Int,
    val friendsCount: Int,
    val likesCount: Int,
) {
    val displayName: String get() = nickname.ifBlank { username }

    companion object {
        fun fromJson(json: JSONObject): AccountUser = AccountUser(
            id = json.optString("id"),
            username = json.optString("username"),
            nickname = json.optString("nickname").ifBlank { json.optString("username") },
            avatar = json.optString("avatar"),
            bio = json.optString("bio"),
            statusEmoji = json.optString("statusEmoji", "🎧"),
            statusText = json.optString("statusText"),
            banner = json.optString("banner"),
            wallpaper = json.optString("wallpaper"),
            createdAt = json.optString("createdAt"),
            favoritesCount = json.optJSONObject("stats")?.optInt("favorites") ?: 0,
            playlistsCount = json.optJSONObject("stats")?.optInt("playlists") ?: 0,
            friendsCount = json.optJSONObject("social")?.optInt("friendsCount") ?: 0,
            likesCount = json.optJSONObject("social")?.optInt("likes") ?: 0,
        )
    }

    fun toJson(): String = JSONObject().apply {
        put("id", id)
        put("username", username)
        put("nickname", nickname)
        put("avatar", avatar)
        put("bio", bio)
        put("statusEmoji", statusEmoji)
        put("statusText", statusText)
        put("banner", banner)
        put("wallpaper", wallpaper)
        put("createdAt", createdAt)
        put("stats", JSONObject().put("favorites", favoritesCount).put("playlists", playlistsCount))
        put("social", JSONObject().put("friendsCount", friendsCount).put("likes", likesCount))
    }.toString()
}

// ── 云库模型 ────────────────────────────────────────────────

/** 云端歌单（含曲目）。曲目直接来自 sync/library 返回，不看公开状态。 */
data class CloudPlaylist(
    val id: String,
    val name: String,
    val cover: String,
    val isPublic: Boolean,
    val createdAt: Long,
    val updatedAt: String,
    val songCount: Int,
    /** 原始曲目 JSON（songKey → song），导入时逐条还原。 */
    val songs: List<JSONObject>,
)

/** 服务端合并后的云库（客户端只消费歌单与收藏两块）。 */
data class CloudLibrary(
    val playlists: List<CloudPlaylist>,
    val favoriteCount: Int,
    /** 收藏原始 JSON（songKey → song），差量导入时逐条还原。 */
    val favoriteSongs: List<JSONObject>,
) {
    companion object {
        fun fromJson(json: JSONObject): CloudLibrary {
            val list = json.optJSONArray("playlists") ?: JSONArray()
            val playlists = buildList {
                for (i in 0 until list.length()) {
                    val p = list.optJSONObject(i) ?: continue
                    val songArr = p.optJSONArray("songs") ?: JSONArray()
                    add(
                        CloudPlaylist(
                            id = p.optString("id"),
                            name = p.optString("name"),
                            cover = p.optString("cover"),
                            isPublic = p.optBoolean("public"),
                            createdAt = p.optLong("createdAt"),
                            updatedAt = p.optString("updatedAt"),
                            songCount = songArr.length(),
                            songs = buildList {
                                for (j in 0 until songArr.length()) {
                                    songArr.optJSONObject(j)?.let { add(it) }
                                }
                            },
                        ),
                    )
                }
            }
            val favList = json.optJSONArray("favorites") ?: JSONArray()
            return CloudLibrary(
                playlists = playlists,
                favoriteCount = favList.length(),
                favoriteSongs = buildList {
                    for (i in 0 until favList.length()) {
                        favList.optJSONObject(i)?.let { add(it) }
                    }
                },
            )
        }
    }
}

/**
 * 本地库 ↔ 服务端云库的序列化。
 *
 * 服务端 songKey = `source:id`，与 App 的 `Song.key`（平台:id）天然同构：
 * - 在线曲 source 直接用 platform.key（qq / netease / qishui）；
 * - 本地曲统一用 `local` 前缀——服务端按字符串合并，不会和在线曲撞车，
 *   拉回来时 `local` 还原成本地曲（还原不出来就丢弃，不产生幽灵行）。
 * - 时长口径：服务端存秒，App 存毫秒，出入都换算。
 */
object CloudLibraryCodec {

    private const val LOCAL_SOURCE = "local"
    private const val AM_PREFIX = "am_"

    /** 本地歌单 → 云端 id 前缀，稳态映射：am_<roomId>，换设备也能对上同一份。 */
    fun playlistKey(localId: Long): String = "$AM_PREFIX$localId"

    fun isOwnedPlaylist(cloudId: String): Boolean = cloudId.startsWith(AM_PREFIX)

    /** songKey 反解：`source:id` → 平台 key / 本地标记。 */
    private fun sourceOf(song: JSONObject): String =
        song.optString("source").takeIf { it.isNotBlank() } ?: "qq"

    /** App 曲目 → 服务端 song JSON。 */
    fun songToJson(song: com.am.music.data.model.Song): JSONObject = JSONObject().apply {
        put("v", 1)
        put("id", song.id)
        put("name", song.title)
        put("artist", song.artist)
        put("album", song.album)
        put("duration", (song.durationMs / 1000L).toInt())
        put("size", 0)
        put("bitrate", 0)
        put("cover", song.coverUrl ?: "")
        put("link", "")
        put("url", "")
        put("is_vip", false)
        put("is_invalid", false)
        put("source", song.platform?.key ?: LOCAL_SOURCE)
    }

    /** 收藏行（Room 实体）→ 服务端 song JSON；platform 为空的行按本地曲处理。 */
    fun favoriteToJson(entity: com.am.music.data.db.FavoriteEntity): JSONObject = JSONObject().apply {
        put("v", 1)
        put("id", entity.songId.substringAfter(':', missingDelimiterValue = entity.songId))
        put("name", entity.title ?: "未命名歌曲")
        put("artist", entity.artist ?: "未知艺术家")
        put("album", entity.album ?: "")
        put("duration", ((entity.durationMs) / 1000L).toInt())
        put("size", 0)
        put("bitrate", 0)
        put("cover", entity.coverUrl ?: "")
        put("link", "")
        put("url", "")
        put("is_vip", false)
        put("is_invalid", false)
        put("source", entity.platform ?: LOCAL_SOURCE)
    }

    /** 歌单里的曲目行 → 服务端 song JSON。 */
    fun playlistSongToJson(entity: com.am.music.data.db.PlaylistSongEntity): JSONObject = JSONObject().apply {
        put("v", 1)
        put("id", entity.songId.substringAfter(':', missingDelimiterValue = entity.songId))
        put("name", entity.title ?: "未命名歌曲")
        put("artist", entity.artist ?: "未知艺术家")
        put("album", entity.album ?: "")
        put("duration", ((entity.durationMs) / 1000L).toInt())
        put("size", 0)
        put("bitrate", 0)
        put("cover", entity.coverUrl ?: "")
        put("link", "")
        put("url", "")
        put("is_vip", false)
        put("is_invalid", false)
        put("source", entity.platform ?: LOCAL_SOURCE)
    }

    /** 服务端 song JSON → App 曲目；还原不了的（陌生 source、空 id）返回 null。 */
    fun songFromJson(song: JSONObject): com.am.music.data.model.Song? {
        val source = sourceOf(song)
        val id = song.optString("id")
        if (id.isBlank()) return null
        val platform = com.am.music.data.model.OnlinePlatform.fromKey(source)
        val title = song.optString("name").ifBlank { "未命名歌曲" }
        val artist = song.optString("artist").ifBlank { "未知艺术家" }
        val cover = song.optString("cover").takeIf { it.isNotBlank() }
        val durationSec = song.optLong("duration")
        return if (platform != null) {
            com.am.music.data.model.Song(
                id = id,
                title = title,
                artist = artist,
                album = song.optString("album"),
                durationMs = durationSec * 1000L,
                uri = android.net.Uri.EMPTY,
                source = com.am.music.data.model.SongSource.ONLINE,
                platform = platform,
                coverUrl = cover,
            )
        } else if (source == LOCAL_SOURCE) {
            // 本地曲只能在本机还原：调用方有本地曲库时自行匹配，匹配不上就丢
            null
        } else {
            null
        }
    }
}
