package com.moemo.app.ui.components.selection

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Sell
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.Deselect
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/**
 * The header a screen wears while a selection is live: the count where the title was, a way out,
 * and 全选. It is a [TopAppBar] rather than a hand-rolled row so it keeps the platform's title bar
 * height, padding and title semantics — and it takes a tonal container so the mode change is
 * visible, not just the numbers.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelectionHeader(
    count: Int,
    allSelected: Boolean,
    onToggleSelectAll: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val barColor = MaterialTheme.colorScheme.surfaceContainer

    TopAppBar(
        title = { Text("已选 $count 张", maxLines = 1) },
        // TopAppBar's own container animation would trail the app-wide scheme animation.
        modifier = modifier.background(barColor),
        navigationIcon = {
            IconButton(onClick = onClear) {
                Icon(Icons.Filled.Close, contentDescription = "退出多选")
            }
        },
        actions = {
            TextButton(onClick = onToggleSelectAll) {
                Icon(
                    imageVector = if (allSelected) Icons.Outlined.Deselect else Icons.Outlined.CheckBox,
                    contentDescription = null,
                    modifier = Modifier
                        .padding(end = 8.dp)
                        .size(18.dp),
                )
                Text(if (allSelected) "取消全选" else "全选")
            }
        },
        // AppRoot's Scaffold already pads the content for the system bars.
        windowInsets = WindowInsets(0.dp, 0.dp, 0.dp, 0.dp),
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = Color.Transparent,
            scrolledContainerColor = Color.Transparent,
        ),
    )
}

/**
 * The bar shown while a selection is live. It carries only what applies to any selection at any
 * size; 下载 and 删除 live behind 更多 (see [SelectionMoreSheet]) and 详情 is offered for a single
 * sticker.
 *
 * It is a [BottomAppBar] — a container for actions — and not a navigation bar. The two look alike
 * from a distance, but a navigation bar is announced as a set of destinations, and these buttons
 * change the selection rather than moving the user somewhere.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelectionActionsBar(
    onTags: () -> Unit,
    onCategory: () -> Unit,
    onLoad: () -> Unit,
    onMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BottomAppBar(modifier = modifier, contentPadding = PaddingValues(0.dp)) {
        SelectionAction("标签", Icons.Filled.Sell, onTags)
        SelectionAction("分类", Icons.Outlined.Folder, onCategory)
        SelectionAction("装填", Icons.Filled.PlayArrow, onLoad)
        SelectionAction("更多", Icons.Filled.MoreHoriz, onMore)
    }
}

/**
 * One labelled action of the toolbar. The whole weighted column is the target — comfortably past
 * the 48dp minimum — and the label doubles as the accessible name, so the icon needs none of its
 * own.
 */
@Composable
private fun RowScope.SelectionAction(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .weight(1f)
            .fillMaxHeight()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(24.dp),
        )
        Spacer(Modifier.height(4.dp))
        Text(text = label, style = MaterialTheme.typography.labelMedium)
    }
}
