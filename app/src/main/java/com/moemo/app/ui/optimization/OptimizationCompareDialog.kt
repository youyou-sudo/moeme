package com.moemo.app.ui.optimization

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.moemo.app.data.db.PendingOptimization
import com.moemo.app.data.db.StickerEntity
import com.moemo.app.media.ImageStore
import com.moemo.app.ui.components.DETAIL_DECODE_MAX
import com.moemo.app.ui.components.StickerImage
import com.moemo.app.ui.theme.LocalReduceMotion
import java.io.File

/** How the two versions are laid over each other. */
private enum class CompareMode(val label: String) {
    /** One frame, split by a vertical line the finger moves. */
    DRAG("拖动对比"),

    /** Two equal panels, each labelled and whole. */
    TILE("并排对比"),
}

/** How far one accessibility step moves the divider, for a reader that cannot drag. */
private const val DIVIDER_STEP = 0.1f

/**
 * Full-screen 质量对比: the original against the pending result, before the user decides to keep it.
 *
 * It is a dialog rather than a route because it belongs to one pending row and must vanish with it:
 * when 保存优化 or 放弃优化 succeeds the row leaves 优化列表, the screen stops passing a pending
 * result, and the dialog closes without a second navigation event. When either fails the row is
 * still there, so the dialog stays open with the inline error instead of dropping the user back to
 * a grid with no explanation.
 *
 * Two modes because one question has two answers: 拖动对比 answers "where exactly did it change",
 * 并排对比 answers "does the whole picture still look right". Both draw in the same rounded stage,
 * so switching modes does not move the images.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OptimizationCompareDialog(
    pending: PendingOptimization,
    sticker: StickerEntity,
    imageStore: ImageStore,
    applying: Boolean,
    // False while another optimisation is running: the row on screen can be replaced by that job,
    // so keeping its result while the batch rewrites its source would pair a new original with an
    // older comparison.
    enabled: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
    onDiscard: () -> Unit,
) {
    var mode by rememberSaveable { mutableStateOf(CompareMode.DRAG) }

    Dialog(
        onDismissRequest = { if (!applying) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(Modifier.fillMaxSize()) {
                Header(onDismiss = onDismiss, applying = applying)
                CompareModeSwitch(mode = mode, onModeChange = { mode = it })
                CompareStage(
                    mode = mode,
                    pending = pending,
                    sticker = sticker,
                    imageStore = imageStore,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
                CompareActions(
                    pending = pending,
                    applying = applying,
                    enabled = enabled,
                    error = error,
                    onDiscard = onDiscard,
                    onSave = onSave,
                )
            }
        }
    }
}

@Composable
private fun Header(onDismiss: () -> Unit, applying: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onDismiss, enabled = !applying) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = "关闭对比",
            )
        }
        Text(
            text = "质量对比",
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.weight(1f),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CompareModeSwitch(mode: CompareMode, onModeChange: (CompareMode) -> Unit) {
    SingleChoiceSegmentedButtonRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        CompareMode.entries.forEachIndexed { index, entry ->
            SegmentedButton(
                selected = mode == entry,
                onClick = { onModeChange(entry) },
                shape = SegmentedButtonDefaults.itemShape(index, CompareMode.entries.size),
            ) {
                Text(entry.label)
            }
        }
    }
}

@Composable
private fun CompareStage(
    mode: CompareMode,
    pending: PendingOptimization,
    sticker: StickerEntity,
    imageStore: ImageStore,
    modifier: Modifier = Modifier,
) {
    // One File per pending row: the comparison would otherwise build a new request (and a new
    // memory-cache key object) on every divider move.
    val optimizedFile = remember(pending.optimizedKey, imageStore) {
        imageStore.file(pending.optimizedKey)
    }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.clip(RoundedCornerShape(16.dp)),
    ) {
        when (mode) {
            CompareMode.DRAG -> DragCompare(
                sticker = sticker,
                pending = pending,
                optimizedFile = optimizedFile,
                imageStore = imageStore,
            )

            CompareMode.TILE -> TileCompare(
                sticker = sticker,
                pending = pending,
                optimizedFile = optimizedFile,
                imageStore = imageStore,
            )
        }
    }
}

/**
 * 拖动对比: the original underneath, the optimized frame clipped to the right of a vertical line.
 *
 * The two layers are the same size and the same content box, so "clipped at x" lines up exactly:
 * the optimizer keeps the source dimensions for both containers, which is what makes a cut in the
 * middle of a face show the same cheek on both sides.
 */
@Composable
private fun DragCompare(
    sticker: StickerEntity,
    pending: PendingOptimization,
    optimizedFile: File,
    imageStore: ImageStore,
) {
    var divider by rememberSaveable { mutableStateOf(0.5f) }
    val dividerColor = MaterialTheme.colorScheme.primary
    // Only a user who has not asked for less motion gets the moving versions here.
    val animate = !LocalReduceMotion.current

    Box(Modifier.fillMaxSize()) {
        StickerImage(
            sticker = sticker,
            imageStore = imageStore,
            animate = animate,
            contentDescription = "原图",
            contentScale = ContentScale.Fit,
            decodeMax = DETAIL_DECODE_MAX,
            preferOriginal = true,
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawWithContent {
                    clipRect(left = size.width * divider) {
                        this@drawWithContent.drawContent()
                    }
                },
        ) {
            OptimizedFileImage(
                file = optimizedFile,
                mimeType = pending.mimeType,
                animate = animate,
                contentDescription = "优化后",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Canvas(Modifier.fillMaxSize()) {
            val x = size.width * divider
            drawLine(
                color = dividerColor,
                start = Offset(x, 0f),
                end = Offset(x, size.height),
                strokeWidth = 2.dp.toPx(),
            )
            // A grab handle mid-height: the line itself is a target the finger would otherwise
            // have to find exactly, and the circle says "this is the thing that moves".
            drawCircle(
                color = dividerColor,
                radius = 16.dp.toPx(),
                center = Offset(x, size.height / 2f),
            )
        }
        CompareLabel("原图", Modifier.align(Alignment.TopStart).padding(8.dp))
        CompareLabel("优化后", Modifier.align(Alignment.TopEnd).padding(8.dp))
        // The drag surface sits over everything so the whole stage is the target, not just the
        // 2dp line. It only reads drags, so the labels and the images stay untapped.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectHorizontalDragGestures { change, dragAmount ->
                        change.consume()
                        divider = (divider + dragAmount / size.width).coerceIn(0f, 1f)
                    }
                }
                .semantics {
                    contentDescription = "拖动分割线对比原图和优化后"
                    customActions = listOf(
                        CustomAccessibilityAction("向左移动分割线") {
                            divider = (divider - DIVIDER_STEP).coerceIn(0f, 1f)
                            true
                        },
                        CustomAccessibilityAction("向右移动分割线") {
                            divider = (divider + DIVIDER_STEP).coerceIn(0f, 1f)
                            true
                        },
                    )
                },
        )
    }
}

/** 并排对比: two equal panels, each whole and labelled. */
@Composable
private fun TileCompare(
    sticker: StickerEntity,
    pending: PendingOptimization,
    optimizedFile: File,
    imageStore: ImageStore,
) {
    val animate = !LocalReduceMotion.current
    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ComparePanel(label = "原图", modifier = Modifier.weight(1f).fillMaxHeight()) {
            StickerImage(
                sticker = sticker,
                imageStore = imageStore,
                animate = animate,
                contentDescription = "原图",
                contentScale = ContentScale.Fit,
                decodeMax = DETAIL_DECODE_MAX,
                preferOriginal = true,
                modifier = Modifier.fillMaxSize(),
            )
        }
        ComparePanel(label = "优化后", modifier = Modifier.weight(1f).fillMaxHeight()) {
            OptimizedFileImage(
                file = optimizedFile,
                mimeType = pending.mimeType,
                animate = animate,
                contentDescription = "优化后",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun ComparePanel(
    label: String,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier,
    ) {
        Box(Modifier.fillMaxSize()) {
            content()
            CompareLabel(label, Modifier.align(Alignment.TopCenter).padding(8.dp))
        }
    }
}

/** A small tonal label over artwork, so 原图 and 优化后 cannot be confused for one another. */
@Composable
private fun CompareLabel(text: String, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.9f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = modifier,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

/**
 * The decision row: what changed in bytes, why the last attempt failed (if it did), and the two
 * ways to end.
 *
 * 放弃优化 is outlined and 保存优化 is filled because one of them writes over the user's original
 * and the other only deletes a temporary file; the filled button is the one that finishes the job.
 */
@Composable
private fun CompareActions(
    pending: PendingOptimization,
    applying: Boolean,
    enabled: Boolean,
    error: String?,
    onDiscard: () -> Unit,
    onSave: () -> Unit,
) {
    val bigger = pending.optimizedBytes > pending.originalBytes

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = sizeDeltaText(pending.originalBytes, pending.optimizedBytes),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = savingsLabel(pending.originalBytes, pending.optimizedBytes),
                style = MaterialTheme.typography.labelLarge,
                color = if (bigger) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.primary
                },
            )
        }
        if (applying) {
            // Saving copies the pending file over the original and updates its row; for a large
            // animation that is long enough that a disabled button alone would read as a freeze.
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        if (error != null) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(
                onClick = onDiscard,
                enabled = enabled && !applying,
                modifier = Modifier.weight(1f),
            ) {
                Text("放弃优化")
            }
            Button(
                onClick = onSave,
                enabled = enabled && !applying,
                modifier = Modifier.weight(1f),
            ) {
                Text("保存优化")
            }
        }
        Text(
            text = "保存会用优化后的文件替换原文件；放弃会删除这次优化，原文件不受影响。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
