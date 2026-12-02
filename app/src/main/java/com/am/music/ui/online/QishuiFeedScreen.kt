package com.am.music.ui.online

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.am.music.AppContainer
import com.am.music.data.model.Song
import com.am.music.ui.components.rememberPlayAction
import com.am.music.ui.theme.pressFeedback
import com.am.music.playback.PlaybackNotice
import kotlinx.coroutines.launch

/**
 * 汽水推荐流（刷音乐）：全屏竖滑，一页一首。
 *
 * 版式对齐汽水「刷音乐」的形态，观感跟全 App 一套语言：
 * - 主题色只认 [MaterialTheme]（colorScheme.primary/背景），不再自带一套硬编码配色；
 *   封面整页铺开时文字用白/灰压在图上（任何主题下都可读），空白兜底用主题背景色；
 * - 背景 = 当前封面放大 1.3 倍 + 高斯模糊 + 自上而下渐暗（API < 31 无模糊，仍有渐暗兜底）；
 * - 中央旋转唱片：播放时 20s/圈匀速转，暂停即停；
 * - 左下歌名 / 歌手 / 专辑；右下操作栏：收藏、下一首播、进播放页；
 * - 上滑换歌，下滑回上一首；剩余 ≤3 首自动续载下一轮 6 首，滑不到底；
 * - 正在播队尾时新一批到位会直接接进播放队列（playNextAll），
 *   坐着不动听完整批也不会绕回第一首。
 */
@Composable
fun QishuiFeedScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onOpenPlayer: () -> Unit,
    viewModel: QishuiFeedViewModel = viewModel { QishuiFeedViewModel(container) },
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val playback by container.playbackManager.state.collectAsStateWithLifecycle()
    val play = rememberPlayAction(container)

    val pagerState = rememberPagerState(pageCount = { state.songs.size })
    var started by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // 进页起播：第一批到位且还没为这个 feed 起过播时，从第 0 首播起
    LaunchedEffect(state.songs.isNotEmpty()) {
        if (!started && state.songs.isNotEmpty()) {
            started = true
            play(state.songs, 0)
        }
    }

    // 翻页即切歌；只在「当前播放的不是这一页」时才发起，暂停后翻回来不会重头再播
    LaunchedEffect(pagerState.settledPage, state.songs.size) {
        val song = state.songs.getOrNull(pagerState.settledPage)
        if (song != null && playback.currentSong?.key != song.key) {
            play(state.songs, pagerState.settledPage)
        }
        if (state.songs.size - pagerState.settledPage <= QishuiFeedViewModel.PREFETCH_THRESHOLD) {
            viewModel.loadMore()
        }
    }

    // 队尾续队列：正在播的那首是「追加前」的队尾时，把新一批按顺序接上，
    // 否则 6 首播完播放器会按自己的列表循环绕回第一首
    var tailKey by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state.songs.size) {
        val s = state.songs
        if (s.isNotEmpty()) tailKey = s.last().key
    }
    LaunchedEffect(Unit) {
        viewModel.appended.collect { added ->
            val cur = playback.currentSong ?: return@collect
            val lastBeforeAppend = state.songs.getOrNull(state.songs.size - added.size - 1)
            if (cur.key == tailKey || cur.key == lastBeforeAppend?.key) {
                container.playbackManager.playNextAll(added)
            }
        }
    }

    // 收藏状态按歌记忆，进页取一次，本页内切换即时反馈
    val favoriteMap = remember { mutableStateMapOf<String, Boolean>() }
    val currentSong = state.songs.getOrNull(pagerState.settledPage)
    LaunchedEffect(currentSong?.key) {
        val song = currentSong ?: return@LaunchedEffect
        favoriteMap[song.key] = runCatching {
            container.favoritesRepository.isFavorite(song.key)
        }.getOrDefault(false)
    }

    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        when {
            // 首屏骨架：整页一圈进度；自动重连中显示第几次
            state.songs.isEmpty() && !state.initialFailed -> Column(
                Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                CircularProgressIndicator(
                    color = MaterialTheme.colorScheme.primary,
                    strokeWidth = 2.dp,
                )
                if (state.initialRetry > 1) {
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = "连接不太稳，自动重试中 ${state.initialRetry}/${QishuiFeedViewModel.INITIAL_ATTEMPTS}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            state.songs.isEmpty() && state.initialFailed -> Column(
                Modifier.fillMaxSize().padding(horizontal = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(
                    imageVector = Icons.Default.GraphicEq,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(44.dp),
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    text = "推荐流连不上了，检查网络后再试",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(18.dp))
                Text(
                    text = "重试",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(MaterialTheme.colorScheme.primary)
                        .clickable { viewModel.refresh() }
                        .padding(horizontal = 28.dp, vertical = 10.dp),
                )
            }

            else -> VerticalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                key = { index -> state.songs.getOrNull(index)?.key ?: "page-$index" },
                beyondViewportPageCount = 1,
            ) { page ->
                val song = state.songs.getOrNull(page) ?: return@VerticalPager
                FeedPage(
                    song = song,
                    isCurrent = page == pagerState.settledPage,
                    isPlaying = playback.isPlaying && playback.currentSong?.key == song.key,
                    isFavorite = favoriteMap[song.key] ?: false,
                    container = container,
                    onTogglePlay = { container.playbackManager.togglePlayPause() },
                    onToggleFavorite = {
                        scope.launch {
                            val now = runCatching {
                                container.favoritesRepository.toggle(song)
                            }.getOrDefault(false)
                            favoriteMap[song.key] = now
                            if (now) PlaybackNotice.brief("已收藏")
                        }
                    },
                    onPlayNext = {
                        container.playbackManager.playNext(song)
                        PlaybackNotice.brief("已加入下一首播放")
                    },
                    onOpenPlayer = onOpenPlayer,
                )
            }
        }

        // ---------------------------------------------- 底部状态条（浮在 pager 上）
        if (state.songs.isNotEmpty()) {
            when {
                state.loadMoreFailed -> Text(
                    text = "下一批没接上，点我重试",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 28.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.Black.copy(alpha = 0.55f))
                        .clickable { viewModel.loadMore() }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
                state.loading -> Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 28.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.Black.copy(alpha = 0.45f))
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(
                        color = Color.White.copy(alpha = 0.85f),
                        strokeWidth = 1.6.dp,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "正在备好下一批",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.85f),
                    )
                }
            }
        }

        // ------------------------------------------------------------ 顶栏（浮在 pager 上）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "返回",
                tint = Color.White,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClick = onBack)
                    .padding(12.dp)
                    .size(20.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = "汽水推荐",
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
            )
            Spacer(Modifier.weight(1f))
            if (state.refreshing) {
                CircularProgressIndicator(
                    color = Color.White.copy(alpha = 0.9f),
                    strokeWidth = 1.6.dp,
                    modifier = Modifier.size(18.dp),
                )
            } else {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = "换一批",
                    tint = Color.White.copy(alpha = 0.9f),
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable { viewModel.refresh() }
                        .padding(12.dp)
                        .size(20.dp),
                )
            }
        }
    }
}

/** 单页：模糊封面背景 + 渐暗 + 旋转唱片 + 左下信息 + 右下操作栏。 */
@Composable
private fun FeedPage(
    song: Song,
    isCurrent: Boolean,
    isPlaying: Boolean,
    isFavorite: Boolean,
    container: AppContainer,
    onTogglePlay: () -> Unit,
    onToggleFavorite: () -> Unit,
    onPlayNext: () -> Unit,
    onOpenPlayer: () -> Unit,
) {
    val context = LocalContext.current
    val cover = song.coverUrl ?: song.albumArtUri?.toString()

    Box(modifier = Modifier.fillMaxSize()) {
        // 背景：封面 1.3 倍 + 模糊 + 底部渐暗，文字永远压得住
        if (cover != null) {
            AsyncImage(
                model = ImageRequest.Builder(context).data(cover).crossfade(260).build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = 1.3f
                        scaleY = 1.3f
                    }
                    .blur(48.dp),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = 0.25f),
                        0.45f to Color.Black.copy(alpha = 0.35f),
                        1f to Color.Black.copy(alpha = 0.82f),
                    ),
                ),
        )

        // 点击空白处播放/暂停
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onTogglePlay,
                ),
        )

        // 中央旋转唱片（只在当前页渲染动画，非当前页保持静止，省电省帧）
        val spin = rememberInfiniteTransition(label = "disc")
        val angle by spin.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(20_000, easing = LinearEasing)),
            label = "angle",
        )
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (isCurrent && cover != null) {
                AsyncImage(
                    model = ImageRequest.Builder(context).data(cover).crossfade(260).build(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(264.dp)
                        .graphicsLayer { rotationZ = if (isPlaying) angle else 0f }
                        .clip(CircleShape)
                        .border(1.dp, Color.White.copy(alpha = 0.18f), CircleShape),
                )
            } else {
                Icon(
                    imageVector = Icons.Default.MusicNote,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.18f),
                    modifier = Modifier.size(64.dp),
                )
            }
        }

        // ------------------------------------------------------------ 右下操作栏
        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 18.dp, bottom = 132.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            FeedAction(
                icon = if (isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                label = if (isFavorite) "已收藏" else "收藏",
                tint = if (isFavorite) MaterialTheme.colorScheme.primary else Color.White,
                onClick = onToggleFavorite,
            )
            FeedAction(
                icon = Icons.AutoMirrored.Filled.QueueMusic,
                label = "下一首",
                onClick = onPlayNext,
            )
            FeedAction(
                icon = Icons.Default.GraphicEq,
                label = "歌词",
                onClick = onOpenPlayer,
            )
        }

        // ------------------------------------------------------------ 左下歌曲信息
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth(0.72f)
                .padding(start = 22.dp, bottom = 96.dp),
        ) {
            Text(
                text = song.title,
                style = MaterialTheme.typography.headlineSmall,
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = listOf(song.artist, song.album).filter { it.isNotBlank() }.joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.72f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun FeedAction(
    icon: ImageVector,
    label: String,
    tint: Color = Color.White,
    onClick: () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .pressFeedback(scale = 0.86f, haptic = true)
                .clickable(onClick = onClick)
                .padding(2.dp),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.75f),
        )
    }
}
