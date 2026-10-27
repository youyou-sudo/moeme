package com.moemo.app.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.moemo.app.data.repo.SEED_PRESETS
import com.moemo.app.data.repo.ThemeVariant
import com.moemo.app.ui.theme.colorSchemeFor

// ---------------------------------------------------------------------------------------------
// 外观 — the page's own vocabulary.
//
// The rest of 设置 is built from [com.moemo.app.ui.components.SettingsSection]: a titled tonal
// container of label-and-control rows. 外观 is not, and deliberately so. A settings page whose
// controls are all identical rows hides the one thing a person came for — what a choice *looks
// like* — and seven rows of identical switches is the shape that makes an appearance page
// indistinguishable from the permissions page above it.
//
// So every choice here is drawn: 主题模式 and 纯黑模式 render the real scheme in each of their
// states, 底栏 and 选项卡动效 draw the bar and the two pages they would produce. The drawing is
// not decoration on top of a control — it *is* the control, and the label under it is the only
// text. That is the same argument Material makes for swatches and segmented buttons, taken
// further: on a page whose entire subject is appearance, the swatch has to show the result.
//
// Everything drawn here is real rather than illustrative: the previews are built from the same
// [com.moemo.app.ui.theme.colorSchemeFor] the app itself uses, so a seed that produces a muddy
// green produces a muddy green in the card too, and there is no second palette to keep in
// step with the first.
// ---------------------------------------------------------------------------------------------

/** The rounded rect every drawn option in this page sits inside. */
private val OptionShape = RoundedCornerShape(16.dp)

/**
 * A heading plus everything that belongs under it.
 *
 * The two are one component because a heading with nothing under it is the only way this page could
 * be built wrong: cards that live visually in the *next* section turn one moved row into four.
 * Taking the content in the same call is what makes 主题模式's three cards and 主题色彩's swatches
 * the same kind of thing on the page.
 *
 * [trailing] belongs to the heading row itself — it is where 主题色彩 puts its wallpaper toggle and
 * its shuffle — so an action on a heading is never forced down into the body as a row of its own.
 */
@Composable
fun ThemeSection(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    trailing: @Composable (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier) {
        ThemeSectionHeader(icon = icon, title = title, trailing = trailing)
        content()
    }
}

/** The heading row alone — see [ThemeSection] for why the two are usually called together.
 *
 * The icon is not decoration to be dropped on a section with no room for one. A page with eight
 * headings needs them: it is the only thing that lets the eye find 纯黑模式 again after scrolling past
 * the colour grid, and the trailing slot is what lets 主题色彩 carry its own actions without the
 * heading growing a second row to hold them.
 */
@Composable
fun ThemeSectionHeader(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    trailing: @Composable (() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = 16.dp, top = 20.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        trailing?.invoke()
    }
}
/**
 * One drawable choice: a miniature of what choosing it would produce, and its name.
 *
 * The card is the control, so it is one tap target rather than a label with a switch beside it —
 * and it is [Role.RadioButton], because among the cards in a group exactly one is the answer, and
 * a screen reader saying selected for the current one is the difference between this being
 * operable without sight and not.
 *
 * Selection is carried by two signals rather than colour alone: a ring in the primary tone and a
 * raised background, so it survives greyscale and survives a scheme whose primary happens to sit
 * close to the card's own surface.
 *
 * [preview] is handed the box it has to fit in and nothing else — no size hints, no colours —
 * because every caller draws from the same fixed frame. That is what keeps four different
 * previews looking like four thumbnails of one app rather than four unrelated doodles.
 */
@Composable
fun OptionCard(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    preview: @Composable () -> Unit,
) {
    Surface(
        shape = OptionShape,
        color = if (selected) {
            MaterialTheme.colorScheme.surfaceContainerHigh
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        border = if (selected) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
        modifier = modifier.selectable(
            selected = selected,
            role = Role.RadioButton,
            onClick = onClick,
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.size(width = 46.dp, height = 32.dp)) { preview() }
            Spacer(Modifier.width(10.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * The row of [OptionCard]s for one setting, laid out to wrap rather than to scroll.
 *
 * Wrapping is the point. 主题模式 has three cards and 选项卡动效 has two; a fixed-width row would
 * either leave a gap on a narrow phone or clip on a wide one, and the two failure modes differ
 * enough between devices that any single hard-coded width would be wrong somewhere. Cards keep
 * their intrinsic width and the row wraps under them.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OptionRow(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    FlowRow(
        modifier = modifier
            .selectableGroup()
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = { content() },
    )
}
/**
 * One selectable colour, drawn as the palette that colour actually produces.
 *
 * A flat disc of the seed colour is the thing this control used to show, and it is a bad preview:
 * two of the eight presets are close enough in hue that a flat disc makes them look like the same
 * swatch, while the *palette* built from them — primary against secondary against tertiary — is
 * visibly different, and that is what the app will look like. So the disc is split into the four
 * roles that carry the most colour, and the choice is made on what the user will actually see.
 *
 * The preview resolves through the same [colorSchemeFor] the theme does, in the mode the device is
 * actually in. Drawing light-mode palettes for a device that is in dark mode would be a preview of
 * a screen that never appears.
 */
@Composable
fun ColourSwatch(
    seed: Long,
    label: String,
    variant: ThemeVariant,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dark = isSystemInDarkTheme()
    val scheme = remember(seed, variant, dark) { colorSchemeFor(seed, variant, dark) }
    val tones = listOf(
        scheme.primary,
        scheme.tertiary,
        scheme.secondary,
        scheme.surfaceContainerHighest,
    )

    Box(
        modifier = modifier
            .size(46.dp)
            .clip(CircleShape)
            .border(
                width = if (selected) 3.dp else 1.dp,
                color = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                shape = CircleShape,
            )
            .padding(if (selected) 3.dp else 0.dp)
            .clip(CircleShape)
            .background(scheme.surface)
            .semantics { contentDescription = label }
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        // The ring above is drawn *outside* the swatch, so the four quadrants get the inner circle
        // whole rather than being squeezed by a border of their own.
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.weight(1f)) {
                SwatchHalf(tones[0], Modifier.weight(1f).fillMaxHeight())
                SwatchHalf(tones[1], Modifier.weight(1f).fillMaxHeight())
            }
            Row(Modifier.weight(1f)) {
                SwatchHalf(tones[2], Modifier.weight(1f).fillMaxHeight())
                SwatchHalf(tones[3], Modifier.weight(1f).fillMaxHeight())
            }
        }
        if (selected) {
            Icon(
                imageVector = Icons.Outlined.Check,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(Color(0x99000000))
                    .padding(2.dp),
            )
        }
    }
}


/**
 * The row of colour swatches, wrapped, followed by the add tile.
 *
 * The add tile is inside the flow rather than pinned to the end of the last row: with eight
 * presets it lands wherever it lands, and a tile that jumps position depending on how many custom
 * colours exist is worse than one that is simply last.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColourSwatchGrid(
    seeds: List<Long>,
    variant: ThemeVariant,
    selected: Long,
    onSelect: (Long) -> Unit,
    onAdd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier
            .selectableGroup()
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        seeds.forEachIndexed { index, seed ->
            val label = SEED_PRESETS.getOrNull(index)?.label
                ?: "自定义主题色 ${index - SEED_PRESETS.size + 1}"
            ColourSwatch(
                seed = seed,
                label = label,
                variant = variant,
                selected = seed == selected,
                onClick = { onSelect(seed) },
            )
        }
        AddColourButton(onClick = onAdd)
    }
}
/** One quadrant of a [ColourSwatch]. */
@Composable
private fun SwatchHalf(color: Color, modifier: Modifier = Modifier) {
    Box(modifier.background(color))
}
/**
 * The add-a-colour-of-your-own tile at the end of the swatch row.
 *
 * Drawn as an empty outlined circle rather than a button because it sits in a row of circles and
 * anything with a rectangular silhouette would break the row's rhythm. Its content description
 * carries the whole meaning, since a plus sign on its own is not a colour to most people.
 */
@Composable
fun AddColourButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(46.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .clickable(role = Role.Button, onClickLabel = "自定义主题色", onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Outlined.Add,
            contentDescription = "自定义主题色",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}