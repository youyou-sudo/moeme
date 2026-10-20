package com.moemo.app.ui.components

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * The app's one screen header: an M3 top app bar, so a screen title carries the platform's title
 * role, its own height and padding, and the tone it takes on when content scrolls underneath.
 *
 * It exists as a wrapper for one reason: the insets. [com.moemo.app.ui.nav.AppRoot]'s Scaffold
 * already pads every destination for the status bar, so the bar itself must not ask for the top
 * window inset again — passing [WindowInsets] of zero is what keeps the two from stacking. Callers
 * only name the title, the container tone, and the slots they fill.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MoemoTopAppBar(
    title: String,
    modifier: Modifier = Modifier,
    containerColor: Color = Color.Unspecified,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    TopAppBar(
        title = {
            Text(
                text = title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        modifier = modifier,
        navigationIcon = navigationIcon,
        actions = actions,
        windowInsets = WindowInsets(0.dp, 0.dp, 0.dp, 0.dp),
        colors = if (containerColor == Color.Unspecified) {
            TopAppBarDefaults.topAppBarColors()
        } else {
            TopAppBarDefaults.topAppBarColors(containerColor = containerColor)
        },
    )
}
