package com.moemo.app.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportSheet(
    onDismiss: () -> Unit,
    onPickImages: () -> Unit,
    onPickFolder: () -> Unit,
    /**
     * What a folder import will do with its images, in the caller's words: the home grid files a new
     * category named after the folder, a category page files the batch into the category already open.
     */
    folderSupportingText: String? = null,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(bottom = 24.dp)) {
            Text(
                text = "添加表情",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            ListItem(
                headlineContent = { Text("从相册选择") },
                supportingContent = { Text("可一次选择多张图片、GIF 或 WebM 动画") },
                leadingContent = { Icon(Icons.Outlined.PhotoLibrary, contentDescription = null) },
                modifier = Modifier.clickable {
                    onDismiss()
                    onPickImages()
                },
            )
            ListItem(
                headlineContent = { Text("从文件夹导入") },
                supportingContent = {
                    Text(folderSupportingText ?: "按文件夹名新建分类，导入里面的图片和 WebM")
                },
                leadingContent = { Icon(Icons.Outlined.Folder, contentDescription = null) },
                modifier = Modifier.clickable {
                    onDismiss()
                    onPickFolder()
                },
            )
        }
    }
}

@Composable
fun ImportProgressPill(done: Int, total: Int, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        shadowElevation = 3.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(12.dp))
            Text(text = "导入中 $done / $total", style = MaterialTheme.typography.labelLarge)
        }
    }
}

/**
 * Shown while the background OCR pass is still catching up. Search matches on the recognised text,
 * so without this the app looks idle (and search looks incomplete) until the pass finishes.
 */
@Composable
fun IndexingProgressPill(pending: Int, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shadowElevation = 3.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(10.dp))
            Text(
                text = if (pending > 0) "正在建立搜索索引 $pending" else "正在建立搜索索引",
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}
