package com.moemo.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.moemo.app.data.repo.BottomBarStyle
import com.moemo.app.data.repo.ColorMode
import com.moemo.app.data.repo.DarkSurface
import com.moemo.app.data.repo.ThemeVariant
import com.moemo.app.data.repo.ThemeSettings
import com.moemo.app.ui.theme.colorSchemeFor

// ---------------------------------------------------------------------------------------------
// Miniatures.
//
// Every preview on 外观 is drawn from a [ColorScheme] the app would really use, at thumbnail
// size. None of them is an icon standing in for an idea: 纯黑模式 draws the actual background
// colour it would produce, and 主题模式 draws the actual palette for each mode. That is what
// makes the cards worth the space they take — the answer is visible before it is chosen.
//
// The frame is deliberately the same frame in all of them — a clipped rectangle with a grid of
// tiles and a bar at the bottom — so the cards can be compared against each other. The one
// thing that varies between two cards is the thing the setting changes.
// ---------------------------------------------------------------------------------------------

/**
 * The scheme a card should be drawn in — the app's own answer to the settings being previewed.
 *
 * It goes through [colorSchemeFor] with a full [ThemeSettings] rather than through the seed-only
 * overload, which is what lets 纯黑模式's two cards differ: the AMOLED transform is applied inside
 * that function, so a preview that skipped it would draw the 标准 card twice and promise a
 * difference the thumbnail could not show.
 *
 * Resolved once per distinct combination and remembered — a thumbnail is redrawn on every frame of a
 * colour crossing, and building a scheme out of HCT tones is not something to do 40 times a second.
 */
@Composable
private fun previewScheme(dark: Boolean, pureBlack: Boolean = false): ColorScheme {
    val context = LocalContext.current
    return remember(context, dark, pureBlack) {
        colorSchemeFor(
            context = context,
            settings = ThemeSettings(
                darkSurface = if (pureBlack) DarkSurface.PURE_BLACK else DarkSurface.STANDARD,
            ),
            dark = dark,
        )
    }
}

/**
 * A thumbnail of the app: rounded screen, a top strip, a grid of tiles, and whatever bar the
 * setting under test puts at the bottom.
 *
 * Drawn as boxes rather than as an image or a vector so it inherits whatever the caller put in
 * [scheme] — including a preview of a scheme the app is not currently using, which is the whole
 * reason 主题模式 has three cards and not a switch.
 */
@Composable
private fun MiniScreen(
    scheme: ColorScheme,
    modifier: Modifier = Modifier,
    // A plain composable lambda rather than a BoxScope receiver: the bar is drawn at the bottom of
    // a Column, so there is no BoxScope in scope at the call site, and the two callers that fill
    // it both pass their own fillMaxWidth explicitly.
    bar: @Composable () -> Unit = {},
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(7.dp))
            .background(scheme.background)
            .border(1.dp, scheme.outlineVariant, RoundedCornerShape(7.dp)),
    ) {
        Column(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .background(scheme.surfaceContainer),
            )
            MiniTileGrid(scheme = scheme, modifier = Modifier.weight(1f).padding(3.dp))
            bar()
        }
    }
}
/**
 * The sticker grid every thumbnail contains.
 *
 * Three columns by three rows rather than whatever would fit: at 46x32dp a fourth column would
 * be a two-pixel sliver, and the grid only has to read as a grid of stickers, which one round of
 * three already does.
 */
@Composable
private fun MiniTileGrid(scheme: ColorScheme, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        repeat(3) {
            Row(horizontalArrangement = Arrangement.spacedBy(1.dp)) {
                repeat(3) {
                    Box(
                        Modifier
                            .weight(1f)
                            .height(6.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(scheme.surfaceContainerHighest),
                    )
                }
            }
        }
    }
}

/**
 * 主题模式 — the app as it would actually look in one mode.
 *
 * SYSTEM cannot be drawn, because what it shows is whatever the device is set to and the card
 * cannot know that. It is drawn as a screen split down the middle instead: half the light
 * palette, half the dark one. That is the honest picture of the mode — both at once — and it is
 * also the one thing a single-tone card could not say.
 *
 * LIGHT and DARK each draw their own palette. Keeping that distinction here is what stops the
 * dark card from quietly showing a light app after the app itself has switched to dark mode.
 */
@Composable
fun ThemeModePreview(mode: ColorMode, modifier: Modifier = Modifier) {
    when (mode.previewDarkness()) {
        null -> Row(modifier) {
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(end = 1.dp),
            ) { MiniScreen(scheme = previewScheme(dark = false), modifier = Modifier.fillMaxSize()) }
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(start = 1.dp),
            ) { MiniScreen(scheme = previewScheme(dark = true), modifier = Modifier.fillMaxSize()) }
        }

        false -> MiniScreen(
            scheme = previewScheme(dark = false),
            modifier = modifier,
        )

        true -> MiniScreen(
            scheme = previewScheme(dark = true),
            modifier = modifier,
        )
    }
}

/**
 * The darkness a mode's preview must use, or null when it is the split system preview.
 *
 * Keeping LIGHT and DARK as separate outcomes matters because both used to resolve to the light
 * preview. A mode label alone is not enough to infer the palette; the preview has to carry that
 * decision explicitly.
 */
internal fun ColorMode.previewDarkness(): Boolean? = when (this) {
    ColorMode.SYSTEM -> null
    ColorMode.LIGHT -> false
    ColorMode.DARK -> true
}
/**
 * 纯黑模式 — the dark screen as it would really be painted, standard or AMOLED.
 *
 * The card is the only honest way to sell this setting, because the difference is invisible in
 * words and enormous in the hand: two dark greys are the same colour on an uncalibrated panel in
 * daylight, and the one that is actually black saves the battery. Both thumbnails are built by
 * the app's own AMOLED transform, so neither can drift from what the device will show.
 */
@Composable
fun DarkSurfacePreview(pureBlack: Boolean, modifier: Modifier = Modifier) {
    val scheme = previewScheme(dark = true, pureBlack = pureBlack)
    MiniScreen(
        scheme = scheme,
        modifier = modifier,
        bar = {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .background(scheme.surfaceContainer),
            )
        },
    )
}

/**
 * 底栏 — the same screen with the two bar shapes.
 *
 * The grid keeps its size in both, which is the point: the bar is what moves, not the content,
 * and that is the trade being shown — a fixed bar takes its height off the grid outright, while
 * a floating one gives some of it back at the cost of covering the corners of the bottom row.
 */
@Composable
fun BottomBarPreview(floating: Boolean, modifier: Modifier = Modifier) {
    val scheme = previewScheme(dark = false)
    MiniScreen(
        scheme = scheme,
        modifier = modifier,
        bar = {
            if (floating) {
                Box(Modifier.fillMaxWidth().padding(horizontal = 3.dp, vertical = 2.dp)) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(scheme.surfaceContainerHighest),
                    )
                }
            } else {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(7.dp)
                        .background(scheme.surfaceContainer),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    repeat(3) {
                        Box(
                            Modifier
                                .size(3.dp)
                                .clip(RoundedCornerShape(1.dp))
                                .background(scheme.onSurfaceVariant),
                        )
                    }
                }
            }
        },
    )
}
/**
 * 选项卡动效 — the two pages, mid-change.
 *
 * Drawn at the half way point of the move, because that is the only moment the two differ. In
 * 滑动 both pages are fully painted and the gap between them is bare background; in 淡入 both are
 * half painted, so the gap is filled with the other half. Rendering one snapshot two ways is what
 * makes the thumbnail a preview rather than an icon standing in for a word.
 */
@Composable
fun TabTransitionPreview(fade: Boolean, modifier: Modifier = Modifier) {
    val scheme = previewScheme(dark = false)
    Box(
        modifier
            .clip(RoundedCornerShape(7.dp))
            .background(scheme.background)
            .border(1.dp, scheme.outlineVariant, RoundedCornerShape(7.dp)),
    ) {
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(1.dp)) {
            MiniPage(scheme = scheme, alpha = if (fade) 0.5f else 1f, modifier = Modifier.weight(1f))
            MiniPage(scheme = scheme, alpha = if (fade) 0.5f else 1f, modifier = Modifier.weight(1f))
        }
    }
}

/** One page in a [TabTransitionPreview]: a strip and a grid of tiles. */
@Composable
private fun MiniPage(scheme: ColorScheme, alpha: Float, modifier: Modifier = Modifier) {
    Column(
        modifier
            .padding(2.dp)
            .graphicsLayer { this.alpha = alpha }
            .clip(RoundedCornerShape(2.dp))
            .background(scheme.surfaceContainer),
    ) {
        Box(Modifier.fillMaxWidth().height(3.dp).background(scheme.surfaceContainerHighest))
        MiniTileGrid(scheme = scheme, modifier = Modifier.fillMaxSize().padding(1.dp))
    }
}
/**
 * The live miniature at the top of 外观: the app as it is themed right now.
 *
 * Every card on the page previews one choice in isolation. This previews the result of all of them
 * together, which is the thing a person actually wants to see — a page of eight swatches cannot
 * show whether the purple they just picked and the floating bar they already had look right
 * together.
 *
 * It reads MaterialTheme.colorScheme rather than being handed a scheme, so it follows the theme
 * for free: a seed change, a mode change, the AMOLED transform and the floating bar all show up
 * here without this composable knowing that any of them exist. It is deliberately not rebuilt for
 * every option card below it.
 */
@Composable
fun LiveThemePreview(
    bottomBarStyle: BottomBarStyle,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier
            .clip(RoundedCornerShape(30.dp))
            .background(scheme.background)
            .border(2.dp, scheme.outline, RoundedCornerShape(30.dp))
            .padding(12.dp),
    ) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    Modifier
                        .size(14.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(scheme.primary),
                )
                Box(
                    Modifier
                        .width(44.dp)
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(scheme.onSurfaceVariant),
                )
            }
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                repeat(3) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        repeat(3) {
                            Box(
                                Modifier
                                    .weight(1f)
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(scheme.surfaceContainerHighest),
                            )
                        }
                    }
                }
            }
            when (bottomBarStyle) {
                BottomBarStyle.FIXED -> Row(
                    Modifier
                        .fillMaxWidth()
                        .height(20.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(scheme.surfaceContainer),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    repeat(3) { index ->
                        PreviewBarDot(scheme = scheme, active = index == 0)
                    }
                }

                BottomBarStyle.FLOATING -> Box(
                    Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth(0.86f)
                            .height(20.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(scheme.surfaceContainerHigh),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        repeat(3) { index ->
                            PreviewBarDot(scheme = scheme, active = index == 0)
                        }
                    }
                }
            }
        }
    }
}


/**
 * 配色风格 — what one M3 variant does to the *current* seed.
 *
 * Drawn from the seed the user has actually chosen, not from the default one, because the whole
 * question this card answers is whether this variant suits this colour: MONOCHROME and VIBRANT look
 * nothing alike on a blue and much less alike on a brown, and previewing both on a seed nobody
 * chose would answer a question nobody asked.
 *
 * The three colours are the roles that carry the most chroma, which is where the variants separate.
 */
@Composable
fun VariantPreview(seed: Long, variant: ThemeVariant, modifier: Modifier = Modifier) {
    val dark = isSystemInDarkTheme()
    val scheme = remember(seed, variant, dark) { colorSchemeFor(seed, variant, dark) }
    val tones = listOf(scheme.primary, scheme.secondary, scheme.tertiary)
    Row(
        modifier
            .clip(RoundedCornerShape(7.dp))
            .background(scheme.background)
            .border(1.dp, scheme.outlineVariant, RoundedCornerShape(7.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        tones.forEach { tone ->
            Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(3.dp)).background(tone))
        }
    }
}
/** One tab-bar item in [LiveThemePreview]: filled for the active tab, muted for the rest. */
@Composable
private fun PreviewBarDot(scheme: ColorScheme, active: Boolean) {
    Box(
        Modifier
            .size(8.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(if (active) scheme.primary else scheme.onSurfaceVariant),
    )
}
