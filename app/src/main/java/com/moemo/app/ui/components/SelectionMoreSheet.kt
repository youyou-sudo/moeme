package com.moemo.app.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

/**
 * The overflow behind the selection bar's "更多" button. Download and delete move in here so the
 * bar keeps the actions that are useful on every selection, and the destructive one stops being one
 * tap away.
 *
 * The detail entry is offered only for a single sticker: a sheet's title and tags read as facts
 * about one image, and summing them over a selection would be a different screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelectionMoreSheet(
    count: Int,
    canShowDetail: Boolean,
    onDownload: () -> Unit,
    onDelete: () -> Unit,
    onDetail: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .padding(bottom = 24.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Text(
                text = "已选 $count 张",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            MoreAction("下载到相册", Icons.Filled.Download, onDownload)
            if (canShowDetail) {
                MoreAction("查看详情", Icons.Outlined.Info, onDetail)
            }
            MoreAction("删除", Icons.Filled.Delete, onDelete, tint = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun MoreAction(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    tint: Color = MaterialTheme.colorScheme.onSurface,
) {
    ListItem(
        headlineContent = { Text(label, color = tint) },
        leadingContent = { Icon(icon, contentDescription = null, tint = tint) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}