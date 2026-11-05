package com.moemo.app.ui.about

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.moemo.app.R
import com.moemo.app.ui.components.MoemoTopAppBar
import com.moemo.app.ui.components.SettingsRow
import com.moemo.app.ui.components.SettingsSection

/**
 * 关于 — the reference screen the bottom bar no longer spends a tab on.
 *
 * It answers the questions the app's promise raises: where the stickers live, what leaves the
 * device, which engine reads the text, and which pieces of the build are someone else's work.
 * Read-only, so every row is a plain label and supporting line.
 */
@Composable
fun AboutScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val version = remember(context) { installedVersionName(context) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 24.dp),
    ) {
        MoemoTopAppBar(
            title = stringResource(R.string.nav_about),
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                }
            },
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("moemo", style = MaterialTheme.typography.headlineSmall)
            Text(
                text = "本地表情包管理器",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "版本 $version",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SettingsSection("数据") {
            SettingsRow("表情存放位置", subtitle = "只存在这台手机上，不上传")
            HorizontalDivider()
            SettingsRow("搜索与识别", subtitle = "标题、标签和图片文字都在本机匹配")
        }

        SettingsSection("识别引擎") {
            SettingsRow(
                title = "PaddleOCR PP-OCRv5",
                subtitle = "ONNX Runtime 本机推理，结果只写入本地数据库",
            )
        }

        SettingsSection("开源组件") {
            SettingsRow("libwebp", subtitle = "GIF 转为动画 WebP（JNI）")
            HorizontalDivider()
            SettingsRow("FFmpegKitNext · FFmpeg", subtitle = "WebM / 动图 转 GIF（LGPL 3.0）")
            HorizontalDivider()
            SettingsRow(
                "gifsicle 1.94",
                subtitle = "GIF 二次优化 -O2 --lossy=60（GPL-2.0，源码 github.com/kohler/gifsicle）",
            )
            HorizontalDivider()
            SettingsRow("Coil", subtitle = "图片解码与内存缓存")
            HorizontalDivider()
            SettingsRow("Material 3 · Jetpack Compose", subtitle = "界面与主题")
        }

        Spacer(Modifier.height(16.dp))
        Text(
            text = "moemo · 本地识别 · 完全离线",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
    }
}

/** The installed version, or a dash when the package manager cannot answer. */
private fun installedVersionName(context: Context): String = runCatching {
    val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0L))
    } else {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(context.packageName, 0)
    }
    info.versionName
}.getOrNull() ?: "—"
