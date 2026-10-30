package com.moemo.app.ui.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.moemo.app.data.db.StickerEntity
import com.moemo.app.media.ImageStore
import com.moemo.app.ui.components.DETAIL_DECODE_MAX
import com.moemo.app.ui.components.StickerImage
import java.util.Locale

/**
 * Everything the app knows about one sticker: the artwork, the text the user gave it, the numbers
 * read off the file at import, and whether OCR has recognised text in it yet.
 *
 * Offered for a single sticker only. Over a selection these same fields would have to be summed or
 * counted, which is a different question and belongs on a different screen.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun StickerDetailSheet(
    sticker: StickerEntity,
    imageStore: ImageStore,
    categoryName: String?,
    onToggleFavorite: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Preview(sticker = sticker, imageStore = imageStore)
            Header(sticker = sticker, onToggleFavorite = onToggleFavorite)
            if (sticker.tags.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    sticker.tags.forEach { tag ->
                        AssistChip(onClick = {}, enabled = false, label = { Text(tag) })
                    }
                }
            }
            DetailSection("文件") {
                DetailRow("原文件名", sticker.originalFilename)
                DetailRow("格式", "${sticker.mimeType} · .${sticker.fileExt}")
                DetailRow("大小", formatBytes(sticker.fileSize))
                DetailRow("尺寸", dimensions(sticker))
                DetailRow("动画", animation(sticker))
                DetailRow("SHA-256", sticker.sha256?.uppercase() ?: UNSET)
            }
            DetailSection("位置") {
                DetailRow("分类", categoryName ?: "未分类")
                DetailRow("存储", sticker.storageKey ?: UNSET)
                DetailRow("来源", sticker.source.ifBlank { UNSET })
                DetailRow("添加时间", formatTimestamp(sticker.createdAt))
                DetailRow("更新时间", formatTimestamp(sticker.updatedAt))
            }
            DetailSection("使用") {
                DetailRow("装填次数", sticker.useCount.toString())
                DetailRow("最近使用", formatTimestamp(sticker.lastUsedAt))
            }
            DetailSection("索引") {
                DetailRow("OCR", ocrStatus(sticker))
            }
        }
    }
}

/** The artwork, square so a tall sticker letterboxes instead of pushing the fields off screen. */
@Composable
private fun Preview(sticker: StickerEntity, imageStore: ImageStore) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1.6f)
            .clip(RoundedCornerShape(16.dp)),
    ) {
        Box(contentAlignment = Alignment.Center) {
            StickerImage(
                sticker = sticker,
                imageStore = imageStore,
                // Play the animation here: this is the one place the user is looking at a single
                // sticker on purpose, so a GIF should move rather than sit on its poster.
                animate = true,
                contentDescription = sticker.title,
                contentScale = ContentScale.Fit,
                // The poster is 256px; this is the one screen that draws a single sticker large.
                decodeMax = DETAIL_DECODE_MAX,
                preferOriginal = true,
                modifier = Modifier.fillMaxWidth().aspectRatio(1f),
            )
        }
    }
}

@Composable
private fun Header(sticker: StickerEntity, onToggleFavorite: () -> Unit) {
    Row(verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f)) {
            Text(
                text = sticker.title.ifBlank { UNSET },
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = sticker.id,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = onToggleFavorite) {
            Icon(
                imageVector = if (sticker.isFavorite) Icons.Filled.Star else Icons.Outlined.StarBorder,
                contentDescription = if (sticker.isFavorite) "取消收藏" else "收藏",
                tint = if (sticker.isFavorite) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
    }
}

@Composable
private fun DetailSection(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(bottom = 4.dp),
        )
        content()
    }
}

/**
 * A label/value row. The value monospaces and wraps, so a hash, a storage key and an OCR line all
 * stay readable in the same column.
 */
@Composable
private fun DetailRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(80.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.weight(1f),
        )
    }
}

internal fun dimensions(sticker: StickerEntity): String {
    val width = sticker.width ?: return UNSET
    val height = sticker.height ?: return UNSET
    val megapixels = width.toLong() * height / 1_000_000.0
    return "$width × $height（${String.format(Locale.getDefault(), "%.2f", megapixels)} MP）"
}

internal fun animation(sticker: StickerEntity): String {
    if (!sticker.isAnimated) return "静态图片"
    val parts = buildList {
        sticker.frameCount?.let { add("$it 帧") }
        sticker.durationMs?.let { add("$it ms") }
        // Neither count is known: the import pass could not read them, which is worth saying
        // instead of rendering a bare "是".
        if (isEmpty()) add("是")
    }
    return parts.joinToString(" · ")
}

internal fun ocrStatus(sticker: StickerEntity): String {
    val text = sticker.ocrText
    return if (text.isNullOrBlank()) "未识别" else "已识别：$text"
}

