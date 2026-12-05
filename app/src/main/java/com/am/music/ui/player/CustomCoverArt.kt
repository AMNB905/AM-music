package com.am.music.ui.player

import android.graphics.Matrix
import android.net.Uri
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import coil.compose.AsyncImage
import com.am.music.data.cover.CustomCover
import java.io.File
import kotlin.math.max

/**
 * 自定义封面（0.7.44）。
 *
 * 尺寸、圆角、裁剪比例都跟原来的 [AlbumArt] 大封面对齐：正方形 1:1、
 * 圆角 3dp、260dp 见方——用户换了图只是换了「图」，不该连版式一起变。
 *
 * 裁剪参数按「正方形视窗」的归一化比例存（[CustomCover.transform]），
 * 这里用 graphicsLayer 还原：先按 scale 放大，再按 offset 平移。
 * 视频用 TextureView + 独立的 ExoPlayer（静音、单曲循环、不参与播放队列），
 * 只在这张封面可见时存在，离开页面就释放。
 */
@Composable
internal fun CustomCoverArt(
    cover: CustomCover,
    size: Dp,
    shape: Shape = RoundedCornerShape(3.dp),
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val boxPx = with(density) { size.toPx() }
    val t = cover.transform
    val layer = modifier
        .size(size)
        .clip(shape)
        .background(Color.Black)
        .graphicsLayer {
            scaleX = t.scale
            scaleY = t.scale
            translationX = t.offsetX * boxPx
            translationY = t.offsetY * boxPx
        }

    if (cover.isVideo) {
        VideoCover(cover = cover, modifier = layer)
    } else {
        AsyncImage(
            model = File(cover.path),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = layer,
        )
    }
}

@Composable
private fun VideoCover(cover: CustomCover, modifier: Modifier) {
    val context = LocalContext.current
    val t = cover.transform
    val player = remember(cover.path) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(File(cover.path))))
            repeatMode = Player.REPEAT_MODE_ONE
            volume = 0f
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(player) {
        onDispose { runCatching { player.release() } }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            val view = TextureView(ctx)
            // 视频是静音循环的装饰层，不接任何触摸，手势都留给封面舞台
            view.isClickable = false
            view.isFocusable = false
            player.setVideoTextureView(view)
            view.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                applyVideoCrop(v as TextureView, player.videoSize, t.scale, t.offsetX, t.offsetY)
            }
            player.addListener(object : Player.Listener {
                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    applyVideoCrop(view, videoSize, t.scale, t.offsetX, t.offsetY)
                }
            })
            view
        },
        update = { view ->
            applyVideoCrop(view, player.videoSize, t.scale, t.offsetX, t.offsetY)
        },
    )
}

/**
 * 把「正方形视窗里的裁剪参数」翻译成 TextureView 的变换矩阵。
 *
 * TextureView 默认把视频拉伸铺满自己，所以先按「短边铺满」算一个基准缩放
 * （center-crop），再乘用户手动放大的倍数，最后按归一化 offset 平移。
 */
private fun applyVideoCrop(
    view: TextureView,
    videoSize: VideoSize,
    scale: Float,
    offsetX: Float,
    offsetY: Float,
) {
    val vw = view.width.toFloat().takeIf { it > 0f } ?: return
    val vh = view.height.toFloat().takeIf { it > 0f } ?: return
    val w = videoSize.width.toFloat().takeIf { it > 0f } ?: return
    val h = videoSize.height.toFloat().takeIf { it > 0f } ?: return
    val k = max(vw / w, vh / h) * scale.coerceAtLeast(1f)
    val m = Matrix()
    m.setScale(k, k, w / 2f, h / 2f)
    m.postTranslate(
        (vw - w * k) / 2f + offsetX * vw,
        (vh - h * k) / 2f + offsetY * vh,
    )
    view.setTransform(m)
}
