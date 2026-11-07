package com.moemo.app.ui.optimization

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import com.moemo.app.media.OptimizationQuality

/**
 * 优化质量 — the one sheet a single image and a whole selection share.
 *
 * It grants nothing by itself: picking a row only says how hard to compress, and the result lands
 * in 优化列表 as pending. That is why the sheet says so — 「原文件会保留到保存」 is the fact that
 * makes this safe to try, and a user who does not know it may not dare pick a lower quality.
 *
 * [enabled] is false while a job is already running. Both entry points — 优化 in the detail sheet
 * and the batch bar's 优化 — check the job state before opening, but the sheet receiving a tap is
 * the later of the two moments, so it guards its own rows rather than trusting the caller.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OptimizationQualitySheet(
    enabled: Boolean,
    onPick: (OptimizationQuality) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(bottom = 24.dp)) {
            Text(
                text = "优化质量",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            Text(
                text = "动图输出 GIF，静态图输出 WebP；原文件会保留到你保存优化。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp),
            )
            OptimizationQuality.entries.forEach { quality ->
                ListItem(
                    headlineContent = { Text(quality.label) },
                    supportingContent = { Text(quality.description) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .alpha(if (enabled) 1f else 0.5f)
                        .clickable(enabled = enabled) { onPick(quality) },
                )
            }
        }
    }
}
