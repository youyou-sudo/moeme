package com.moemo.app.ui.resources

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moemo.app.AppContainer
import com.moemo.app.R
import com.moemo.app.media.ocr.OcrModelStore
import com.moemo.app.ui.components.SettingsRow
import com.moemo.app.ui.components.SettingsSection
import com.moemo.app.ui.settings.SettingsSubPage
import java.util.Locale

/**
 * 资源 — what the app has downloaded onto this phone.
 *
 * The model is the only sizeable thing the app can hold, and it arrives on its own schedule rather
 * than at install time, so it needs somewhere to be *seen*: whether it is here, how much space it
 * takes, and a way to fetch or drop it. The row is deliberately plain — a name, its status, and the
 * size underneath once there is a size to report — because this screen answers "is my search going to
 * find text in pictures", not "manage my device".
 *
 * It hangs off 设置 for the same reason 关于 does: it is reference material reached from somewhere,
 * not a place the user works in.
 */
@Composable
fun ResourcesScreen(
    container: AppContainer,
    onBack: () -> Unit,
) {
    val state by container.ocrModels.state.collectAsStateWithLifecycle()

    // The shared sub-page frame, so this screen and 外观 / 悬浮球 get the same title bar and the
    // same back arrow rather than three hand-rolled ones that can drift.
    SettingsSubPage(title = stringResource(R.string.nav_resources), onBack = onBack) {
        SettingsSection("模型") {
            SettingsRow(
                title = MODEL_TITLE,
                subtitle = modelSubtitle(state),
                action = {
                    Text(
                        text = modelStatusLabel(state.phase),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
            )

            if (state.phase == OcrModelStore.Phase.DOWNLOADING) {
                HorizontalDivider()
                DownloadProgress(state)
            }

            HorizontalDivider()
            ModelActions(
                phase = state.phase,
                onDownload = container::downloadOcrModels,
                onCancel = container.ocrModels::cancelDownload,
                onDelete = container::deleteOcrModels,
            )
        }

        SettingsSection("说明") {
            SettingsRow("来源", subtitle = "PaddleOCR PP-OCRv5 官方模型（检测、识别与字符表）")
            HorizontalDivider()
            SettingsRow("存放位置", subtitle = "应用私有目录，只在这台手机上，不会上传")
            HorizontalDivider()
            SettingsRow("删除之后", subtitle = "下次识别图片时会重新下载")
        }

        Spacer(Modifier.height(16.dp))
        Text(
            text = "识别全程在这台手机上完成，模型与结果都不会上传。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
    }
}

/** The model row's supporting line: what is known right now, and nothing more. */
@Composable
private fun modelSubtitle(state: OcrModelStore.ModelState): String? = when (state.phase) {
    // Size under the name is the whole point of the row once it is downloaded: 20 MB of storage the
    // user did not consciously spend, and may want back.
    OcrModelStore.Phase.READY -> {
        formatModelSize(state.bytes)
    }

    OcrModelStore.Phase.DOWNLOADING -> {
        val percent = state.percent
        if (percent != null) "下载中 $percent%" else "下载中…"
    }

    OcrModelStore.Phase.FAILED -> {
        state.error
    }

    // Nothing is on disk, so there is no size to report and no error to explain.
    OcrModelStore.Phase.MISSING -> null
}

/** 已下载 / 下载中 / 未下载 — the three states the row can be in. */
internal fun modelStatusLabel(phase: OcrModelStore.Phase): String = when (phase) {
    OcrModelStore.Phase.READY -> "已下载"
    OcrModelStore.Phase.DOWNLOADING -> "下载中"
    OcrModelStore.Phase.MISSING, OcrModelStore.Phase.FAILED -> "未下载"
}

/**
 * Bytes as the size a person would recognise, in binary units.
 *
 * MB rather than MiB because that is what every file manager and download notification on a phone
 * says, and matching them is worth more than the distinction being technically correct. One decimal is
 * enough to tell 4.8 MB of detector from 16.5 MB of recogniser without implying a precision that a
 * compressed model does not have.
 */
internal fun formatModelSize(bytes: Long): String = when {
    bytes >= MEGABYTE -> String.format(Locale.CHINA, "%.1f MB", bytes.toDouble() / MEGABYTE)
    bytes >= KILOBYTE -> String.format(Locale.CHINA, "%.0f KB", bytes.toDouble() / KILOBYTE)
    else -> "$bytes B"
}

/** The transfer in flight: a bar, and the numbers behind it in words. */
@Composable
private fun DownloadProgress(state: OcrModelStore.ModelState) {
    val fraction = state.percent?.div(100f)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // A determinate bar only while the total is known; with no Content-Length there is nothing
        // honest to be determinate about, so this falls back to the indeterminate one.
        if (fraction != null) {
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        Text(
            text = formatModelSize(state.received) + " / " + formatModelSize(state.total),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** One action, matched to the state: fetch it, stop fetching it, or give the space back. */
@Composable
private fun ModelActions(
    phase: OcrModelStore.Phase,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when (phase) {
            OcrModelStore.Phase.DOWNLOADING -> TextButton(onClick = onCancel) { Text("取消下载") }

            OcrModelStore.Phase.READY -> TextButton(onClick = onDelete) { Text("删除模型") }

            OcrModelStore.Phase.MISSING, OcrModelStore.Phase.FAILED ->
                Button(onClick = onDownload) { Text("下载模型") }
        }
    }
}

/** What this app has exactly one of. Named here so the row and its tests agree on it. */
internal const val MODEL_TITLE = "文字识别模型"

private const val KILOBYTE = 1024.0
private const val MEGABYTE = 1024.0 * 1024.0
