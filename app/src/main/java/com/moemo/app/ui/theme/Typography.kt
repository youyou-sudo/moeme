package com.moemo.app.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.font.FontFamily
import com.moemo.app.data.repo.AppFont

/**
 * The platform family each [AppFont] names, or null for [AppFont.DEFAULT].
 *
 * These are the four families the framework itself installs, which is the whole reason the picker
 * offers them: a bundled font file would have to carry CJK coverage to be usable by a Chinese UI,
 * and a Latin-only bundle leaves every Chinese glyph on the fallback anyway while adding megabytes
 * to the APK. Using the system families also means each one is a face the user already chose in
 * their launcher or font settings, rather than a second opinion shipped by this app.
 *
 * DEFAULT deliberately resolves to null rather than to [FontFamily.SansSerif]: null means
 * "leave the style alone", which is what lets the app keep following the *system UI* font when
 * the user changes it. Mapping it to SansSerif would pin the app to Roboto and break that.
 */
internal fun AppFont.fontFamilyOf(): FontFamily? = when (this) {
    AppFont.DEFAULT -> null
    AppFont.SERIF -> FontFamily.Serif
    AppFont.MONOSPACE -> FontFamily.Monospace
    AppFont.CURSIVE -> FontFamily.Cursive
}

/**
 * The app's type scale in [font], leaving every other property of each style alone.
 *
 * Built by rewriting the family on the styles Compose already ships rather than by declaring a
 * scale here, for two reasons. M3 Expressive's styles — its wider display sizes, its tighter
 * tracking — are the app's typography, and re-declaring them would fork them; and only the
 * *family* is what this setting changes, since size, weight and tracking belong to the theme
 * rather than to the user.
 *
 * Every style is listed rather than mapped reflectively: a role added to the scale in a future
 * Compose release has to be opted into here, and that is the point. The alternative silently
 * leaves one role of text in the old face.
 */
@Composable
fun appTypography(font: AppFont): Typography {
    val family = font.fontFamilyOf() ?: return Typography()
    return remember(font, family) { Typography().withFamily(family) }
}

private fun Typography.withFamily(family: FontFamily): Typography = Typography(
    displayLarge = displayLarge.copy(fontFamily = family),
    displayMedium = displayMedium.copy(fontFamily = family),
    displaySmall = displaySmall.copy(fontFamily = family),
    headlineLarge = headlineLarge.copy(fontFamily = family),
    headlineMedium = headlineMedium.copy(fontFamily = family),
    headlineSmall = headlineSmall.copy(fontFamily = family),
    titleLarge = titleLarge.copy(fontFamily = family),
    titleMedium = titleMedium.copy(fontFamily = family),
    titleSmall = titleSmall.copy(fontFamily = family),
    bodyLarge = bodyLarge.copy(fontFamily = family),
    bodyMedium = bodyMedium.copy(fontFamily = family),
    bodySmall = bodySmall.copy(fontFamily = family),
    labelLarge = labelLarge.copy(fontFamily = family),
    labelMedium = labelMedium.copy(fontFamily = family),
    labelSmall = labelSmall.copy(fontFamily = family),
)
