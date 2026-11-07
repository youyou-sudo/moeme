package com.moemo.app.ui.optimization

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.moemo.app.ui.components.PredictiveBackAlertDialog
import java.math.BigDecimal

/**
 * The 筛选 tab's control panel: what type and what minimum size the grid below is showing.
 *
 * The type and size rows are chips rather than dropdowns because both lists are short and the
 * whole point of the page is trying combinations — a chip row answers "which combination am I
 * looking at" in one glance, where two closed dropdowns would answer it only after two taps.
 *
 * The panel owns the custom-size dialog, but not the number: the confirmed value goes up to the
 * ViewModel's filter so it survives the dialog closing and describes the query even while the
 * dialog is gone.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun OptimizationFilterPanel(
    filter: OptimizationFilter,
    resultCount: Int,
    onTypeChange: (OptimizationTypeFilter) -> Unit,
    onSizeChange: (OptimizationSizeFilter) -> Unit,
    onCustomSize: (Double) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var customDialogOpen by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            // A cap rather than an unconstrained column: in landscape or at a large font scale the
            // two chip rows can otherwise eat the whole screen and leave the grid a hairline. The
            // panel scrolls instead, and stays untouched at normal portrait sizes.
            .heightIn(max = 240.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        FilterCaption("类型")
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            OptimizationTypeFilter.entries.forEach { type ->
                FilterChip(
                    selected = filter.type == type,
                    onClick = { onTypeChange(type) },
                    label = { Text(type.label) },
                )
            }
        }

        FilterCaption("大小")
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            OptimizationSizeFilter.entries.forEach { size ->
                FilterChip(
                    selected = filter.size == size,
                    // 自定义 is the one chip that is a question rather than an answer: tapping it
                    // always opens the dialog, even when it is already selected, so the number can
                    // be edited instead of the only path being deselect and tap again.
                    onClick = {
                        if (size == OptimizationSizeFilter.CUSTOM) {
                            customDialogOpen = true
                        } else {
                            onSizeChange(size)
                        }
                    },
                    label = { Text(size.label) },
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "共 $resultCount 张",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(
                onClick = onReset,
                // Disabled at the default filter rather than hidden: its place in the row is what
                // keeps 共 N 张 from jumping sideways when the filter changes.
                enabled = !filter.isDefault,
                modifier = Modifier.padding(start = 4.dp),
            ) {
                Text("重置")
            }
        }
    }

    if (customDialogOpen) {
        CustomSizeDialog(
            initialMegabytes = filter.customMegabytes,
            onConfirm = { megabytes ->
                customDialogOpen = false
                onCustomSize(megabytes)
            },
            onDismiss = { customDialogOpen = false },
        )
    }
}

@Composable
private fun FilterCaption(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp),
    )
}

/**
 * The custom-threshold dialog.
 *
 * Decimal input, because the file the user is looking for may be 1.5 MB and a whole-number field
 * would round the query away from the thing they typed. The field starts from the last confirmed
 * value, so reopening edits rather than retypes.
 */
@Composable
private fun CustomSizeDialog(
    initialMegabytes: Double?,
    onConfirm: (Double) -> Unit,
    onDismiss: () -> Unit,
) {
    var input by rememberSaveable {
        mutableStateOf(initialMegabytes?.let(::formatMegabytesInput).orEmpty())
    }
    val parsed = input.trim().toDoubleOrNull()?.takeIf { it > 0.0 }
    val invalid = input.isNotBlank() && parsed == null

    PredictiveBackAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("自定义大小") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("按文件大小的下限筛选，单位 MB。")
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text("最小大小（MB）") },
                    singleLine = true,
                    isError = invalid,
                    supportingText = {
                        Text(if (invalid) "请输入大于 0 的数字" else "例如 1.5")
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { parsed?.let(onConfirm) }, enabled = parsed != null) {
                Text("确定")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

/** A confirmed MB value as the field should show it: 2 rather than 2.0, 1.5 kept as 1.5. */
private fun formatMegabytesInput(megabytes: Double): String =
    if (megabytes == megabytes.toLong().toDouble()) {
        megabytes.toLong().toString()
    } else {
        // `BigDecimal.valueOf` rather than a fixed `%.1f`: the field accepts any decimal, and
        // rounding 1.25 to 1.3 on reopen would make the stored filter and its field disagree.
        BigDecimal.valueOf(megabytes).stripTrailingZeros().toPlainString()
    }
