package com.am.music.ui.listen

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.am.music.AppContainer
import com.am.music.data.account.AccountException
import com.am.music.data.account.ListenInvite
import com.am.music.data.account.ListenRoom
import com.am.music.data.account.ListenRoomBrief
import com.am.music.data.account.UserSummary
import com.am.music.data.model.OnlinePlatform
import com.am.music.data.model.Song
import com.am.music.ui.components.EmptyState
import com.am.music.ui.components.MotionIconButton
import com.am.music.ui.components.bottomBarInset
import com.am.music.ui.theme.pressFeedback
import com.am.music.ui.components.statusBarTopPadding
import com.am.music.ui.components.keyedRows
import com.am.music.ui.theme.Motion
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import kotlin.math.abs

/**
 * 一起听（0.7.28 重做）。
 *
 * 同步口径（轮询 5 秒，服务端 listen.js 同版本）：
 * - 房间带 queue[] + queueIndex，任何人都能加歌 / 跳歌 / 拖动排序 / 邀请好友；
 * - 「跟听」开着时：本地自动切到房间当前歌、进度差 >10 秒自动 seek、播放态跟随；
 * - 自己在播房间的歌时，把本地真实进度推上去，别人下一轮就看见；
 * - 进度按服务端锚点外推（projectedPositionMs），5 秒轮询 + 外推天然满足 ≤10 秒差。
 *
 * 返回卡顿修复：房间缓存在 AccountManager.listenRoom（进程级），进页立刻有房可显示，
 * 不再「先卡大厅、等一轮网络才跳进房间」。
 */
@Composable
fun ListenTogetherScreen(
    container: AppContainer,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    // 进页即读进程级缓存：在房里就直接显示房间，不等网络
    var room by remember { mutableStateOf(container.accountManager.listenRoom.value) }
    var rooms by remember { mutableStateOf<List<ListenRoomBrief>>(emptyList()) }
    var invites by remember { mutableStateOf<List<ListenInvite>>(emptyList()) }
    var joinCode by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var follow by remember { mutableStateOf(true) }
    var showInvite by remember { mutableStateOf(false) }
    var showAddSong by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        container.accountManager.listenRoom.collect { latest ->
            // 房间缓存的唯一可信源：创建 / 加入 / 轮询 / 退出都会翻新它
            if (room != latest) room = latest
        }
    }

    val current = room
    Column(modifier.fillMaxSize()) {
        Spacer(Modifier.height(statusBarTopPadding()))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 16.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MotionIconButton(onClick = onBack, modifier = Modifier.size(44.dp)) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "返回",
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = "一起听",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
        }

        if (current == null) {
        // ── 大厅：收邀请轮询（5 秒）+ 房间列表 ──
        LaunchedEffect(Unit) {
            var tick = 0
            while (true) {
                runCatching {
                    val snapshot = container.accountManager.listenState(null).getOrNull()
                    if (snapshot != null) {
                        invites = snapshot.invites
                        snapshot.room?.let { room = it }
                    }
                }
                if (tick % 3 == 0) {
                    container.accountManager.listenRooms().onSuccess { rooms = it }
                }
                tick++
                delay(5_000)
            }
        }
        Lobby(
            container = container,
            rooms = rooms,
            invites = invites,
            joinCode = joinCode,
            onJoinCodeChange = { joinCode = it },
            busy = busy,
            message = message,
            onMessage = { message = it },
            onBusy = { busy = it },
            onRoom = { room = it },
            onInvite = { invite ->
                scope.launch {
                    busy = true
                    container.accountManager.acceptListenInvite(invite)
                        .onSuccess { entered -> if (entered == null) message = "房间已结束" }
                        .onFailure { message = (it as? AccountException)?.message ?: "进房失败" }
                    busy = false
                }
            },
            onInviteDecline = { invite ->
                scope.launch {
                    runCatching { container.accountManager.listenInviteHandle(invite.id, accept = false) }
                    invites = invites.filterNot { it.id == invite.id }
                }
            },
        )
    } else {
        // ── 房内：5 秒轮询 + 跟听 + 上行推送 ──
        LaunchedEffect(current.code, follow) {
            while (true) {
                val latest = runCatching {
                    container.accountManager.listenState(current.code).getOrNull()?.room
                }.getOrNull()
                if (latest == null) {
                    message = "房间已结束"
                    break
                }
                if (follow) adoptRoomState(container, latest)
                pushLocalState(container, latest)
                delay(5_000)
            }
        }
        RoomView(
            container = container,
            room = current,
            follow = follow,
            onFollowChange = { follow = it },
            message = message,
            onMessage = { message = it },
            onLeave = {
                scope.launch {
                    container.accountManager.listenLeave(current.code)
                    message = "已退出房间"
                }
            },
            onInviteFriends = { showInvite = true },
            onAddSong = { showAddSong = true },
        )
        }
    }

    if (showInvite && current != null) {
        InviteFriendsDialog(
            container = container,
            code = current.code,
            onDismiss = { showInvite = false },
            onMessage = { message = it },
        )
    }
    if (showAddSong && current != null) {
        AddSongDialog(
            container = container,
            code = current.code,
            onDismiss = { showAddSong = false },
            onMessage = { message = it },
        )
    }

    message?.let { msg ->
        LaunchedEffect(msg) {
            delay(3_000)
            message = null
        }
    }
}

// ── 同步内核 ────────────────────────────────────────────────

/**
 * 把本地播放器对齐到房间状态（只在跟听开时调用）：
 * - 歌不同 → 整条队列切过去 + seek 到外推位置；
 * - 歌相同 → 进度差 >10 秒才 seek（防跳变），播放态不一致时跟平。
 */
private suspend fun adoptRoomState(container: AppContainer, room: ListenRoom) {
    val manager = container.playbackManager
    val local = manager.state.value
    val target = room.queue.getOrNull(room.queueIndex) ?: room.song ?: return
    val maxPos = target.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE
    val projected = room.projectedPositionMs().coerceIn(0L, maxPos)
    if (local.currentSong?.key != target.key) {
        val queue = room.queue.ifEmpty { listOf(target) }
        val index = if (room.queue.isEmpty()) 0 else room.queueIndex
        manager.playContext(queue, index)
        runCatching { manager.seekTo(projected) }
    } else {
        val drift = local.positionMs - projected
        if (abs(drift) > 10_000L) runCatching { manager.seekTo(projected) }
        if (room.playing != local.isPlaying) manager.togglePlayPause()
    }
}

/** 自己在播房间的歌才上行推送，别把「正在听别的」噪声盖到房间状态上。 */
private suspend fun pushLocalState(container: AppContainer, room: ListenRoom) {
    val state = container.playbackManager.state.value
    val local = state.currentSong ?: return
    val inQueue = room.queue.any { it.key == local.key } || room.song?.key == local.key
    if (!inQueue) return
    runCatching {
        container.accountManager.listenPush(
            code = room.code,
            song = local,
            positionMs = state.positionMs,
            playing = state.isPlaying,
        )
    }
}

// ── 大厅 ────────────────────────────────────────────────────

@Composable
private fun Lobby(
    container: AppContainer,
    rooms: List<ListenRoomBrief>,
    invites: List<ListenInvite>,
    joinCode: String,
    onJoinCodeChange: (String) -> Unit,
    busy: Boolean,
    message: String?,
    onMessage: (String?) -> Unit,
    onBusy: (Boolean) -> Unit,
    onRoom: (ListenRoom) -> Unit,
    onInvite: (ListenInvite) -> Unit,
    onInviteDecline: (ListenInvite) -> Unit,
) {
    val scope = rememberCoroutineScope()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
    ) {
        if (invites.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "邀请",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            invites.forEach { invite ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(invite.fromName, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "邀请你去「${invite.roomName}」一起听",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Button(onClick = { onInvite(invite) }, enabled = !busy) { Text("接受") }
                    Spacer(Modifier.width(4.dp))
                    TextButton(onClick = { onInviteDecline(invite) }) { Text("拒绝") }
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Button(
            onClick = {
                scope.launch {
                    onBusy(true)
                    container.accountManager.listenCreate("我的房间")
                        .onSuccess {
                            onRoom(it)
                            onMessage("房间已创建，把房间码发给好友")
                        }
                        .onFailure { onMessage((it as? AccountException)?.message ?: "创建失败") }
                    onBusy(false)
                }
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (busy) "创建中…" else "创建房间") }

        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = joinCode,
                onValueChange = { onJoinCodeChange(it.uppercase().take(8)) },
                singleLine = true,
                label = { Text("房间码") },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            TextButton(
                enabled = joinCode.length >= 4 && !busy,
                onClick = {
                    scope.launch {
                        onBusy(true)
                        container.accountManager.listenJoin(joinCode.trim())
                            .onSuccess { onRoom(it) }
                            .onFailure { onMessage((it as? AccountException)?.message ?: "加入失败") }
                        onBusy(false)
                    }
                },
            ) { Text("加入") }
        }

        message?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 6.dp),
            )
        }

        if (rooms.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            Text(
                text = "正在进行的房间",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            rooms.forEach { brief ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .pressFeedback(scale = 1f, dim = 0.06f)
                        .clickable {
                            scope.launch {
                                container.accountManager.listenJoin(brief.code)
                                    .onSuccess { onRoom(it) }
                                    .onFailure { onMessage("加入失败") }
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(brief.name, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            text = buildString {
                                append(brief.hostName.ifBlank { "?" }).append(" 的房间 · ")
                                append(brief.memberCount).append(" 人")
                                if (brief.songName.isNotBlank()) append(" · 《").append(brief.songName).append("》")
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = brief.code,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
        Spacer(Modifier.height(bottomBarInset() + 24.dp))
    }
}

// ── 房间 ────────────────────────────────────────────────────

@Composable
private fun RoomView(
    container: AppContainer,
    room: ListenRoom,
    follow: Boolean,
    onFollowChange: (Boolean) -> Unit,
    message: String?,
    onMessage: (String?) -> Unit,
    onLeave: () -> Unit,
    onInviteFriends: () -> Unit,
    onAddSong: () -> Unit,
) {
    val playback by container.playbackManager.state.collectAsState()
    val clipboard = LocalClipboardManager.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(room.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text(
                    text = "房间码 ${room.code} · ${room.hostName} 的房间",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = { clipboard.setText(AnnotatedString(room.code)) }) { Text("复制码") }
            TextButton(onClick = onLeave) { Text("退出", color = MaterialTheme.colorScheme.error) }
        }

        // 当前歌卡片 + 跟听开关 + 本地播放控制
        val song = room.song
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .padding(12.dp)
                .animateContentSize(animationSpec = Motion.settle()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (song != null && !song.coverUrl.isNullOrBlank()) {
                AsyncImage(
                    model = song.coverUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(10.dp)),
                )
                Spacer(Modifier.width(12.dp))
            }
            Column(Modifier.weight(1f)) {
                if (song == null) {
                    Text("队列是空的，点右下角加一首", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Text(song.title, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                    Text(
                        text = song.artist,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                    val shownMs = if (playback.currentSong?.key == song.key) playback.positionMs else room.projectedPositionMs()
                    val fraction = animateFloatAsState(
                        targetValue = if (song.durationMs > 0) (shownMs.toFloat() / song.durationMs).coerceIn(0f, 1f) else 0f,
                        animationSpec = tween(300),
                        label = "listenProgress",
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp)
                            .height(3.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(fraction.value)
                                .height(3.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary),
                        )
                    }
                    Text(
                        text = (if (room.playing) "播放中 " else "已暂停 ") + formatMs(shownMs) +
                            (if (!follow) " · 未跟听" else ""),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            // 本地播放/暂停：只动自己的播放器，别人通过推送看到播放态
            if (song != null && playback.currentSong?.key == song.key) {
                MotionIconButton(onClick = { container.playbackManager.togglePlayPause() }) {
                    Icon(
                        imageVector = if (playback.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (playback.isPlaying) "暂停" else "播放",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "跟听",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Switch(checked = follow, onCheckedChange = onFollowChange)
        }

        // 成员横排
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            room.members.take(8).forEach { member ->
                MemberChip(member, isHost = member.id == room.hostUid)
            }
            if (room.members.size > 8) {
                Text("+${room.members.size - 8}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        message?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 4.dp),
            )
        }

        TextButton(onClick = onInviteFriends, modifier = Modifier.padding(top = 4.dp)) {
            Icon(Icons.Default.PersonAdd, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text("邀请好友")
        }

        QueueSection(
            container = container,
            room = room,
            onMessage = onMessage,
            onAddSong = onAddSong,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.height(bottomBarInset() + 24.dp))
    }
}

@Composable
private fun MemberChip(member: UserSummary, isHost: Boolean) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            if (member.avatar.isNotBlank()) {
                AsyncImage(
                    model = member.avatar,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().clip(CircleShape),
                )
            } else {
                Text(member.displayName.firstOrNull()?.toString() ?: "?", style = MaterialTheme.typography.labelSmall)
            }
        }
        Spacer(Modifier.width(6.dp))
        Text(
            text = member.displayName + if (isHost) "·房主" else "",
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
        )
    }
}

/** 队列：所有人可点播 / 拖动排序 / 删除；右上角加歌。 */
@Composable
private fun QueueSection(
    container: AppContainer,
    room: ListenRoom,
    onMessage: (String?) -> Unit,
    onAddSong: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    // 本地队列镜像：拖动期间不让轮询刷新打断手感；拖完推服务端，新一轮房间数据回来再对齐
    var localQueue by remember { mutableStateOf(room.queue) }
    var lastRevision by remember { mutableStateOf(room.revision) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(room.revision, room.code) {
        if (!dragging && room.revision != lastRevision) {
            lastRevision = room.revision
            localQueue = room.queue
        }
    }

    val lazyListState = rememberLazyListState()
    val reorderableState = rememberReorderableLazyListState(lazyListState) { from, to ->
        localQueue = localQueue.toMutableList().apply {
            add(to.index, removeAt(from.index))
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "队列（${localQueue.size}）",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onAddSong) {
            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text("加歌")
        }
    }

    if (localQueue.isEmpty()) {
        EmptyState(
            title = "还没有歌",
            subtitle = "任何人都可以加歌，加完自动排在队尾",
            modifier = Modifier.fillMaxWidth(),
        )
        return
    }

    LazyColumn(
        state = lazyListState,
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        contentPadding = PaddingValues(bottom = bottomBarInset()),
    ) {
        val rows = localQueue.keyedRows { it.key }
        itemsIndexed(rows, key = { _, row -> row.first }) { index, row ->
            val song = row.second
            ReorderableItem(
                reorderableState,
                key = song.key,
                modifier = Modifier.animateItem(
                    placementSpec = Motion.place(),
                    fadeInSpec = tween(280, easing = Motion.EmphasizedDecel),
                    fadeOutSpec = tween(170, easing = Motion.EmphasizedAccel),
                ),
            ) { isDragging ->
                val interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                var wasDragging by remember { mutableStateOf(false) }
                LaunchedEffect(isDragging) {
                    if (wasDragging && !isDragging) {
                        dragging = false
                        runCatching {
                            container.accountManager.listenReorder(room.code, localQueue.map { it.key + "|" + (it.platform?.key ?: "local") })
                        }
                    } else if (isDragging) {
                        dragging = true
                    }
                    wasDragging = isDragging
                }
                val isCurrent = index == room.queueIndex
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            when {
                                isDragging -> MaterialTheme.colorScheme.surfaceVariant
                                isCurrent -> MaterialTheme.colorScheme.surfaceContainerHigh
                                else -> Color.Transparent
                            },
                        )
                        .pressFeedback(scale = 1f, dim = 0.05f)
                        .clickable {
                            // 点播：任何人可跳；先推服务端（别人下一轮跟上），本地也立刻切
                            scope.launch {
                                runCatching { container.accountManager.listenSkip(room.code, index) }
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${index + 1}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.width(20.dp),
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = song.title,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                        )
                        Text(
                            text = song.artist,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                    MotionIconButton(onClick = {
                        scope.launch {
                            runCatching { container.accountManager.listenRemoveSong(room.code, index) }
                                .onSuccess { onMessage(null) }
                        }
                    }) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "从队列移除",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Icon(
                        imageVector = Icons.Default.DragHandle,
                        contentDescription = "拖动排序",
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier
                            .padding(start = 4.dp)
                            .size(22.dp)
                            .draggableHandle(interactionSource = interactionSource),
                    )
                }
            }
        }
    }
}

// ── 弹层 ────────────────────────────────────────────────────

/** 邀请好友：列出全部好友，一键发邀请（1 小时内有效）。 */
@Composable
private fun InviteFriendsDialog(
    container: AppContainer,
    code: String,
    onDismiss: () -> Unit,
    onMessage: (String?) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var friends by remember { mutableStateOf<List<UserSummary>?>(null) }
    var invited by remember { mutableStateOf(setOf<String>()) }
    LaunchedEffect(Unit) {
        container.accountManager.friends().onSuccess { friends = it }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("邀请好友") },
        text = {
            when (val list = friends) {
                null -> Text("读取好友中…")
                else -> if (list.isEmpty()) Text("还没有好友，先去好友页加一个")
                else LazyColumn {
                    itemsIndexed(list, key = { _, it -> it.id }) { _, friend ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(friend.displayName, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    text = "@${friend.username}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            val done = friend.username in invited
                            TextButton(enabled = !done, onClick = {
                                scope.launch {
                                    runCatching { container.accountManager.listenInvite(code, friend.username) }
                                        .onSuccess {
                                            invited = invited + friend.username
                                            onMessage("已邀请 ${friend.displayName}")
                                        }
                                        .onFailure { onMessage("邀请失败") }
                                }
                            }) { Text(if (done) "已邀请" else "邀请") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } },
    )
}

/** 加歌：在线搜索（默认 QQ），点一下进队尾。 */
@Composable
private fun AddSongDialog(
    container: AppContainer,
    code: String,
    onDismiss: () -> Unit,
    onMessage: (String?) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var keyword by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<Song>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var added by remember { mutableStateOf(setOf<String>()) }

    fun doSearch() {
        if (keyword.isBlank()) return
        scope.launch {
            searching = true
            results = runCatching {
                container.onlineMusicRepository.search(keyword.trim(), OnlinePlatform.QQ)
            }.getOrDefault(emptyList())
            searching = false
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("给房间加歌") },
        text = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = keyword,
                        onValueChange = { keyword = it },
                        singleLine = true,
                        label = { Text("搜索歌曲") },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { doSearch() }, enabled = keyword.isNotBlank() && !searching) {
                        Text(if (searching) "…" else "搜索")
                    }
                }
                Spacer(Modifier.height(8.dp))
                if (results.isEmpty()) {
                    Text(
                        text = if (searching) "搜索中…" else "输入歌名搜一下，点歌进队尾",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(modifier = Modifier.height(280.dp)) {
                        itemsIndexed(results, key = { _, it -> it.key }) { _, song ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .pressFeedback(scale = 1f, dim = 0.05f)
                                    .clickable {
                                        if (song.key in added) return@clickable
                                        scope.launch {
                                            runCatching { container.accountManager.listenAddSong(code, song) }
                                                .onSuccess {
                                                    added = added + song.key
                                                    onMessage("《${song.title}》已进队列")
                                                }
                                                .onFailure { onMessage("加歌失败") }
                                        }
                                    }
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(song.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                                    Text(
                                        text = song.artist,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                    )
                                }
                                Text(
                                    text = if (song.key in added) "已在队列" else "加入",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (song.key in added) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } },
    )
}

private fun formatMs(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(total / 60, total % 60)
}
