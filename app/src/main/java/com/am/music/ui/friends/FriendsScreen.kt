package com.am.music.ui.friends

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import com.am.music.AppContainer
import com.am.music.data.account.AccountException
import com.am.music.data.account.FriendRequest
import com.am.music.data.account.UserSummary
import com.am.music.ui.components.EmptyState
import com.am.music.ui.components.MotionIconButton
import com.am.music.ui.components.bottomBarInset
import com.am.music.ui.components.statusBarTopPadding
import kotlinx.coroutines.launch

/**
 * 好友管理。
 *
 * 三段结构，从上到下：加好友（搜用户名/昵称）、好友申请（待我处理）、好友列表。
 * 好友行右侧永远显示「在线」或「最后上线 X」——这是用户明确要的信息，
 * 也是判断「现在发一起听邀请有没有人接」的唯一依据。
 */
@Composable
fun FriendsScreen(
    container: AppContainer,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var friends by remember { mutableStateOf<List<UserSummary>>(emptyList()) }
    var requests by remember { mutableStateOf<List<FriendRequest>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var keyword by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<UserSummary>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    suspend fun reload() {
        container.accountManager.friends().onSuccess { friends = it }
        container.accountManager.friendRequests().onSuccess { requests = it }
        loading = false
    }

    LaunchedEffect(Unit) { reload() }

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
                text = "好友",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "${friends.count { it.online }} 人在线 / ${friends.size} 位好友",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // 搜索加好友
        Row(
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = keyword,
                onValueChange = { keyword = it },
                singleLine = true,
                label = { Text("搜索用户名或昵称") },
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            TextButton(
                enabled = keyword.isNotBlank() && !searching,
                onClick = {
                    scope.launch {
                        searching = true
                        container.accountManager.searchUsers(keyword.trim())
                            .onSuccess { results = it; message = if (it.isEmpty()) "没找到这个用户" else null }
                            .onFailure { message = "搜索失败，检查网络" }
                        searching = false
                    }
                },
            ) { Text(if (searching) "…" else "搜索") }
        }

        message?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 2.dp),
            )
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp + bottomBarInset()),
        ) {
            if (results.isNotEmpty()) {
                item(key = "search-header") { SectionTitle("搜索结果") }
                items(results, key = { "s-" + it.id }) { user ->
                    UserRow(
                        user = user,
                        trailing = if (user.friendStatus == "friends") "已是好友" else "加好友",
                        onTrailing = {
                            scope.launch {
                                container.accountManager.requestFriend(user.username)
                                    .onSuccess { status ->
                                        message = if (status == "friends") "你们已成为好友" else "已发送申请"
                                        reload()
                                    }
                                    .onFailure { message = (it as? AccountException)?.message ?: "发送失败" }
                            }
                        },
                    )
                }
            }

            if (requests.isNotEmpty()) {
                item(key = "req-header") { SectionTitle("好友申请（${requests.size}）") }
                items(requests, key = { "r-" + it.fromUid }) { request ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MiniAvatar(request.avatar, request.nickname.ifBlank { request.username })
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(request.nickname.ifBlank { request.username }, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                text = "@${request.username} 想加你为好友",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = {
                            scope.launch {
                                container.accountManager.handleFriend(request.username, accept = true)
                                reload()
                            }
                        }) { Text("接受") }
                        TextButton(onClick = {
                            scope.launch {
                                container.accountManager.handleFriend(request.username, accept = false)
                                reload()
                            }
                        }) { Text("忽略", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }

            item(key = "friends-header") { SectionTitle("我的好友") }
            if (loading) {
                item(key = "loading") {
                    Text(
                        text = "正在加载…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                    )
                }
            } else if (friends.isEmpty()) {
                item(key = "empty") {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                        EmptyState(
                            title = "还没有好友",
                            subtitle = "在上面搜用户名，发出第一条好友申请",
                            modifier = Modifier.padding(top = 24.dp),
                        )
                    }
                }
            } else {
                // 在线的排前面，其次按最后活跃时间倒序
                val sorted = friends.sortedWith(
                    compareByDescending<UserSummary> { it.online }.thenByDescending { it.lastActiveAt },
                )
                items(sorted, key = { it.id }) { friend ->
                    UserRow(
                        user = friend,
                        trailing = friend.presenceText,
                        trailingIsPresence = true,
                        onTrailing = null,
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outline,
    )
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
    )
}

@Composable
private fun UserRow(
    user: UserSummary,
    trailing: String,
    trailingIsPresence: Boolean = false,
    onTrailing: (() -> Unit)?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MiniAvatar(user.avatar, user.displayName)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = user.displayName,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (user.online) FontWeight.SemiBold else FontWeight.Normal,
            )
            Text(
                text = buildString {
                    append("@").append(user.username)
                    if (user.statusText.isNotBlank()) append(" · ").append(user.statusEmoji).append(user.statusText)
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (trailingIsPresence) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(
                            if (user.online) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.outline,
                        ),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = trailing,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (user.online) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            TextButton(onClick = { onTrailing?.invoke() }) { Text(trailing) }
        }
    }
}

@Composable
private fun MiniAvatar(url: String, name: String) {
    if (url.isNotBlank()) {
        AsyncImage(
            model = url,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape),
        )
    } else {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = name.firstOrNull()?.toString() ?: "?",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}
