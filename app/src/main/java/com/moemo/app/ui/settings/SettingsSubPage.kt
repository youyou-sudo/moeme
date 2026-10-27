package com.moemo.app.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.moemo.app.ui.components.MoemoTopAppBar

/**
 * The frame every second-level settings page shares: a titled bar with a back arrow, over a
 * scrolling column of [com.moemo.app.ui.components.SettingsSection]s.
 *
 * All four of these pages — 外观, 悬浮球, 资源 and the category detail — are *pushed* rather than
 * swapped, so they are leaves of a hierarchy and not peers: the arrow is how you leave, and the
 * top-level navigation is not on screen while they are. That is why the back affordance is baked in
 * here rather than repeated per page: a sub-page without one would leave the system back gesture as
 * the only way out.
 *
 * The trailing padding is the page's own, not the shell's: the shell's Scaffold has no bottom bar
 * while a page like this is covering it (see `AppRoot`), so there is nothing to clear.
 */
@Composable
fun SettingsSubPage(
    title: String,
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 24.dp),
    ) {
        MoemoTopAppBar(
            title = title,
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                }
            },
            actions = actions,
        )
        content()
    }
}
