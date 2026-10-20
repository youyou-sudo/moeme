package com.moemo.app.ui.theme

import android.app.Activity
import android.animation.ValueAnimator
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import com.moemo.app.data.repo.AppFont
import com.moemo.app.data.repo.BottomBarStyle
import com.moemo.app.data.repo.DarkSurface
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moemo.app.AppContainer
import com.moemo.app.data.repo.ColorMode
import com.moemo.app.data.repo.SettingsRepository
import com.moemo.app.data.repo.TabTransition
import com.moemo.app.data.repo.TextScaleMode
import com.moemo.app.data.repo.ThemeSettings
import com.moemo.app.data.repo.ThemeVariant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

class ThemeController internal constructor(
    val settings: ThemeSettings,
    val dark: Boolean,
    private val scope: CoroutineScope,
    private val repo: SettingsRepository,
) {
    fun setSeed(seed: Long) {
        scope.launch { repo.setSeed(seed) }
    }

    fun setVariant(variant: ThemeVariant) {
        scope.launch { repo.setVariant(variant) }
    }

    fun setColorMode(mode: ColorMode) {
        scope.launch { repo.setColorMode(mode) }
    }

    fun setDynamicColor(enabled: Boolean) {
        scope.launch { repo.setDynamicColor(enabled) }
    }

    fun setDarkSurface(surface: DarkSurface) {
        scope.launch { repo.setDarkSurface(surface) }
    }

    fun setBottomBarStyle(style: BottomBarStyle) {
        scope.launch { repo.setBottomBarStyle(style) }
    }

    fun setTabTransition(transition: TabTransition) {
        scope.launch { repo.setTabTransition(transition) }
    }

    fun setFont(font: AppFont) {
        scope.launch { repo.setFont(font) }
    }

    fun setTextScaleMode(mode: TextScaleMode) {
        scope.launch { repo.setTextScaleMode(mode) }
    }

    fun setTextScale(factor: Float) {
        scope.launch { repo.setTextScale(factor) }
    }
}

val LocalThemeController = staticCompositionLocalOf<ThemeController> {
    error("ThemeController is not available outside MoemoTheme")
}

@Composable
fun MoemoTheme(container: AppContainer, content: @Composable () -> Unit) {
    val settings by container.settings.theme.collectAsStateWithLifecycle(initialValue = ThemeSettings())
    val context = LocalContext.current

    val dark = when (settings.colorMode) {
        ColorMode.SYSTEM -> isSystemInDarkTheme()
        ColorMode.LIGHT -> false
        ColorMode.DARK -> true
    }

    val colorScheme = remember(context, settings, dark) {
        colorSchemeFor(context, settings, dark)
    }

    val scope = rememberCoroutineScope()
    val controller = remember(settings, dark, scope) {
        ThemeController(settings, dark, scope, container.settings)
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }

    // The platform's own "remove animations" setting, which may be flipped while the app runs
    // (Developer options, a reduced-motion shortcut). `areAnimatorsEnabled` needs API 26, so older
    // devices are treated as animating.
    val reduceMotion = remember(view) {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !ValueAnimator.areAnimatorsEnabled()
    }

    // 文本缩放: a multiplier on the platform's own font scale rather than a replacement for it.
    // The user who needs bigger text has almost always already raised the system size — this is the
    // nudge for the in-between cases (85% to 130% here), and replacing the platform scale outright
    // would leave a user at 130% system font looking at 85% app text because they once touched this
    // slider. Only the font scale is moved; `density` is untouched, so no layout changes size.
    val baseDensity = LocalDensity.current
    val density = if (settings.textScaleMode == TextScaleMode.CUSTOM) {
        Density(density = baseDensity.density, fontScale = baseDensity.fontScale * settings.textScale)
    } else {
        baseDensity
    }

    CompositionLocalProvider(
        LocalThemeController provides controller,
        LocalReduceMotion provides reduceMotion,
        LocalDensity provides density,
    ) {
        MoemoMaterialTheme(
            colorScheme = colorScheme,
            typography = appTypography(settings.font),
            content = content,
        )
    }
}

/**
 * A thin wrapper rather than a direct [MaterialTheme] call, for one reason: the animated scheme is a
 * per-frame read, and reading it here keeps that read inside this scope. Reading it in [MoemoTheme]
 * would re-execute the screen's theme entry point on every frame of a colour crossing.
 *
 * It is also where the app picks its **motion scheme**. M3 asks for this decision to be made once,
 * at the product level. [MaterialExpressiveTheme] with no explicit scheme installs the expressive
 * one, so every Material component that moves reads it — and so does every custom component, through
 * [spatial] and [effects], which resolve `MaterialTheme.motionScheme`. One scheme, one tempo, and no
 * second copy of the constants to drift.
 *
 */
@Composable
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun MoemoMaterialTheme(
    colorScheme: ColorScheme,
    typography: Typography,
    content: @Composable () -> Unit,
) {
    val animated = rememberAnimatedColorScheme(colorScheme)
    MaterialExpressiveTheme(
        colorScheme = animated,
        typography = typography,
        content = content,
    )
}
