package com.moemo.app.data.repo

import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

@Serializable
enum class ColorMode {
    SYSTEM,
    LIGHT,
    DARK,
}

@Serializable
enum class ThemeVariant {
    TONAL_SPOT,
    EXPRESSIVE,
    VIBRANT,
    MONOCHROME,
}

/**
 * 纯黑模式 — whether dark surfaces go all the way to `#000000`.
 *
 * A separate axis from [ColorMode.DARK] rather than part of it, because the two answer different
 * questions: 深色 says *which* scheme to build, 纯黑 says how far down the tonal ladder the surfaces
 * are allowed to go. A user who wants the wallpaper palette but OLED black has both, and a user who
 * wants plain dark with the usual grey surfaces has only the first.
 */
@Serializable
enum class DarkSurface {
    /** The M3 dark scheme's own tones — never pure black, which is what keeps elevation readable. */
    STANDARD,

    /** AMOLED: every full-bleed surface becomes `#000000`, so an OLED panel switches the pixels off. */
    PURE_BLACK,
}

/**
 * 底栏 — whether the navigation bar sits against the bottom edge or floats above it.
 *
 * [FLOATING] is the app's default because it reads as a layer over the content rather than as
 * furniture bolted to the window, which matters on the sticker grids: a full-width opaque bar
 * swallows the bottom row's worth of stickers on a device with a short screen.
 */
@Serializable
enum class BottomBarStyle {
    FLOATING,
    FIXED,
}

/**
 * 选项卡动效 — how the three top-level destinations exchange places.
 *
 * [SLIDE] keeps the pager's own movement: the page travels with the finger, and a tap animates the
 * page across. [FADE] holds the position still and crossfades the content instead, which is what
 * someone reaches for when the horizontal travel reads as too busy on a dense grid.
 *
 * Both are the same pager — see `SwipeableTabs` in `AppRoot`. The difference is one alpha ramp, so
 * the setting can change the *look* of a switch without ever unmounting a screen, which is the one
 * invariant the pager exists to keep (a disposed grid loses its scroll offset and replays every
 * entrance animation).
 */
@Serializable
enum class TabTransition {
    SLIDE,
    FADE,
}

/**
 * 字体 — the family every piece of text in the app is drawn in.
 *
 * Deliberately a list of the platform's own families rather than bundled font files: CJK coverage is
 * the reason the app ships a CJK UI, and a bundled Latin font would leave every Chinese glyph on the
 * fallback anyway while adding megabytes to the APK. [DEFAULT] is not `SansSerif` but "whatever
 * the system UI font is", which is what `FontFamily.Default` resolves to and what changes when the
 * user changes their system font.
 */
@Serializable
enum class AppFont(
    val label: String,
    /** Sample text the picker shows in this face, so the choice can be judged from the page itself. */
    val sample: String,
) {
    DEFAULT("默认", "Aa 表情"),
    SERIF("衬线", "Aa 表情"),
    MONOSPACE("等宽", "Aa 表情"),
    CURSIVE("手写", "Aa 表情"),
}

/**
 * 文本缩放 — whose text size wins.
 *
 * [SYSTEM] defers to the platform's own font size, which is the accessibility setting a user changes
 * expecting the whole system to move; overriding it behind their back is the kind of thing that gets
 * an app uninstalled. [CUSTOM] is the in-app nudge, and it *multiplies* the platform scale rather
 * than replacing it — see [TextScale].
 */
@Serializable
enum class TextScaleMode {
    SYSTEM,
    CUSTOM,
}

/**
 * The in-app text size, as a multiplier on top of the platform's font scale.
 *
 * The floor is [MIN_FACTOR] rather than 0 because Compose clamps very small font scales to a legible
 * minimum anyway, and a setting that silently does nothing at the bottom of its own travel is worse
 * than one that stops short of it.
 */
object TextScale {

    // The whole range is defined in whole percentage points and only turned into a Float at the edge.
    // Doing it the other way round is the trap: 0.45f / 0.05f is 8.9999998, so a step count computed by
    // dividing the floats truncates to 8 and the top of the range becomes unreachable — the slider
    // stops one notch short of its own maximum and 130% can never be stored.
    private const val MIN_PERCENT = 85
    private const val MAX_PERCENT = 130
    private const val STEP_PERCENT = 5

    const val MIN_FACTOR = 0.85f
    const val MAX_FACTOR = 1.30f
    const val DEFAULT_FACTOR = 1.00f

    /** The intermediate stops a discrete slider needs for the range above (10 positions, so 8). */
    val STEPS: Int = (MAX_PERCENT - MIN_PERCENT) / STEP_PERCENT - 1

    fun clamp(factor: Float): Float = factor.coerceIn(MIN_FACTOR, MAX_FACTOR)

    /** Rounded to the step grid, so a dragged slider cannot store a value the picker cannot show. */
    fun snap(factor: Float): Float {
        val percent = (clamp(factor) * 100f).roundToInt()
        val steps = ((percent - MIN_PERCENT).toFloat() / STEP_PERCENT).roundToInt()
        val snapped = (MIN_PERCENT + steps * STEP_PERCENT).coerceIn(MIN_PERCENT, MAX_PERCENT)
        return snapped / 100f
    }

    fun percent(factor: Float): Int = (snap(factor) * 100f).roundToInt()
}

data class ThemeSettings(
    val seed: Long = DEFAULT_SEED,
    val variant: ThemeVariant = ThemeVariant.TONAL_SPOT,
    val colorMode: ColorMode = ColorMode.SYSTEM,
    /** 系统壁纸取色 — take the palette from the system wallpaper instead of [seed]. */
    val dynamicColor: Boolean = false,
    val darkSurface: DarkSurface = DarkSurface.STANDARD,
    val bottomBarStyle: BottomBarStyle = BottomBarStyle.FLOATING,
    val tabTransition: TabTransition = TabTransition.SLIDE,
    val font: AppFont = AppFont.DEFAULT,
    val textScaleMode: TextScaleMode = TextScaleMode.SYSTEM,
    val textScale: Float = TextScale.DEFAULT_FACTOR,
    /**
     * Colours the user mixed by hand, offered after the built-in [SEED_PRESETS].
     *
     * Kept rather than replacing the preset list, because the presets are the app's opinion and a
     * palette someone tuned to their own wallpapers is not that. Capped at [MAX_CUSTOM_SEEDS] so the
     * swatch row cannot grow into a wall of circles — the oldest entry falls off the end.
     */
    val customSeeds: List<Long> = emptyList(),
) {
    companion object {
        /** 堇紫 — the app's original default seed. */
        const val DEFAULT_SEED: Long = 0xFF6750A4

        /**
         * How many hand-mixed colours to keep.
         *
         * Eight is a full second row under [SEED_PRESETS] on a narrow phone. Beyond that the picker
         * stops being a row of swatches and starts being a gallery, and the presets that most people
         * pick from have been pushed off the end of it.
         */
        const val MAX_CUSTOM_SEEDS = 8
    }
}

data class SeedPreset(val label: String, val seed: Long)

val SEED_PRESETS = listOf(
    SeedPreset("堇紫", 0xFF6750A4),
    SeedPreset("青碧", 0xFF006A6A),
    SeedPreset("绯樱", 0xFF8B4585),
    SeedPreset("苔绿", 0xFF4C662B),
    SeedPreset("琥珀", 0xFF8B5000),
    SeedPreset("靛蓝", 0xFF415F91),
    SeedPreset("珊瑚", 0xFFB5593C),
    SeedPreset("暮紫", 0xFF6B4E9B),
)
