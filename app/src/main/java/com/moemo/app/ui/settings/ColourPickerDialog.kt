package com.moemo.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.moemo.app.ui.components.PredictiveBackAlertDialog

/**
 * The picker behind 主题色彩's add tile: pick any colour, save it as a swatch of your own.
 *
 * Hue, saturation and value rather than RGB, because that is what a colour *is* to someone
 * choosing one, and moving the hue slider while watching the preview keeps the colour recognisable
 * the whole way across — dragging red down to blue in RGB passes through a muddy grey nobody
 * would call a colour. Each slider holds its own channel so changing one does not collapse the
 * other two, which is the failure mode of re-deriving all three from a single packed integer.
 *
 * [onConfirm] hands back the colour; converting it to a seed is the caller's job, because the
 * picker knows about colours and the theme knows about seeds.
 *
 * Fully opaque by construction — a seed is an ARGB colour the scheme builder takes the hue from,
 * and a translucent seed would silently produce an opaque palette anyway.
 */
@Composable
fun ColourPickerDialog(
    initial: Color,
    onConfirm: (Color) -> Unit,
    onDismiss: () -> Unit,
) {
    val hsv = remember(initial) { initial.toHsv() }
    var hue by remember { mutableFloatStateOf(hsv[0]) }
    var saturation by remember { mutableFloatStateOf(hsv[1]) }
    var value by remember { mutableFloatStateOf(hsv[2]) }

    val current = Color.hsv(hue, saturation, value)

    PredictiveBackAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("自定义主题色") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(72.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(current),
                )
                PickerSlider("色相", hue, 0f, 360f, { hue = it.roundToTenth() })
                PickerSlider("饱和度", saturation, 0f, 1f, { saturation = it.roundToTenth() })
                PickerSlider("明度", value, 0f, 1f, { value = it.roundToTenth() })
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(current) }) { Text("添加") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

/**
 * One labelled channel of [ColourPickerDialog].
 *
 * Hue is shown as degrees and the other two as percentages, because that is what each slider's range
 * means: 0-360 is a turn around the wheel, 0-1 is a proportion. Printing a hue as a percentage would
 * make 200 degrees read as 200%, which is not a thing.
 */
@Composable
private fun PickerSlider(
    label: String,
    value: Float,
    min: Float,
    max: Float,
    onChange: (Float) -> Unit,
) {
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.labelMedium)
            Text(
                text = if (max > 10f) "${value.roundToInt()}°" else "${(value * 100f).roundToInt()}%",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = min..max,
            // Without a name and a spoken value, all three sliders read as "slider, 50%".
            modifier = Modifier.semantics {
                contentDescription = label
                stateDescription = if (max > 10f) {
                    "${value.roundToInt()}°"
                } else {
                    "${(value * 100f).roundToInt()}%"
                }
            },
        )
    }
}

/** Round to a tenth so dragging a slider does not store a value with a dozen decimals in it. */
private fun Float.roundToTenth(): Float = kotlin.math.round(this * 100f) / 100f

private fun Float.roundToInt(): Int = kotlin.math.round(this).toInt()

/** The platform's own HSV conversion, so the picker and the rest of Android agree on a colour. */
private fun Color.toHsv(): FloatArray = FloatArray(3).also {
    android.graphics.Color.colorToHSV(
        android.graphics.Color.argb(
            (alpha * 255).roundToInt(),
            (red * 255).roundToInt(),
            (green * 255).roundToInt(),
            (blue * 255).roundToInt(),
        ),
        it,
    )
}