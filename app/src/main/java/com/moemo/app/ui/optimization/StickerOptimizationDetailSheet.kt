package com.moemo.app.ui.optimization

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.moemo.app.data.db.OptimizationEntity
import com.moemo.app.data.db.StickerEntity
import com.moemo.app.media.ImageStore
import com.moemo.app.media.OptimizationQuality
import com.moemo.app.ui.components.DETAIL_DECODE_MAX
import com.moemo.app.ui.components.StickerImage
import com.moemo.app.ui.detail.dimensions
import com.moemo.app.ui.detail.formatBytes
import com.moemo.app.ui.detail.formatTimestamp
import com.moemo.app.ui.theme.LocalReduceMotion

/**
 * One sticker's page inside the optimizer: what it is now, what has been tried on it, and the one
 * button that starts another attempt.
 *
 * It is opened by a tap rather than a long press because it is a *reading* surface first — the
 * format, the dimensions and the compression history are what decide whether a 4 MB PNG is worth
 * touching — and 优化 is the only action on it. The history is live rather than a snapshot so a
 * result saved from the comparison dialog reads as 已保存 here without the sheet being reopened.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun StickerOptimizationDetailSheet(
    sticker: StickerEntity,
    imageStore: ImageStore,
    history: List<OptimizationEntity>,
    /** False while a job is already running; another attempt shares the one progress bar. */
    canOptimize: Boolean,
    onOptimize: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Preview(sticker = sticker, imageStore = imageStore)
            Header(sticker = sticker)
            DetailSection("文件") {
                DetailRow("格式", "${sticker.mimeType} · .${sticker.fileExt}")
                DetailRow("大小", formatBytes(sticker.fileSize))
                DetailRow("尺寸", dimensions(sticker))
                DetailRow("添加时间", formatTimestamp(sticker.createdAt))
            }
            DetailSection("压缩记录") {
                if (history.isEmpty()) {
                    Text(
                        text = "还没有压缩记录。优化后可以在这里对比大小和参数。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    history.forEach { record -> CompressionRecord(record) }
                }
            }
            Button(
                onClick = onOptimize,
                enabled = canOptimize,
                modifier = Modifier.fillMaxWidth(),
            ) {
                // Any record means the original was already replaced, or a result is waiting to
                // replace it; either way this is not the first attempt.
                Text(if (history.isEmpty()) "优化" else "重新优化")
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
        val animate = !LocalReduceMotion.current
        Box(contentAlignment = Alignment.Center) {
            StickerImage(
                sticker = sticker,
                imageStore = imageStore,
                // This is the one place the user is looking at one sticker on purpose, so a GIF
                // should move rather than sit on its poster — unless the system asked for less
                // motion, which wins even here.
                animate = animate,
                contentDescription = sticker.title.ifBlank { "图片" },
                contentScale = ContentScale.Fit,
                // The poster is 256px; this sheet draws a single sticker large.
                decodeMax = DETAIL_DECODE_MAX,
                preferOriginal = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f),
            )
        }
    }
}

@Composable
private fun Header(sticker: StickerEntity) {
    Column {
        Text(
            text = sticker.title.ifBlank { sticker.originalFilename },
            style = MaterialTheme.typography.headlineSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = sticker.originalFilename,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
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

/** A label/value row; the value monospaces and wraps so a long path or a params line stays legible. */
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
            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * One compression history row: what quality, whether it has been kept, the two sizes, when it
 * happened, and the exact parameters the encoder used.
 *
 * Both sizes stay on the row even after saving, where the optimized file is gone: the bytes are
 * the record's point, and a saved row that showed only "已保存" would answer "did this help?" with
 * nothing.
 */
@Composable
private fun CompressionRecord(record: OptimizationEntity) {
    val pending = record.status == OptimizationEntity.STATUS_PENDING
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = OptimizationQuality.fromName(record.quality).label,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = if (pending) "待保存" else "已保存",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (pending) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            Text(
                text = "${formatBytes(record.originalBytes)} ⇒ ${formatBytes(record.optimizedBytes)}",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = formatTimestamp(record.createdAt),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (record.params.isNotBlank()) {
                Text(
                    text = record.params,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
