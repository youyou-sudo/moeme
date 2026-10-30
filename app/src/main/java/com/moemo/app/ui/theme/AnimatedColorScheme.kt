package com.moemo.app.ui.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

/**
 * The colour scheme the app is currently showing, eased towards [target] whenever it changes.
 *
 * The theme is one of the few things this app lets the user reshape while looking at it — the seed
 * picker and the light/dark switch both sit on the 设置 screen, next to the UI they recolour. Swapping
 * the scheme outright makes the whole app blink from one palette to the other; easing every role
 * across the change turns that blink into the app visibly re-tinting itself, which is the difference
 * between a setting that works and a setting that feels like a repaint.
 *
 * Motion is *effects*, not spatial: colour never overshoots, so the whole crossing runs on the
 * effects spring and cannot bounce.
 *
 * The scheme is carried as a fraction between two whole schemes rather than as one animator per role,
 * which keeps the number of running animations at one no matter how many roles change.
 */
@Composable
fun rememberAnimatedColorScheme(target: ColorScheme): ColorScheme {
    val progress = remember { Animatable(1f) }
    // The two ends of the crossing: `start` is where the next crossing begins, `stop` is the
    // scheme being eased towards.
    //
    // Keeping the *previous* stop separately is what makes the animation run at all: writing the
    // incoming target into the start at the moment the change lands makes both ends the same
    // scheme, and the spec then interpolates a colour with itself. Re-reading the start from the
    // current fraction instead lets an interrupted crossing resume from what is on screen.
    var start by remember { mutableStateOf(target) }
    var stop by remember { mutableStateOf(target) }

    // Effects, not spatial: colour never overshoots. Captured before the effect because
    // `effects()` is composable and the effect body is not.
    val crossing = effects<Float>(MotionSpeed.Slow)

    // Keyed on the target alone, never on the spec: the effect body runs once per change, and a
    // spec key would restart the animation whenever the spec object changed identity.
    LaunchedEffect(target) {
        if (target == stop) return@LaunchedEffect
        start = lerpColorScheme(start, stop, progress.value)
        stop = target
        progress.snapTo(0f)
        progress.animateTo(1f, crossing)
    }

    val fraction = progress.value
    return if (fraction >= 1f) stop else lerpColorScheme(start, stop, fraction)
}

/**
 * One frame of the crossing: every role of [stop] pulled towards [start] by [fraction].
 *
 * Every role is listed rather than only the ones the current screens happen to read, because a role
 * left out of the list would snap while the rest glided — and the roles a screen reads change as the
 * app grows.
 */
private fun lerpColorScheme(start: ColorScheme, stop: ColorScheme, fraction: Float): ColorScheme {
    fun role(from: Color, to: Color) = lerp(from, to, fraction)

    return stop.copy(
        primary = role(start.primary, stop.primary),
        onPrimary = role(start.onPrimary, stop.onPrimary),
        primaryContainer = role(start.primaryContainer, stop.primaryContainer),
        onPrimaryContainer = role(start.onPrimaryContainer, stop.onPrimaryContainer),
        inversePrimary = role(start.inversePrimary, stop.inversePrimary),
        primaryFixed = role(start.primaryFixed, stop.primaryFixed),
        primaryFixedDim = role(start.primaryFixedDim, stop.primaryFixedDim),
        onPrimaryFixed = role(start.onPrimaryFixed, stop.onPrimaryFixed),
        onPrimaryFixedVariant = role(start.onPrimaryFixedVariant, stop.onPrimaryFixedVariant),
        secondary = role(start.secondary, stop.secondary),
        onSecondary = role(start.onSecondary, stop.onSecondary),
        secondaryContainer = role(start.secondaryContainer, stop.secondaryContainer),
        onSecondaryContainer = role(start.onSecondaryContainer, stop.onSecondaryContainer),
        secondaryFixed = role(start.secondaryFixed, stop.secondaryFixed),
        secondaryFixedDim = role(start.secondaryFixedDim, stop.secondaryFixedDim),
        onSecondaryFixed = role(start.onSecondaryFixed, stop.onSecondaryFixed),
        onSecondaryFixedVariant = role(start.onSecondaryFixedVariant, stop.onSecondaryFixedVariant),
        tertiary = role(start.tertiary, stop.tertiary),
        onTertiary = role(start.onTertiary, stop.onTertiary),
        tertiaryContainer = role(start.tertiaryContainer, stop.tertiaryContainer),
        onTertiaryContainer = role(start.onTertiaryContainer, stop.onTertiaryContainer),
        tertiaryFixed = role(start.tertiaryFixed, stop.tertiaryFixed),
        tertiaryFixedDim = role(start.tertiaryFixedDim, stop.tertiaryFixedDim),
        onTertiaryFixed = role(start.onTertiaryFixed, stop.onTertiaryFixed),
        onTertiaryFixedVariant = role(start.onTertiaryFixedVariant, stop.onTertiaryFixedVariant),
        error = role(start.error, stop.error),
        onError = role(start.onError, stop.onError),
        errorContainer = role(start.errorContainer, stop.errorContainer),
        onErrorContainer = role(start.onErrorContainer, stop.onErrorContainer),
        background = role(start.background, stop.background),
        onBackground = role(start.onBackground, stop.onBackground),
        surface = role(start.surface, stop.surface),
        onSurface = role(start.onSurface, stop.onSurface),
        surfaceVariant = role(start.surfaceVariant, stop.surfaceVariant),
        onSurfaceVariant = role(start.onSurfaceVariant, stop.onSurfaceVariant),
        surfaceTint = role(start.surfaceTint, stop.surfaceTint),
        surfaceBright = role(start.surfaceBright, stop.surfaceBright),
        surfaceDim = role(start.surfaceDim, stop.surfaceDim),
        surfaceContainer = role(start.surfaceContainer, stop.surfaceContainer),
        surfaceContainerHigh = role(start.surfaceContainerHigh, stop.surfaceContainerHigh),
        surfaceContainerHighest = role(start.surfaceContainerHighest, stop.surfaceContainerHighest),
        surfaceContainerLow = role(start.surfaceContainerLow, stop.surfaceContainerLow),
        surfaceContainerLowest = role(start.surfaceContainerLowest, stop.surfaceContainerLowest),
        inverseSurface = role(start.inverseSurface, stop.inverseSurface),
        inverseOnSurface = role(start.inverseOnSurface, stop.inverseOnSurface),
        outline = role(start.outline, stop.outline),
        outlineVariant = role(start.outlineVariant, stop.outlineVariant),
        scrim = role(start.scrim, stop.scrim),
    )
}
