package com.moemo.app.ui.components

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlin.math.min

/**
 * An alert dialog that answers the back gesture.
 *
 * M3's `AlertDialog` is a plain dialog window, and a plain dialog window has no way to show a
 * gesture: it is dismissed when the finger is let go, with nothing in between. The bottom sheets
 * answer it, because M3 gives them a predictive-back handler and a scale with it. A dialog that
 * answers it the same way is what makes "back" mean one thing in the app rather than two.
 *
 * The scale is the sheet's: the surface gives up 48dp of its width and 24dp of its height by the
 * end of the gesture. That is enough to read as "leaving" without turning the dialog into a
 * thumbnail, and it is the same distance the sheet gives up, so the two feel like the same motion.
 */
@Composable
fun PredictiveBackAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: @Composable (() -> Unit)? = null,
    icon: @Composable (() -> Unit)? = null,
    title: @Composable (() -> Unit)? = null,
    text: @Composable (() -> Unit)? = null,
) {
    val progress = remember { mutableFloatStateOf(0f) }
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = {
            // The handler lives in the dialog's own window, so the gesture it takes is the
            // dialog's: a back meant for the dialog does not also reach the page behind it.
            PredictiveBackHandler { backEvents ->
                backEvents.collect { event -> progress.floatValue = event.progress }
                // The gesture was let go: the dialog leaves.
                onDismissRequest()
            }
            confirmButton()
        },
        modifier = modifier.graphicsLayer {
            val gesture = progress.floatValue
            if (gesture > 0f) {
                val width = size.width
                val height = size.height
                if (width > 0f) scaleX = 1f - min(MAX_SCALE_X.toPx(), width) * gesture / width
                if (height > 0f) scaleY = 1f - min(MAX_SCALE_Y.toPx(), height) * gesture / height
            }
        },
        dismissButton = dismissButton,
        icon = icon,
        title = title,
        text = text,
    )
}

/** How much of the dialog's width the gesture gives up, by the end of the gesture. */
private val MAX_SCALE_X = 48.dp

/** How much of the dialog's height the gesture gives up, by the end of the gesture. */
private val MAX_SCALE_Y = 24.dp
