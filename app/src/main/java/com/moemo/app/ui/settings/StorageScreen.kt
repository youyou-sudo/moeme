package com.moemo.app.ui.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.moemo.app.media.StorageUsage
import com.moemo.app.media.measureStorageUsage
import com.moemo.app.ui.components.SettingsNavRow
import com.moemo.app.ui.components.SettingsRow
import com.moemo.app.ui.components.SettingsSection
import com.moemo.app.ui.detail.formatBytes

/**
 * 存储使用量 — what moemo's private storage is being spent on.
 *
 * The figures are read from disk rather than kept in a repository, because they are a snapshot of
 * what the system would report: a cached total would go on saying the old number after a sticker,
 * a cache entry or the OCR model had been deleted. [rememberStorageUsage] measures when the caller
 * becomes active, so 设置's entry and this page both show a number measured for the visit rather
 * than one from whenever the screen was first composed.
 *
 * Almost nothing here is a control. The two things a person might want back — the model and the
 * fill cache — already have their own switches (`资源` 的删除, and the cache's own size bound), and
 * duplicating them here would make this page a second way to do the same thing. The one action is
 * 优化图片 at the bottom: the breakdown answers "on what", and that page is where bytes can
 * actually be reclaimed, which is why the entry belongs here and not beside 设置's other entries.
 */
@Composable
fun StorageScreen(onBack: () -> Unit, onOpenImageOptimization: () -> Unit) {
    val usage = rememberStorageUsage()

    SettingsSubPage(title = STORAGE_TITLE, onBack = onBack) {
        val measured = usage
        SettingsSection("占用") {
            if (measured == null) {
                // The walk is quick and off the main thread; this is the frame or two before it
                // answers, and saying nothing would read as a screen that failed to load.
                SettingsRow("统计中…")
            } else {
                StorageSizeRow(title = "总占用", bytes = measured.total, emphasised = true)
                HorizontalDivider()
                measured.parts.forEachIndexed { index, part ->
                    if (index > 0) HorizontalDivider()
                    StorageSizeRow(title = part.label, bytes = part.bytes)
                }
            }
        }

        Spacer(Modifier.height(16.dp))
        Text(
            text = "只统计 moemo 自己存放的数据，不含安装包；导出到相册的文件不在这里。\n\n" +
                "缓存主要是装填格式转换的中间文件，超过 64 MB 会自动清理最旧的；" +
                "文字识别模型可以在「资源」里删除。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp),
        )

        Spacer(Modifier.height(8.dp))
        SettingsSection("整理") {
            SettingsNavRow(
                title = "优化图片",
                subtitle = "按类型和大小筛选，压缩后可对比画质再替换原文件",
                icon = Icons.Outlined.AutoFixHigh,
                onClick = onOpenImageOptimization,
            )
        }
    }
}

/** One "name — size" row; the total takes the leading colour so it reads as the summary. */
@Composable
private fun StorageSizeRow(title: String, bytes: Long, emphasised: Boolean = false) {
    SettingsRow(
        title = title,
        action = {
            Text(
                text = formatBytes(bytes),
                style = MaterialTheme.typography.labelLarge,
                color = if (emphasised) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        },
    )
}

/**
 * The measured usage as Compose state, re-measured whenever [active] turns from false to true.
 *
 * 设置 is one page of the tab pager and stays composed for the whole session, so a single
 * `produceState(Unit)` would show the total from the app's first launch forever. The screen is only
 * visible while its tab is the one on screen, which makes that callback the right moment to look at
 * the disk again — and using the same call from this page means the entry and the breakdown are
 * measured the same way.
 *
 * `active` is the producer's key, so it restarts when the tab becomes visible; measuring on every
 * recomposition instead would walk the disk for each unrelated change on the page.
 */
@Composable
internal fun rememberStorageUsage(active: Boolean = true): StorageUsage? {
    val context = LocalContext.current
    val usage by produceState<StorageUsage?>(null, active) {
        if (active) value = measureStorageUsage(context)
    }
    return usage
}

/** Named here so 设置's entry and the page title cannot drift apart. */
internal const val STORAGE_TITLE = "存储使用量"
