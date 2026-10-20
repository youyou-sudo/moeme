package com.moemo.app.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.moemo.app.AppContainer
import com.moemo.app.data.repo.AppFont
import com.moemo.app.ui.theme.LocalThemeController
import com.moemo.app.ui.theme.fontFamilyOf

/**
 * 字体 — the second-level page behind 外观's 字体 row.
 *
 * Its own page rather than four cards on 外观 because a font cannot be judged from a 46dp
 * thumbnail: the difference between 默认 and 衬线 is a question about a whole line of text at
 * reading size, and the honest way to answer it is to show the line. The row shows the sample
 * *in the face being offered*, at the heading size, next to the name — so the choice and its
 * consequence are in one glance and the page needs no explanation under it.
 *
 * Every face here is a platform font (see [AppFont]), so nothing is downloaded and the list
 * cannot change under the user between opening the page and picking.
 */
@Composable
fun FontScreen(
    container: AppContainer,
    onBack: () -> Unit,
) {
    val theme = LocalThemeController.current

    SettingsSubPage(title = "字体", onBack = onBack) {
        AppFont.entries.forEachIndexed { index, font ->
            if (index > 0) HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
            FontOptionRow(
                font = font,
                selected = theme.settings.font == font,
                onClick = { theme.setFont(font) },
            )
        }
    }
}
/**
 * One face: its name, and that face's own sample text at reading size.
 *
 * The sample is drawn in the family being offered rather than in the app's current one, which is
 * the whole reason the row is worth its height — picking 等宽 and seeing the row *not* change
 * would tell the user nothing about whether the tap landed.
 *
 * The check sits at the trailing edge rather than replacing the sample, so the chosen face keeps
 * showing what it looks like instead of becoming a tick.
 */
@Composable
private fun FontOptionRow(
    font: AppFont,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        color = if (selected) {
            MaterialTheme.colorScheme.surfaceContainerHigh
        } else {
            Color.Transparent
        },
        shape = RoundedCornerShape(12.dp),
        border = if (selected) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .semantics {
                role = Role.RadioButton
                stateDescription = if (selected) "已选择" else "未选择"
            }
            .clickable(role = Role.RadioButton, onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = font.sample,
                    style = MaterialTheme.typography.headlineSmall
                        .copy(fontFamily = font.fontFamilyOf()),
                )
                Text(
                    text = font.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (selected) {
                Icon(
                    imageVector = Icons.Outlined.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}