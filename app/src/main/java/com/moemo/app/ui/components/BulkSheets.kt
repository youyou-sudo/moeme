package com.moemo.app.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.moemo.app.data.db.CategoryEntity

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BulkCategorySheet(
    categories: List<CategoryEntity>,
    counts: Map<String?, Int>,
    onDismiss: () -> Unit,
    onPick: (String?) -> Unit,
    onCreate: (String) -> Unit,
) {
    var creating by remember { mutableStateOf(false) }
    var nameInput by remember { mutableStateOf("") }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(bottom = 24.dp)) {
            Text(
                text = "移动到分类",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                item {
                    if (creating) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 8.dp),
                        ) {
                            OutlinedTextField(
                                value = nameInput,
                                onValueChange = { nameInput = it },
                                label = { Text("分类名") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            Button(
                                onClick = {
                                    val name = nameInput.trim()
                                    if (name.isNotEmpty()) onCreate(name)
                                },
                                enabled = nameInput.isNotBlank(),
                            ) {
                                Text("创建")
                            }
                        }
                    } else {
                        ListItem(
                            headlineContent = { Text("新建分类") },
                            leadingContent = { Icon(Icons.Filled.Add, contentDescription = null) },
                            modifier = Modifier.clickable { creating = true },
                        )
                    }
                }
                item {
                    ListItem(
                        headlineContent = { Text("未分类") },
                        trailingContent = { CategoryCountLabel(counts[null] ?: 0) },
                        modifier = Modifier.clickable { onPick(null) },
                    )
                }
                items(categories, key = { it.id }) { category ->
                    ListItem(
                        headlineContent = { Text(category.name) },
                        trailingContent = { CategoryCountLabel(counts[category.id] ?: 0) },
                        modifier = Modifier.clickable { onPick(category.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun CategoryCountLabel(count: Int) {
    Text(
        text = "$count 张",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BulkTagSheet(
    onDismiss: () -> Unit,
    onConfirm: (List<String>) -> Unit,
) {
    var input by remember { mutableStateOf("") }
    val tags = remember { mutableStateOf(listOf<String>()) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("添加标签", style = MaterialTheme.typography.titleLarge)
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text("标签") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = {
                        val tag = input.trim()
                        if (tag.isNotEmpty() && tag !in tags.value) tags.value = tags.value + tag
                        input = ""
                    },
                ) {
                    Text("添加")
                }
            }
            if (tags.value.isNotEmpty()) {
                // Wraps instead of running off the edge: a Row put the fourth chip past the
                // sheet's right edge, where it was neither visible nor tappable.
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    tags.value.forEach { tag ->
                        InputChip(
                            selected = false,
                            onClick = { tags.value = tags.value - tag },
                            label = { Text(tag) },
                        )
                    }
                }
            }
            Text(
                text = "标签会加入所选表情，方便搜索。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                modifier = Modifier.fillMaxWidth(),
            ) {
                TextButton(onClick = onDismiss) { Text("取消") }
                Button(
                    onClick = { onConfirm(tags.value) },
                    enabled = tags.value.isNotEmpty(),
                ) {
                    Text("保存")
                }
            }
        }
    }
}
