package com.am.music.ui.player

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.am.music.data.cover.CoverOverrideStore
import com.am.music.data.cover.CoverTransform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 封面裁剪（0.7.44）。
 *
 * 视窗是正方形，和播放页原封面（260dp / 1:1）同比例——用户无论放多大、拖到哪，
 * 裁出来的那一块贴回播放页都正好铺满，不会出现「裁的时候是方图、播放页被拉成扁的」。
 *
 * 交互：单指拖动移位、双指缩放；缩放范围 1x–4x，位移自动夹在「图不能露出黑边」的范围内。
 */
@Composable
internal fun CoverCropDialog(
    filePath: String,
    isVideo: Boolean,
    initial: CoverTransform,
    onDismiss: () -> Unit,
    onConfirm: (CoverTransform) -> Unit,
) {
    val context = LocalContext.current
    val store = remember { CoverOverrideStore(context) }
    var scale by remember { mutableFloatStateOf(initial.scale.coerceAtLeast(1f)) }
    var offsetX by remember { mutableFloatStateOf(initial.offsetX) }
    var offsetY by remember { mutableFloatStateOf(initial.offsetY) }

    val frame by produceState<Bitmap?>(initialValue = null, filePath) {
        value = if (isVideo) {
            withContext(Dispatchers.IO) { store.videoFrame(filePath) }
        } else {
            null
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xF00B0B0F))
                .padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(48.dp))
            Text(
                text = if (isVideo) "裁剪视频封面" else "裁剪封面",
                style = MaterialTheme.typography.titleLarge,
                color = Color.White,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "比例与原封面一致（1:1）· 拖动移位、双指缩放",
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.6f),
            )
            Spacer(Modifier.height(20.dp))

            BoxWithConstraints(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                val boxSize = minOf(maxWidth, 360.dp)
                val boxPx = with(LocalDensity.current) { boxSize.toPx() }
                Box(
                    modifier = Modifier
                        .size(boxSize)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black)
                        .pointerInput(Unit) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                scale = (scale * zoom).coerceIn(1f, 4f)
                                offsetX += pan.x / boxPx
                                offsetY += pan.y / boxPx
                                val maxShift = (scale - 1f) / 2f
                                offsetX = offsetX.coerceIn(-maxShift, maxShift)
                                offsetY = offsetY.coerceIn(-maxShift, maxShift)
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    val preview = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offsetX * boxPx
                            translationY = offsetY * boxPx
                        }
                    if (isVideo) {
                        val bmp = frame
                        if (bmp != null) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = preview,
                            )
                        }
                    } else {
                        AsyncImage(
                            model = File(filePath),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = preview,
                        )
                    }
                    // 安全框：中间那一块就是最终封面，四周压暗一点提示「框外会被裁掉」
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Transparent),
                    )
                }
            }

            Spacer(Modifier.height(24.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onDismiss) {
                    Text("取消", color = Color.White.copy(alpha = 0.75f))
                }
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = {
                    onConfirm(
                        CoverTransform(
                            scale = scale,
                            offsetX = offsetX,
                            offsetY = offsetY,
                        ),
                    )
                }) {
                    Text("完成", color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}
