package com.moemo.app.ui.optimization

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
 * Both questions are one select each, on one row, opening a menu of their presets. This used to be
 * two chip rows: chips showed every option at once, which is what a page about trying combinations
 * wants, but a long type row wrapped into a second line at small widths and the two rows cost the
 * height the grid needs. Two selects state the current combination in a single row and hand the
 * screen back to the grid — at the price of one extra tap per change.
 *
 * The panel owns the custom-size dialog, but not the number: the confirmed value goes up to the
 * ViewModel's filter so it survives the dialog closing and describes the query even while the
 * dialog is gone.
 */
@OptIn(ExperimentalMaterial3Api::class)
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
            // A cap rather than an unconstrained column: at a large font scale the controls can
            // otherwise eat the whole screen and leave the grid a hairline. The panel scrolls
            // instead, and stays untouched at normal portrait sizes.
            .heightIn(max = 240.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterSelect(
                label = "类型",
                value = filter.type.label,
                options = OptimizationTypeFilter.entries,
                optionLabel = { it.label },
                selected = { it == filter.type },
                onPick = onTypeChange,
                modifier = Modifier.weight(1f),
            )
            FilterSelect(
                label = "大小",
                value = sizeSelectValue(filter),
                options = OptimizationSizeFilter.entries,
                optionLabel = { it.label },
                selected = { it == filter.size },
                // 自定义 is the one preset that is a question rather than an answer: picking it
                // always opens the dialog, even when it is already selected, so the number can be
                // edited instead of the only path being deselect and pick again.
                onPick = { size ->
                    if (size == OptimizationSizeFilter.CUSTOM) {
                        customDialogOpen = true
                    } else {
                        onSizeChange(size)
                    }
                },
                modifier = Modifier.weight(1f),
            )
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

/**
 * The 大小 select's face: the chosen preset, or the number 自定义 is filtering to.
 *
 * 自定义's own label says what the control is, not what it filters to, so a closed select reading
 * 「自定义」 would leave the one number the page turns on inside a dialog that is not on screen.
 */
private fun sizeSelectValue(filter: OptimizationFilter): String {
    if (filter.size != OptimizationSizeFilter.CUSTOM) return filter.size.label
    val megabytes = filter.customMegabytes ?: return filter.size.label
    return "≥${formatMegabytesInput(megabytes)} MB"
}

/**
 * One filter control: a read-only field stating the current choice, over a menu of the presets.
 *
 * Generic over the preset type rather than two hand-written selects, so the read-only field, the
 * dropdown arrow, the menu and the closing after a pick are owned in one place and a caller only
 * says what the options are and what picking one means.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> FilterSelect(
    label: String,
    value: String,
    options: List<T>,
    optionLabel: (T) -> String,
    selected: (T) -> Boolean,
    onPick: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }

    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        modifier = modifier,
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors(),
            modifier = Modifier
                // A select, not a text entry: the keyboard must never open on this field.
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                .fillMaxWidth(),
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            options.forEach { option ->
                val picked = selected(option)
                DropdownMenuItem(
                    text = { Text(optionLabel(option)) },
                    // Closing is the menu's own job: a read-only anchor field does not dismiss the
                    // menu the way an editable one would, so the pick has to say so.
                    onClick = {
                        expanded = false
                        onPick(option)
                    },
                    trailingIcon = if (picked) {
                        { Icon(Icons.Filled.Check, contentDescription = null) }
                    } else {
                        null
                    },
                )
            }
        }
    }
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

// I have nothing but my burger and I want nothing more
