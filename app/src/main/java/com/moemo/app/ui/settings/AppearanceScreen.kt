package com.moemo.app.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.FormatSize
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Monitor
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moemo.app.AppContainer
import com.moemo.app.data.repo.BottomBarStyle
import com.moemo.app.data.repo.ColorMode
import com.moemo.app.data.repo.DarkSurface
import com.moemo.app.data.repo.GridSettings
import com.moemo.app.data.repo.SEED_PRESETS
import com.moemo.app.data.repo.TabTransition
import com.moemo.app.data.repo.TextScale
import com.moemo.app.data.repo.TextScaleMode
import com.moemo.app.data.repo.ThemeVariant
import com.moemo.app.ui.components.PredictiveBackAlertDialog
import com.moemo.app.ui.theme.LocalThemeController
import com.moemo.app.ui.theme.supportsDynamicColor
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * 主题 — what the app looks like, all of it on one page.
 *
 * The page used to be a 设置 section of label-and-control rows: a segmented button for the colour
 * mode, a switch for the wallpaper palette, a row of flat discs for the seeds, and two sliders
 * below the fold. It was a list of words about appearance, which is the one subject where a list of
 * words is the least useful possible presentation — 纯黑 versus 标准 is invisible in a sentence and
 * enormous on a phone, and 悬浮 versus 固定 is not a preference at all until you have seen both bars.
 *
 * So every choice here is a *drawing* of the choice, and the label is only its name. See
 * AppearanceComponents for the vocabulary and AppearancePreviews for what each card renders.
 *
 * The live miniature at the top closes the loop: each card previews one setting, and the miniature
 * previews all of them at once, which is the thing a page of swatches cannot show.
 *
 * Two things here are load-bearing rather than decorative. 主题色彩's two sources are exclusive — a
 * wallpaper palette overrides the seed, so choosing a seed turns 壁纸取色 off (see
 * SettingsRepository.setSeed) rather than leaving two controls fighting over one palette. And
 * 纯黑模式 is inert in light mode by construction, which is why the page says so instead of leaving
 * the person to wonder why nothing happened.
 */
@Composable
fun AppearanceScreen(
    container: AppContainer,
    // 字体 is a third level rather than a fourth section here: a font cannot be judged from a 46dp
    // thumbnail, and the page showing it has to be as tall as a line of sample text.
    onOpenFont: () -> Unit,
    onBack: () -> Unit,
) {
    val theme = LocalThemeController.current
    val settings = theme.settings
    val grid by container.settings.grid.collectAsStateWithLifecycle(initialValue = GridSettings())
    val scope = rememberCoroutineScope()
    var pickingColour by remember { mutableStateOf(false) }
    var confirmingReset by remember { mutableStateOf(false) }
    val presetSeeds = remember { SEED_PRESETS.map { it.seed } }
    val swatchSeeds = remember(settings.customSeeds) { presetSeeds + settings.customSeeds }

    SettingsSubPage(
        title = "主题",
        onBack = onBack,
        actions = {
            TextButton(onClick = { confirmingReset = true }) {
                Text("恢复默认")
            }
        },
    ) {
        // The result of everything below, live.
        Box(
            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            LiveThemePreview(
                bottomBarStyle = settings.bottomBarStyle,
                modifier = Modifier.width(150.dp).aspectRatio(0.58f),
            )
        }

        ThemeSection(icon = Icons.Outlined.LightMode, title = "主题模式") {
            OptionRow {
                ColorMode.entries.forEach { mode ->
                    OptionCard(
                        label = mode.label(),
                        selected = settings.colorMode == mode,
                        onClick = { theme.setColorMode(mode) },
                    ) {
                        ThemeModePreview(mode = mode)
                    }
                }
            }
        }

        ThemeSection(icon = Icons.Outlined.Monitor, title = "纯黑模式") {
            OptionRow {
                DarkSurface.entries.forEach { surface ->
                    OptionCard(
                        label = surface.label(),
                        selected = settings.darkSurface == surface,
                        onClick = { theme.setDarkSurface(surface) },
                    ) {
                        DarkSurfacePreview(pureBlack = surface == DarkSurface.PURE_BLACK)
                    }
                }
            }
            // Said here rather than left to be discovered: both cards show a dark screen, but the
            // choice does nothing until the app is actually in dark mode.
            if (!theme.dark) Caption("仅在深色模式下生效")
        }

        ThemeSection(
            icon = Icons.Outlined.Palette,
            title = "主题色彩",
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // The wallpaper palette and the seed are two answers to one question, so this is
                    // a toggle rather than a switch on a row of its own: tapping a swatch below turns
                    // it off, and turning it on makes the swatches a preview of a colour nothing is
                    // using.
                    FilterChip(
                        selected = settings.dynamicColor,
                        onClick = { theme.setDynamicColor(!settings.dynamicColor) },
                        enabled = supportsDynamicColor,
                        label = { Text(if (supportsDynamicColor) "壁纸取色" else "需 12+") },
                        leadingIcon = {
                            Icon(
                                Icons.Outlined.Wallpaper,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                    )
                    IconButton(onClick = { theme.setSeed(randomSeed()) }) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "随机主题色")
                    }
                }
            },
        ) {
            ColourSwatchGrid(
                seeds = swatchSeeds,
                variant = settings.variant,
                selected = settings.seed,
                onSelect = { theme.setSeed(it) },
                onAdd = { pickingColour = true },
            )
            if (settings.dynamicColor) {
                Caption("正在使用系统壁纸配色；点选色块可切回主题色")
            }
        }

        ThemeSection(icon = Icons.Outlined.Palette, title = "配色风格") {
            OptionRow {
                ThemeVariant.entries.forEach { variant ->
                    OptionCard(
                        label = variant.label(),
                        selected = settings.variant == variant,
                        onClick = { theme.setVariant(variant) },
                    ) {
                        VariantPreview(seed = settings.seed, variant = variant)
                    }
                }
            }
        }

        ThemeSection(icon = Icons.Outlined.Layers, title = "底栏") {
            OptionRow {
                BottomBarStyle.entries.forEach { style ->
                    OptionCard(
                        label = style.label(),
                        selected = settings.bottomBarStyle == style,
                        onClick = { theme.setBottomBarStyle(style) },
                    ) {
                        BottomBarPreview(floating = style == BottomBarStyle.FLOATING)
                    }
                }
            }
        }

        ThemeSection(icon = Icons.Outlined.SwapHoriz, title = "选项卡动效") {
            OptionRow {
                TabTransition.entries.forEach { transition ->
                    OptionCard(
                        label = transition.label(),
                        selected = settings.tabTransition == transition,
                        onClick = { theme.setTabTransition(transition) },
                    ) {
                        TabTransitionPreview(fade = transition == TabTransition.FADE)
                    }
                }
            }
        }

        ThemeSection(icon = Icons.Outlined.TextFields, title = "字体") {
            FontNavRow(current = settings.font.label, onClick = onOpenFont)
        }

        ThemeSection(icon = Icons.Outlined.FormatSize, title = "文本缩放") {
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            ) {
                TextScaleMode.entries.forEachIndexed { index, mode ->
                    SegmentedButton(
                        selected = settings.textScaleMode == mode,
                        onClick = { theme.setTextScaleMode(mode) },
                        shape = SegmentedButtonDefaults.itemShape(index, TextScaleMode.entries.size),
                    ) {
                        Text(if (mode == TextScaleMode.SYSTEM) "跟随系统" else "自定义")
                    }
                }
            }
            // Only while it is the thing in charge. Under SYSTEM the platform's own accessibility
            // setting is the answer, and a slider beside it that visibly does nothing is worse than
            // no slider — so the control only appears once it can change something.
            if (settings.textScaleMode == TextScaleMode.CUSTOM) {
                TextScaleCard(
                    factor = settings.textScale,
                    onChange = { factor -> scope.launch { container.settings.setTextScale(factor) } },
                )
            }
        }

        // Not in the reference design, and deliberately kept: 每行图片数量 is the other thing people
        // open 外观 to change, and dropping a working setting because a mock-up had no room for it
        // would be an odd way to honour the mock-up.
        ThemeSection(icon = Icons.Outlined.GridView, title = "布局") {
            // The drag is answered locally; the write happens once, when the finger lifts. Writing
            // per step would put a DataStore round-trip between the finger and the layout on every
            // step — the same rule PinchColumns follows for the same setting.
            var pendingColumns by remember { mutableFloatStateOf(grid.columns.toFloat()) }
            LaunchedEffect(grid.columns) { pendingColumns = grid.columns.toFloat() }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("每行图片数量", style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.weight(1f))
                Text(
                    text = "${pendingColumns.roundToInt()} 张",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // 3..9 每一档都可选，所以滑杆的范围就是列数本身；steps 是两端之间的档位数，
            // 7 个可选值对应 5 个中间档，落在整数上。悬浮窗是另一套列数（2..9），在窗口里捏合。
            Slider(
                value = pendingColumns,
                onValueChange = { pendingColumns = it },
                onValueChangeFinished = {
                    val columns = pendingColumns.roundToInt()
                        .coerceIn(GridSettings.MIN_COLUMNS, GridSettings.MAX_COLUMNS)
                    scope.launch { container.settings.setGridColumns(columns) }
                },
                valueRange = GridSettings.MIN_COLUMNS.toFloat()..GridSettings.MAX_COLUMNS.toFloat(),
                steps = (GridSettings.MAX_COLUMNS - GridSettings.MIN_COLUMNS - 1).coerceAtLeast(0),
                modifier = Modifier
                    .padding(horizontal = 20.dp)
                    .semantics {
                        contentDescription = "每行图片数量"
                        stateDescription = "${pendingColumns.roundToInt()} 张"
                    },
            )
        }

        Spacer(Modifier.size(24.dp))
    }

    if (confirmingReset) {
        PredictiveBackAlertDialog(
            onDismissRequest = { confirmingReset = false },
            title = { Text("恢复默认设置？") },
            text = {
                Text("主题模式、配色、底栏、动效、字体、文本缩放和每行图片数量将恢复为默认值。")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmingReset = false
                        scope.launch { container.settings.resetAppearanceSettings() }
                    },
                ) {
                    Text("恢复默认")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmingReset = false }) {
                    Text("取消")
                }
            },
        )
    }

    if (pickingColour) {
        ColourPickerDialog(
            initial = Color(settings.seed.toInt()),
            onConfirm = { color ->
                pickingColour = false
                // Two writes: the colour joins the row *and* becomes the current one. Choosing it
                // is the reason anyone mixed it, and a swatch added but not selected would leave
                // the palette looking one step short of what was asked for.
                val seed = color.toSeed()
                scope.launch { container.settings.addCustomSeed(seed) }
                theme.setSeed(seed)
            },
            onDismiss = { pickingColour = false },
        )
    }
}

/**
 * A one-line note under a section: the case where a setting that looks live is not.
 *
 * Tinted with the primary rather than the muted outline colour, because these lines are not
 * supporting text — they are the answer to why nothing happened, and they should read as firmly as
 * the controls they qualify.
 */
@Composable
private fun Caption(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 4.dp),
    )
}

/**
 * 字体's row: the current face, and somewhere to go to change it.
 *
 * The glyph is a literal Aa rather than an icon, so the row shows the consequence of the setting and
 * not only its name.
 */
@Composable
private fun FontNavRow(current: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .semantics { role = Role.Button }
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Aa",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.width(16.dp))
            Text(
                text = current,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            Icon(
                // Auto-mirrored so it points the right way in an RTL locale too.
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 文本缩放's custom control: the size in words, a real sample of it, and the slider.
 *
 * The percentage sits next to the sample rather than being left to the slider's position, because a
 * slider alone says somewhere on this track and the question being asked is how much bigger.
 *
 * The sample is rendered at the size the app would use, so it is an honest preview: a factor that
 * reflows the real screens reflows this too.
 */
@Composable
private fun TextScaleCard(factor: Float, onChange: (Float) -> Unit, modifier: Modifier = Modifier) {
    // The sample follows the finger; the rest of the app follows on release. Changing
    // LocalDensity.fontScale per frame re-measures the whole tree, and the slider is the one control
    // where that would be felt rather than seen.
    var local by remember { mutableFloatStateOf(factor) }
    LaunchedEffect(factor) { local = factor }
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Aa",
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontSize = MaterialTheme.typography.headlineMedium.fontSize * local,
                    ),
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "${TextScale.percent(local)}%",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Slider(
                value = local,
                onValueChange = { local = it },
                onValueChangeFinished = { onChange(TextScale.snap(local)) },
                valueRange = TextScale.MIN_FACTOR..TextScale.MAX_FACTOR,
                steps = TextScale.STEPS,
                modifier = Modifier.semantics {
                    contentDescription = "文本缩放"
                    stateDescription = "${TextScale.percent(local)}%"
                },
            )
        }
    }
}

/**
 * A seed the user has not chosen yet: a random hue inside a range that stays usable.
 *
 * Fully random RGB is unusable here — it lands on near-black and near-white often enough that half
 * the presses would produce a palette the M3 builder has nothing to work with. Holding saturation
 * and value in a middle band keeps every draw a colour someone would have picked, while the hue is
 * left completely free, which is the part that makes it feel random.
 */
private fun randomSeed(): Long {
    val hue = Random.nextFloat() * 360f
    val saturation = 0.35f + Random.nextFloat() * 0.45f
    val value = 0.55f + Random.nextFloat() * 0.30f
    return Color.hsv(hue, saturation, value).toSeed()
}

/**
 * An opaque ARGB colour as the [Long] seed the settings store.
 *
 * The mask matters: the high byte of a Compose colour is alpha, and a seed carrying anything other
 * than 0xFF there would have the scheme builder read a hue out of a colour never meant to be one.
 * Picker output is opaque anyway — this is the belt to those braces.
 */
private fun Color.toSeed(): Long = toArgb().toLong() and 0xFFFFFFFFL

/**
 * Labels for the options on this page.
 *
 * Internal rather than private because 设置's 外观 entry summarises the same values, and two copies
 * of 深色 spelled two different ways is exactly the drift this page cannot afford.
 */
internal fun DarkSurface.label(): String = when (this) {
    DarkSurface.STANDARD -> "标准"
    DarkSurface.PURE_BLACK -> "纯黑"
}

internal fun BottomBarStyle.label(): String = when (this) {
    BottomBarStyle.FLOATING -> "悬浮"
    BottomBarStyle.FIXED -> "固定"
}

internal fun TabTransition.label(): String = when (this) {
    TabTransition.SLIDE -> "滑动"
    TabTransition.FADE -> "淡入"
}