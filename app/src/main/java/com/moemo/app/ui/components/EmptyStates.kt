package com.moemo.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.moemo.app.data.repo.GridSettings

/**
 * The grid's cold-load shape: the rows the stickers will take, as tonal plates.
 *
 * The plates pulse rather than sitting still, because a static skeleton is indistinguishable from a
 * list of empty tiles — the motion is what says "the content is on its way". They are keyed by row so
 * a change of column count re-lays them out instead of animating each plate to a new slot.
 */
@Composable
fun SkeletonGrid(
    modifier: Modifier = Modifier,
    columns: Int = GridSettings.DEFAULT_COLUMNS,
    // The plates must land exactly where the tiles they stand in for will, or the swap from
    // skeleton to content shifts the list by the difference between the two paddings. A grid screen
    // therefore passes the grid's own padding; the default stays the skeleton's own, because the
    // categories list and the floating window also draw skeletons and are not sticker grids.
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
    /** 允许的列数范围；悬浮窗的骨架用 2..9，主列表用 3..9。 */
    columnRange: IntRange = GridSettings.MIN_COLUMNS..GridSettings.MAX_COLUMNS,
) {
    val columnCount = columns.coerceIn(columnRange)
    // One pulse for the whole grid rather than one per plate: a layer per placeholder would mean
    // three dozen independent infinite transitions to keep in step, and a frame-rate read for each.
    val pulse = Modifier.skeletonPulse()
    LazyVerticalGrid(
        columns = GridCells.Fixed(columnCount),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        contentPadding = contentPadding,
        userScrollEnabled = false,
        modifier = modifier
            .fillMaxSize()
            .then(pulse),
    ) {
        items(count = columnCount * 6) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier
                    .aspectRatio(1f)
                    .clip(MaterialTheme.shapes.small),
                content = {},
            )
        }
    }
}

@Composable
fun LibraryEmptyState(searching: Boolean, modifier: Modifier = Modifier, onAdd: (() -> Unit)? = null) {
    EmptyState(
        icon = if (searching) Icons.Outlined.SearchOff else Icons.Outlined.AddPhotoAlternate,
        title = if (searching) "没有匹配的表情" else "还没有表情",
        body = if (searching) "换个关键词试试" else "点右下角「添加表情」从相册或文件夹导入",
        action = if (searching || onAdd == null) null else "添加表情",
        onAction = onAdd,
        modifier = modifier,
    )
}

@Composable
fun CategoryEmptyState(modifier: Modifier = Modifier, onAdd: (() -> Unit)? = null) {
    EmptyState(
        icon = Icons.Outlined.FolderOpen,
        title = "这里还是空的",
        body = "点右下角「添加表情」导入到这里，也可在首页多选表情后归类",
        action = onAdd?.let { "添加表情" },
        onAction = onAdd,
        modifier = modifier,
    )
}

/**
 * The shape every empty grid uses: a large quiet glyph, a title, and a line that says what to do
 * next. Centred in the room the grid would have taken, so an empty screen reads as a state of the
 * screen rather than as content that failed to arrive at the top of it.
 */
@Composable
private fun EmptyState(
    icon: ImageVector,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    action: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(48.dp),
        )
        Text(text = title, style = MaterialTheme.typography.titleMedium)
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (action != null && onAction != null) {
            Spacer(Modifier.height(16.dp))
            androidx.compose.material3.Button(onClick = onAction) { androidx.compose.material3.Text(action) }
        }
    }
}

// I have nothing but my burger and I want nothing more
