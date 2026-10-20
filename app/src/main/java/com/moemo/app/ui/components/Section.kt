package com.moemo.app.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * A titled group of rows on a tonal container — the shape both 设置 and 关于 are built from.
 *
 * The title is the section's label rather than a heading inside the container, so it reads as a
 * caption over the group instead of competing with the rows for the container's own emphasis.
 *
 * Sections render where they sit. They do not stagger in one after another: a settings screen built
 * from a handful of these is read top to bottom, and the container edges already say how far down
 * the list continues — which is what tells the eye, in the first moments it has the screen, that
 * there is more below the fold.
 */
@Composable
fun SettingsSection(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.padding(top = 8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        ) {
            Column(content = content)
        }
    }
}

/**
 * One row of a [SettingsSection]: a label, an optional supporting line, and the control at the
 * trailing edge.
 *
 * The row asks for a minimum instead of a fixed height so a scaled-up label grows the row rather
 * than being clipped by it.
 */
@Composable
fun SettingsRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    action: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        action?.invoke()
    }
}

/**
 * One *entry* of a [SettingsSection]: a glyph, the group's name, and the value it currently holds.
 *
 * This is the row that appears where a whole block of switches used to be. 设置 carries two of them
 * — 外观 and 悬浮球 — because the settings screen had grown past the point where a person could see
 * what it held: the rows that get reached for most (颜色, 壁纸取色, 每行图片数量) were scrolled past a
 * login form and seven rows about a floating ball. One line per group restores that: the screen
 * says what each group is *and* what it is currently set to, and the detail lives one level down
 * where it can be as long as it needs to be.
 *
 * It differs from [SettingsRow] in shape rather than in styling: the value goes on the supporting
 * line instead of in a trailing control, the row is taller because a glyph leads it, and a chevron
 * marks it as somewhere to go. `Role.Button` is what tells a screen reader the row is an action
 * rather than a value to be read.
 */
@Composable
fun SettingsNavRow(
    title: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            // Minimum rather than fixed, as on a settings row: a scaled-up label grows the row
            // instead of being clipped by it.
            .heightIn(min = 64.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            // Decorative: the label beside it already names the destination, so announcing the glyph
            // again would read the row twice.
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(24.dp),
        )
        Column(
            Modifier
                .weight(1f)
                .padding(horizontal = 16.dp),
        ) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Icon(
            // Auto-mirrored so the affordance points the right way in RTL locales too.
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

