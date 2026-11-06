package com.moemo.app.ui.settings

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BubbleChart
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moemo.app.AppContainer
import com.moemo.app.R
import com.moemo.app.data.repo.ColorMode
import com.moemo.app.data.repo.GridSettings
import com.moemo.app.data.repo.OverlaySettings
import com.moemo.app.data.repo.SaveSettings
import com.moemo.app.data.repo.ThemeVariant
import com.moemo.app.ui.components.MoemoTopAppBar
import com.moemo.app.ui.components.SettingsNavRow
import com.moemo.app.ui.components.SettingsRow
import com.moemo.app.ui.components.SettingsSection
import com.moemo.app.ui.detail.formatBytes
import com.moemo.app.ui.theme.LocalThemeController
import kotlinx.coroutines.launch

/**
 * 设置 — a hub, not a control panel.
 *
 * The screen used to carry every setting inline, which made it a page nobody could hold in their
 * head: twenty-odd rows of switches, sliders and colour swatches, with 颜色 and 每行图片数量 — the two
 * people actually come here to change — scrolled below seven rows about the floating ball. Long lists
 * of controls are also the shape that hides things: anything past the fold reads as "not a setting
 * this app has".
 *
 * So the groups that have more than a couple of rows behind them are now *entries*: one line each,
 * naming the group and the value it currently holds, opening a page that is allowed to be as long as
 * that group needs. 外观 and 悬浮球 are the two that moved, because they were the two that had grown
 * past the fold. 保存 stayed inline — it is short.
 *
 * Each entry's page is a *pushed* destination, so the top-level bar is hidden while it is open: see
 * `AppRoot`.
 */
@Composable
fun SettingsScreen(
    container: AppContainer,
    active: Boolean,
    onOpenAppearance: () -> Unit,
    onOpenFloatingBall: () -> Unit,
    onOpenStorage: () -> Unit,
    onOpenResources: () -> Unit,
    onOpenAbout: () -> Unit,
) {
    val theme = LocalThemeController.current
    val save by container.settings.save.collectAsStateWithLifecycle(initialValue = SaveSettings())
    val overlay by container.settings.overlay.collectAsStateWithLifecycle(initialValue = OverlaySettings())
    val grid by container.settings.grid.collectAsStateWithLifecycle(initialValue = GridSettings())
    val hideFromRecents by container.settings.hideFromRecents
        .collectAsStateWithLifecycle(initialValue = false)
    val categoryDynamicOrder by container.settings.categoryDynamicOrder
        .collectAsStateWithLifecycle(initialValue = false)
    // Measured when this tab becomes the one on screen, not once at composition: the pager keeps
    // every tab composed, so a number read on first launch would describe a library the user has
    // since imported into or deleted from.
    val storage = rememberStorageUsage(active)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            scope.launch { container.settings.setSaveTreeUri(uri.toString()) }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 24.dp),
    ) {
        MoemoTopAppBar(title = "设置")

        SettingsSection("个性化") {
            SettingsNavRow(
                title = "外观",
                subtitle = appearanceSummary(
                    dynamicColor = theme.settings.dynamicColor,
                    colorMode = theme.settings.colorMode,
                    columns = grid.columns,
                ),
                icon = Icons.Outlined.Palette,
                onClick = onOpenAppearance,
            )
            // Absent rather than disabled on a device that cannot show the ball: there is nothing to
            // configure there, and a greyed-out entry invites people to wonder what it means.
            if (container.overlay.isSupported()) {
                HorizontalDivider()
                SettingsNavRow(
                    title = "悬浮球",
                    subtitle = if (overlay.enabled && container.overlay.isRunning()) "已开启" else "未开启",
                    icon = Icons.Outlined.BubbleChart,
                    onClick = onOpenFloatingBall,
                )
            }
        }

        SettingsSection("分类") {
            SettingsRow(
                title = "分类动态顺序",
                subtitle = "按分类的使用频率自动排序；手动拖动顺序后自动关闭",
                action = {
                    Switch(
                        checked = categoryDynamicOrder,
                        onCheckedChange = { enabled ->
                            scope.launch { container.settings.setCategoryDynamicOrder(enabled) }
                        },
                    )
                },
            )
        }

        SettingsSection("保存") {
            SettingsRow(
                title = "保存目录",
                subtitle = save.treeUri?.let { "已选择文件夹" } ?: save.relativeDir,
                action = {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { folderPicker.launch(null) }) { Text("选择文件夹") }
                        if (save.treeUri != null) {
                            TextButton(
                                onClick = { scope.launch { container.settings.setSaveTreeUri(null) } },
                            ) { Text("恢复默认") }
                        }
                    }
                },
            )
            Text(
                text = "导入的 WebM / 动图 WebP 会自动转成 GIF（与原分辨率、原帧率，FFmpeg palettegen + Atkinson 抖动）。\n\n" +
                    "点按表情或「装填」→ 按悬浮窗顶部按钮选定的格式（GIF / PNG / JPEG / WEBP/M）" +
                    "存到「Load」子文件夹（每次先清掉上一次，只留最近一次）；" +
                    "「下载」→ 保留原格式，存到「save」子文件夹（持续累积）。Android 11 及以上无需额外权限。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        SettingsSection("隐私") {
            SettingsRow(
                title = "隐藏后台",
                subtitle = "开启后最近任务里不显示 moemo；桌面图标与正常启动不受影响",
                action = {
                    Switch(
                        checked = hideFromRecents,
                        onCheckedChange = { hidden ->
                            scope.launch { container.settings.setHideFromRecents(hidden) }
                        },
                    )
                },
            )
        }

        // The total is the reason this is one entry and not a section of rows: the breakdown is a
        // list, and list-shaped content lives one level down — the same move that took 外观 and
        // 悬浮球 off this screen. The entry still carries the number, because "how much is moemo
        // using" is a question the collapsed row should answer without being opened.
        SettingsSection("存储") {
            SettingsNavRow(
                title = STORAGE_TITLE,
                subtitle = storage?.let { "已用 " + formatBytes(it.total) } ?: "统计中…",
                icon = Icons.Outlined.Storage,
                onClick = onOpenStorage,
            )
        }

        // 资源 and 关于 are both reference screens that used to be tabs: they describe the app rather
        // than being somewhere work happens, so they hang off 设置 instead of taking a slot. Both keep
        // their own section because each is one row: a section per row is noise, and one section
        // titled after neither of them would say less than the row does.
        SettingsSection("资源") {
            SettingsNavRow(
                title = stringResource(R.string.nav_resources),
                subtitle = "文字识别模型与它占用的空间",
                icon = Icons.Outlined.Download,
                onClick = onOpenResources,
            )
        }

        SettingsSection("关于") {
            SettingsNavRow(
                title = stringResource(R.string.nav_about),
                subtitle = "版本、数据去向与开源说明",
                icon = Icons.Outlined.Info,
                onClick = onOpenAbout,
            )
        }

        Spacer(Modifier.height(24.dp))
    }

}

/**
 * What 设置's 外观 entry reports without being opened.
 *
 * The two things people open 外观 to change are its colour and its density, so the entry carries both
 * — a summary of the *current* value is what makes a collapsed group safe: collapsing 颜色 behind a
 * line that only said "外观" would hide the answer to "is it already dark?", which is the question
 * that sends people in there in the first place.
 *
 * The wallpaper palette wins the word when it is on, because it overrides the mode's own appearance
 * in practice: a device set to follow the wallpaper reads as 跟随壁纸 whatever 颜色模式 says.
 */
internal fun appearanceSummary(dynamicColor: Boolean, colorMode: ColorMode, columns: Int): String {
    val colour = if (dynamicColor) "跟随壁纸" else colorMode.label()
    return "$colour · 每行 $columns 张"
}

/** Internal rather than private because 外观's own page labels the same three modes. */
internal fun ColorMode.label(): String = when (this) {
    ColorMode.SYSTEM -> "系统"
    ColorMode.LIGHT -> "浅色"
    ColorMode.DARK -> "深色"
}

/** As [label]: the palette variants are chosen on 外观, not summarised on 设置. */
internal fun ThemeVariant.label(): String = when (this) {
    ThemeVariant.TONAL_SPOT -> "柔和"
    ThemeVariant.EXPRESSIVE -> "表现力"
    ThemeVariant.VIBRANT -> "鲜艳"
    ThemeVariant.MONOCHROME -> "单色"
}
