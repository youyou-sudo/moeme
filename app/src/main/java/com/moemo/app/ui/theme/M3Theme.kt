package com.moemo.app.ui.theme

import android.content.Context
import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import com.materialkolor.hct.Hct
import com.materialkolor.dynamiccolor.DynamicScheme
import com.materialkolor.scheme.SchemeExpressive
import com.materialkolor.scheme.SchemeMonochrome
import com.materialkolor.scheme.SchemeTonalSpot
import com.materialkolor.scheme.SchemeVibrant
import com.materialkolor.dynamiccolor.Variant
import androidx.compose.ui.graphics.lerp
import com.moemo.app.data.repo.DarkSurface
import com.moemo.app.data.repo.ThemeSettings
import com.moemo.app.data.repo.ThemeVariant

private const val CONTRAST = 0.0

/** 系统壁纸取色 reads the framework's Monet palette, which only exists on Android 12 and up. */
val supportsDynamicColor: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

fun ThemeVariant.toVariant(): Variant = when (this) {
    ThemeVariant.TONAL_SPOT -> Variant.TONAL_SPOT
    ThemeVariant.EXPRESSIVE -> Variant.EXPRESSIVE
    ThemeVariant.VIBRANT -> Variant.VIBRANT
    ThemeVariant.MONOCHROME -> Variant.MONOCHROME
}

private fun dynamicScheme(seed: Long, variant: Variant, dark: Boolean): DynamicScheme {
    val source = Hct.fromInt(seed.toInt())
    return when (variant) {
        Variant.VIBRANT -> SchemeVibrant(source, dark, CONTRAST)
        Variant.EXPRESSIVE -> SchemeExpressive(source, dark, CONTRAST)
        Variant.MONOCHROME -> SchemeMonochrome(source, dark, CONTRAST)
        else -> SchemeTonalSpot(source, dark, CONTRAST)
    }
}

/**
 * Resolves the scheme for [settings]: the system wallpaper palette when 系统壁纸取色 is on,
 * otherwise the M3 scheme built from the stored seed and variant.
 *
 * 配色风格 does not apply to the wallpaper palette, so [ThemeSettings.variant] is ignored there.
 */
fun colorSchemeFor(context: Context, settings: ThemeSettings, dark: Boolean): ColorScheme {
    val base = if (settings.dynamicColor && supportsDynamicColor) {
        // A ROM without the system_* colour resources throws; fall back to the seed palette.
        val wallpaper = runCatching {
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }.getOrNull()
        wallpaper ?: colorSchemeFor(settings.seed, settings.variant, dark)
    } else {
        colorSchemeFor(settings.seed, settings.variant, dark)
    }

    // Only in dark. AMOLED black is a statement about an OLED panel's off-state, and in light mode
    // no pixels are being switched off, so applying it there would only be a dark app with a light
    // label. Applied as a pass over the finished scheme rather than as an input to the seed, so it
    // holds for the wallpaper palette too: asking for both gets both.
    return if (dark && settings.darkSurface == DarkSurface.PURE_BLACK) base.pressedTowardBlack() else base
}

/**
 * Builds a Compose [ColorScheme] from a seed color and M3 [Variant], mirroring the role set the
 * previous web implementation exported as `--md-*` custom properties.
 */
fun colorSchemeFor(seed: Long, variant: ThemeVariant, dark: Boolean): ColorScheme {
    val s = dynamicScheme(seed, variant.toVariant(), dark)
    val c: (Int) -> Color = { Color(it) }
    return if (dark) {
        darkColorScheme(
            primary = c(s.primary),
            onPrimary = c(s.onPrimary),
            primaryContainer = c(s.primaryContainer),
            onPrimaryContainer = c(s.onPrimaryContainer),
            inversePrimary = c(s.inversePrimary),
            primaryFixed = c(s.primaryFixed),
            primaryFixedDim = c(s.primaryFixedDim),
            onPrimaryFixed = c(s.onPrimaryFixed),
            onPrimaryFixedVariant = c(s.onPrimaryFixedVariant),
            secondary = c(s.secondary),
            onSecondary = c(s.onSecondary),
            secondaryContainer = c(s.secondaryContainer),
            onSecondaryContainer = c(s.onSecondaryContainer),
            secondaryFixed = c(s.secondaryFixed),
            secondaryFixedDim = c(s.secondaryFixedDim),
            onSecondaryFixed = c(s.onSecondaryFixed),
            onSecondaryFixedVariant = c(s.onSecondaryFixedVariant),
            tertiary = c(s.tertiary),
            onTertiary = c(s.onTertiary),
            tertiaryContainer = c(s.tertiaryContainer),
            onTertiaryContainer = c(s.onTertiaryContainer),
            tertiaryFixed = c(s.tertiaryFixed),
            tertiaryFixedDim = c(s.tertiaryFixedDim),
            onTertiaryFixed = c(s.onTertiaryFixed),
            onTertiaryFixedVariant = c(s.onTertiaryFixedVariant),
            error = c(s.error),
            onError = c(s.onError),
            errorContainer = c(s.errorContainer),
            onErrorContainer = c(s.onErrorContainer),
            background = c(s.background),
            onBackground = c(s.onBackground),
            surface = c(s.surface),
            onSurface = c(s.onSurface),
            surfaceVariant = c(s.surfaceVariant),
            onSurfaceVariant = c(s.onSurfaceVariant),
            surfaceTint = c(s.surfaceTint),
            surfaceBright = c(s.surfaceBright),
            surfaceDim = c(s.surfaceDim),
            surfaceContainer = c(s.surfaceContainer),
            surfaceContainerHigh = c(s.surfaceContainerHigh),
            surfaceContainerHighest = c(s.surfaceContainerHighest),
            surfaceContainerLow = c(s.surfaceContainerLow),
            surfaceContainerLowest = c(s.surfaceContainerLowest),
            inverseSurface = c(s.inverseSurface),
            inverseOnSurface = c(s.inverseOnSurface),
            outline = c(s.outline),
            outlineVariant = c(s.outlineVariant),
            scrim = c(s.scrim),
        )
    } else {
        lightColorScheme(
            primary = c(s.primary),
            onPrimary = c(s.onPrimary),
            primaryContainer = c(s.primaryContainer),
            onPrimaryContainer = c(s.onPrimaryContainer),
            inversePrimary = c(s.inversePrimary),
            primaryFixed = c(s.primaryFixed),
            primaryFixedDim = c(s.primaryFixedDim),
            onPrimaryFixed = c(s.onPrimaryFixed),
            onPrimaryFixedVariant = c(s.onPrimaryFixedVariant),
            secondary = c(s.secondary),
            onSecondary = c(s.onSecondary),
            secondaryContainer = c(s.secondaryContainer),
            onSecondaryContainer = c(s.onSecondaryContainer),
            secondaryFixed = c(s.secondaryFixed),
            secondaryFixedDim = c(s.secondaryFixedDim),
            onSecondaryFixed = c(s.onSecondaryFixed),
            onSecondaryFixedVariant = c(s.onSecondaryFixedVariant),
            tertiary = c(s.tertiary),
            onTertiary = c(s.onTertiary),
            tertiaryContainer = c(s.tertiaryContainer),
            onTertiaryContainer = c(s.onTertiaryContainer),
            tertiaryFixed = c(s.tertiaryFixed),
            tertiaryFixedDim = c(s.tertiaryFixedDim),
            onTertiaryFixed = c(s.onTertiaryFixed),
            onTertiaryFixedVariant = c(s.onTertiaryFixedVariant),
            error = c(s.error),
            onError = c(s.onError),
            errorContainer = c(s.errorContainer),
            onErrorContainer = c(s.onErrorContainer),
            background = c(s.background),
            onBackground = c(s.onBackground),
            surface = c(s.surface),
            onSurface = c(s.onSurface),
            surfaceVariant = c(s.surfaceVariant),
            onSurfaceVariant = c(s.onSurfaceVariant),
            surfaceTint = c(s.surfaceTint),
            surfaceBright = c(s.surfaceBright),
            surfaceDim = c(s.surfaceDim),
            surfaceContainer = c(s.surfaceContainer),
            surfaceContainerHigh = c(s.surfaceContainerHigh),
            surfaceContainerHighest = c(s.surfaceContainerHighest),
            surfaceContainerLow = c(s.surfaceContainerLow),
            surfaceContainerLowest = c(s.surfaceContainerLowest),
            inverseSurface = c(s.inverseSurface),
            inverseOnSurface = c(s.inverseOnSurface),
            outline = c(s.outline),
            outlineVariant = c(s.outlineVariant),
            scrim = c(s.scrim),
        )
    }
}
// ---------------------------------------------------------------------------------------------
// AMOLED black.
//
// Applied as a compression of the surface ladder rather than as a per-role constant, because M3's
// dark scheme deliberately never reaches black: its surface roles are steps on a tonal ramp, and the
// gap between two steps is what tells you one card is above another. On an OLED panel that is wrong
// twice over — the darkest step still lights pixels, and it lights the largest surface in the app.
// So the roles that fill the screen go to black outright, while the container roles keep their
// relative order: each is mixed back toward the black by its own fraction, so a card still reads as
// a card and still reads as distinct from the card above it.
//
// Text roles are deliberately untouched. onSurface is already near white and this transform cannot
// make it darker, so contrast is not what is being traded away here — power draw is.
//
// The fractions are hand-set. They express an ordering rather than a formula, and M3 publishes no
// token for a compressed ramp to read them from.
// ---------------------------------------------------------------------------------------------

/** The off-state: an OLED panel drawing this colour draws no power at all. */
private val AMOLED_BLACK = Color(0xFF000000)

private fun ColorScheme.pressedTowardBlack(): ColorScheme = copy(
    background = AMOLED_BLACK,
    surface = AMOLED_BLACK,
    surfaceDim = AMOLED_BLACK,
    surfaceContainerLowest = AMOLED_BLACK,
        surfaceContainerLow = surfaceContainerLow.towardBlack(0.12f),
        surfaceContainer = surfaceContainer.towardBlack(0.20f),
        surfaceContainerHigh = surfaceContainerHigh.towardBlack(0.30f),
        surfaceContainerHighest = surfaceContainerHighest.towardBlack(0.40f),
        surfaceBright = surfaceBright.towardBlack(0.50f),
        surfaceVariant = surfaceVariant.towardBlack(0.24f),
)

/** [fraction] of this colour over black: 0 is off, 1 is unchanged. */
private fun Color.towardBlack(fraction: Float): Color = lerp(AMOLED_BLACK, this, fraction)

