package com.am.music.ui.listen

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.am.music.AppContainer
import com.am.music.data.account.AccountException
import com.am.music.data.account.ListenRoom
import com.am.music.data.account.ListenRoomBrief
import com.am.music.ui.components.MotionIconButton
import com.am.music.ui.components.bottomBarInset
import com.am.music.ui.components.statusBarTopPadding
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 一起听。
 *
 * 同步口径（轮询，3 秒一次）：
 * - 进房后拉 `listen-state`，拿到「当前歌曲 + 位置 + 是否在播 + 服务端锚点时间」；
 * - 自己播放状态一变（切歌/暂停/播放）就把状态推上去，别人下一轮就看见；
 * - 位置按服务端锚点外推，看到的是「对方现在大概听到第几秒」，不是死数。
 *
 * 房间本身只存「谁在听、听什么」，音频仍由每个人自己的播放器播——不做音频转发。
 */
@Composable
fun ListenTogetherScreen(
    container: AppContainer,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var room by remember { mutableStateOf<ListenRoom?>(null) }
    var rooms by remember { mutableStateOf<List<ListenRoomBrief>>(emptyList()) }
    var joinCode by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    // 我在不在某个房间；在就按 3 秒轮询 + 推送本地播放状态
    DisposableEffect(room?.code) {
        val code = room?.code
        if (code == null) return@DisposableEffect onDispose { }
        val job = scope.launch {
            while (true) {
                container.accountManager.listenState(code).onSuccess { latest ->
                    if (latest == null) {
                        room = null
                        message = "房间已结束"
                        return@launch
                    }
                    room = latest
                }
                // 本地播放状态上行：只推自己的真实进度，别人的进度不会被自己覆盖成噪声
                val state = container.playbackManager.state.value
                runCatching {
                    container.accountManager.listenPush(
                        code = code,
                        song = state.currentSong,
                        positionMs = state.positionMs,
                        playing = state.isPlaying,
                    )
                }
                delay(3_000)
            }
        }
        onDispose { job.cancel() }
    }

    LaunchedEffect(Unit) {
        container.accountManager.listenState(null).onSuccess { room = it }
        container.accountManager.listenRooms().onSuccess { rooms = it }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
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

        val current = room
        if (current == null) {
            // 未进房：创建 / 输码加入 / 房间列表
            Column(Modifier.padding(horizontal = 24.dp)) {
                Text(
                    text = "和好友同步听同一首歌",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = {
                        scope.launch {
                            busy = true
                            container.accountManager.listenCreate("我的房间")
                                .onSuccess { room = it; message = "房间已创建，把房间码发给好友" }
                                .onFailure { message = (it as? AccountException)?.message ?: "创建失败" }
                            busy = false
                        }
                    },
                    enabled = !busy,
                ) { Text(if (busy) "创建中…" else "创建房间") }

                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = joinCode,
                        onValueChange = { joinCode = it.uppercase().take(8) },
                        singleLine = true,
                        label = { Text("房间码") },
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    TextButton(
                        enabled = joinCode.length >= 4 && !busy,
                        onClick = {
                            scope.launch {
                                busy = true
                                container.accountManager.listenJoin(joinCode.trim())
                                    .onSuccess { room = it; message = null }
                                    .onFailure {
                                        message = (it as? AccountException)?.message ?: "加入失败"
                                    }
                                busy = false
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
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 12.dp),
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outline,
                    )
                    Text(
                        text = "正在进行的房间",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    rooms.forEach { brief ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = brief.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                                Text(
                                    text = buildString {
                                        append(brief.hostName.ifBlank { "?" }).append(" 的房间 · ")
                                        append(brief.memberCount).append(" 人")
                                        if (brief.songName.isNotBlank()) append(" · 正在听《").append(brief.songName).append("》")
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(onClick = {
                                scope.launch {
                                    container.accountManager.listenJoin(brief.code)
                                        .onSuccess { room = it }
                                        .onFailure { message = "加入失败，房间可能已结束" }
                                }
                            }) { Text("加入") }
                        }
                    }
                }
            }
        } else {
            // 在房里：房间码 + 当前歌曲 + 成员（在线/最后上线）
            Column(Modifier.padding(horizontal = 24.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = current.name,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "房间码 ${current.code} · ${current.hostName} 的房间",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = {
                        scope.launch {
                            container.accountManager.listenLeave(current.code)
                            room = null
                            message = "已退出房间"
                        }
                    }) { Text("退出", color = MaterialTheme.colorScheme.error) }
                }

                Spacer(Modifier.height(12.dp))
                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                Spacer(Modifier.height(12.dp))

                // 当前歌曲
                val song = current.song
                if (song == null) {
                    Text(
                        text = "还在选歌，等房主播一首",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (!song.coverUrl.isNullOrBlank()) {
                            AsyncImage(
                                model = song.coverUrl,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(4.dp)),
                            )
                            Spacer(Modifier.width(12.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(song.title, style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = song.artist,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = (if (current.playing) "播放中 " else "已暂停 ") +
                                    formatMs(current.projectedPositionMs()),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        TextButton(onClick = {
                            if (song.isOnline || song.uri != android.net.Uri.EMPTY) {
                                container.playbackManager.playContext(listOf(song), 0)
                                message = "已切到这首歌"
                            } else {
                                message = "这首歌需要本机有对应音源"
                            }
                        }) { Text("跟着听") }
                    }
                }

                Spacer(Modifier.height(16.dp))
                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "房间成员（${current.members.size}）",
                    style = MaterialTheme.typography.titleSmall,
                )
                current.members.forEach { member ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (member.avatar.isNotBlank()) {
                            AsyncImage(
                                model = member.avatar,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape),
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(member.displayName.firstOrNull()?.toString() ?: "?")
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = member.displayName + if (member.id == current.hostUid) "  （房主）" else "",
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                text = member.presenceText,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (member.online) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }

        Spacer(Modifier.height(bottomBarInset() + 24.dp))
    }
}

private fun formatMs(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(total / 60, total % 60)
}
