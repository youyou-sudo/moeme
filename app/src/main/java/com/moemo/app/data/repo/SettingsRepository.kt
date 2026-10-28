package com.moemo.app.data.repo

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.moemo.app.media.FillFormat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "moemo_settings")

/**
 * Resolves a stored enum name against its current entries, or null when the name is absent or stale.
 *
 * Every appearance setting is persisted as a name rather than an ordinal, so the two failure modes
 * are a value written by a future build and one written by a past one whose entry has since been
 * renamed or deleted. Both have to resolve to the same answer — the default — and neither may throw,
 * because a single unknown byte would take the whole settings screen down with it.
 *
 * Matching on [Enum.name] rather than going through `valueOf` is what makes the second case
 * actually a miss: `valueOf` matches the constant's name exactly, so this is the same rule stated
 * once instead of seven times, with the `runCatching` the older keys reach for left out of it.
 */
private inline fun <reified T : Enum<T>> storedEnum(entries: List<T>, stored: String?): T? =
    stored?.let { name -> entries.firstOrNull { it.name == name } }

data class SaveSettings(
    val relativeDir: String = DEFAULT_DIR,
    val treeUri: String? = null,
    /** Format written by a fill (装填); downloads always keep the sticker's own format. */
    val fillFormat: FillFormat = FillFormat.DEFAULT,
) {
    companion object {
        const val DEFAULT_DIR = "DCIM/moemo"
    }
}

data class WindowBounds(val x: Int, val y: Int, val width: Int, val height: Int)

data class OverlaySettings(
    val enabled: Boolean = false,
    val hideBallOnWindowOpen: Boolean = true,
    /** 贴边时把悬浮球收成一半露在屏幕外，悬浮窗关闭并且悬浮球闲置两秒后自动收起。 */
    val edgeHalfHide: Boolean = true,
    val ballSizeDp: Int = DEFAULT_BALL_SIZE_DP,
    val ballCornerRadiusDp: Int = DEFAULT_BALL_CORNER_DP,
    val ballImagePath: String? = null,
    val windowBounds: WindowBounds? = null,
) {
    companion object {
        const val DEFAULT_BALL_SIZE_DP = 56

        /**
         * How small the ball may be drawn. The touch target is the ball's window, which stays at
         * Material's 48dp minimum on its own (see the overlay's BALL_TOUCH_TARGET_DP).
         */
        const val MIN_BALL_SIZE_DP = 24
        const val MAX_BALL_SIZE_DP = 120
        const val DEFAULT_BALL_CORNER_DP = 0
        const val MIN_BALL_CORNER_DP = 0
        const val MAX_BALL_CORNER_DP = 60

        fun clampBallSize(dp: Int) = dp.coerceIn(MIN_BALL_SIZE_DP, MAX_BALL_SIZE_DP)

        fun clampBallCorner(dp: Int) = dp.coerceIn(MIN_BALL_CORNER_DP, MAX_BALL_CORNER_DP)
    }
}

/**
 * 每行图片数量，[MIN_COLUMNS]..[MAX_COLUMNS] 之间每一档都可选，不跳档。
 *
 * 早先只允许奇数（3/5/7/9），好处是屏幕正中永远落在中间那一列上；现在改成逐档可选，
 * 偶数行在正中会留一条缝——这是让每一档都能直接选中的代价，不是疏忽。
 */
data class GridSettings(
    val columns: Int = DEFAULT_COLUMNS,
) {
    companion object {
        const val DEFAULT_COLUMNS = 4
        const val MIN_COLUMNS = 1
        const val MAX_COLUMNS = 9

        /** 范围外的值（旧数据、手改的 preferences、将来的越界写入）吸附到最近的一端。 */
        fun clampColumns(columns: Int): Int = columns.coerceIn(MIN_COLUMNS, MAX_COLUMNS)
    }
}

/**
 * The stored custom-seed list, or nothing when the key is absent or holds nothing usable.
 *
 * Parsed leniently on purpose: this is one comma-separated string in a preferences file that a
 * restored backup, a hand edit or an older build may all have written, and a colour picker being
 * unreachable because of one stray character in it would be a wildly disproportionate failure.
 * Entries that do not parse are dropped rather than thrown on.
 */
internal fun String?.toSeeds(): List<Long> = this
    ?.split(',')
    ?.mapNotNull { it.trim().toLongOrNull() }
    ?.filter { it in 1..0xFFFFFFFFL }
    ?.take(ThemeSettings.MAX_CUSTOM_SEEDS)
    ?.distinct()
    ?: emptyList()
class SettingsRepository(private val context: Context) {

    private object Keys {
        val SEED = longPreferencesKey("theme.seed")
        val VARIANT = stringPreferencesKey("theme.variant")
        val COLOR_MODE = stringPreferencesKey("theme.colorMode")
        val DYNAMIC_COLOR = booleanPreferencesKey("theme.dynamicColor")
        val DARK_SURFACE = stringPreferencesKey("theme.darkSurface")
        val BOTTOM_BAR_STYLE = stringPreferencesKey("theme.bottomBarStyle")
        val TAB_TRANSITION = stringPreferencesKey("theme.tabTransition")
        val FONT = stringPreferencesKey("theme.font")
        val TEXT_SCALE_MODE = stringPreferencesKey("theme.textScaleMode")
        val TEXT_SCALE = floatPreferencesKey("theme.textScale")
        val CUSTOM_SEEDS = stringPreferencesKey("theme.customSeeds")
        val LEGACY_MIGRATED = booleanPreferencesKey("legacy.migrated")
        val TRANSCODE_VERSION = intPreferencesKey("media.transcodeVersion")

        val SAVE_DIR = stringPreferencesKey("save.relativeDir")
        val SAVE_TREE_URI = stringPreferencesKey("save.treeUri")
        val SAVE_FILL_FORMAT = stringPreferencesKey("save.fillFormat")
        val LOAD_LAST_REFS = stringPreferencesKey("load.lastRefs")

        val OVERLAY_ENABLED = booleanPreferencesKey("overlay.enabled")
        val OVERLAY_HIDE_BALL = booleanPreferencesKey("overlay.hideBallOnWindowOpen")
        val OVERLAY_EDGE_HALF_HIDE = booleanPreferencesKey("overlay.edgeHalfHide")
        val OVERLAY_BALL_SIZE = intPreferencesKey("overlay.ballSizeDp")
        val OVERLAY_BALL_CORNER = intPreferencesKey("overlay.ballCornerRadiusDp")
        val OVERLAY_BALL_IMAGE = stringPreferencesKey("overlay.ballImagePath")
        val OVERLAY_WINDOW_X = intPreferencesKey("overlay.window.x")
        val OVERLAY_WINDOW_Y = intPreferencesKey("overlay.window.y")
        val OVERLAY_WINDOW_W = intPreferencesKey("overlay.window.width")
        val OVERLAY_WINDOW_H = intPreferencesKey("overlay.window.height")

        val GRID_COLUMNS = intPreferencesKey("grid.columns")
    }

    // region theme

    val theme: Flow<ThemeSettings> = context.settingsDataStore.data.map { prefs ->
        ThemeSettings(
            seed = prefs[Keys.SEED] ?: ThemeSettings.DEFAULT_SEED,
            variant = storedEnum(ThemeVariant.entries, prefs[Keys.VARIANT]) ?: ThemeVariant.TONAL_SPOT,
            colorMode = storedEnum(ColorMode.entries, prefs[Keys.COLOR_MODE]) ?: ColorMode.SYSTEM,
            dynamicColor = prefs[Keys.DYNAMIC_COLOR] ?: false,
            darkSurface = storedEnum(DarkSurface.entries, prefs[Keys.DARK_SURFACE]) ?: DarkSurface.STANDARD,
            bottomBarStyle =
                storedEnum(BottomBarStyle.entries, prefs[Keys.BOTTOM_BAR_STYLE]) ?: BottomBarStyle.FLOATING,
            tabTransition =
                storedEnum(TabTransition.entries, prefs[Keys.TAB_TRANSITION]) ?: TabTransition.SLIDE,
            font = storedEnum(AppFont.entries, prefs[Keys.FONT]) ?: AppFont.DEFAULT,
            textScaleMode =
                storedEnum(TextScaleMode.entries, prefs[Keys.TEXT_SCALE_MODE]) ?: TextScaleMode.SYSTEM,
            // Snapped on the way in as well as on the way out: a value written by an older build (or
            // edited in the datastore file by hand) outside the step grid would otherwise render a
            // size the picker has no position for.
            textScale = prefs[Keys.TEXT_SCALE]?.let { TextScale.snap(it) } ?: TextScale.DEFAULT_FACTOR,
            customSeeds = prefs[Keys.CUSTOM_SEEDS].toSeeds(),
        )
    }

    /**
     * Adds a hand-mixed colour, keeping the most recent [ThemeSettings.MAX_CUSTOM_SEEDS] and refusing
     * duplicates.
     *
     * Refusing duplicates is what stops the row filling with eight copies of a colour by tapping the
     * add tile twice, and the cap takes from the *end* of the list rather than refusing the new entry:
     * the colour someone just mixed is the one they are looking at, so it is the one that stays.
     */
    suspend fun addCustomSeed(seed: Long) = context.settingsDataStore.edit { prefs ->
        val current = prefs[Keys.CUSTOM_SEEDS].toSeeds()
        val next = (listOf(seed) + current.filter { it != seed }).take(ThemeSettings.MAX_CUSTOM_SEEDS)
        if (next.isEmpty()) prefs.remove(Keys.CUSTOM_SEEDS) else prefs[Keys.CUSTOM_SEEDS] = next.joinToString(",")
    }

    /** Choosing a fixed seed also leaves 系统壁纸取色, so the two colour sources stay exclusive. */
    suspend fun setSeed(seed: Long) = context.settingsDataStore.edit {
        it[Keys.SEED] = seed
        it[Keys.DYNAMIC_COLOR] = false
    }

    suspend fun setDynamicColor(enabled: Boolean) =
        context.settingsDataStore.edit { it[Keys.DYNAMIC_COLOR] = enabled }

    suspend fun setVariant(variant: ThemeVariant) =
        context.settingsDataStore.edit { it[Keys.VARIANT] = variant.name }

    suspend fun setColorMode(mode: ColorMode) =
        context.settingsDataStore.edit { it[Keys.COLOR_MODE] = mode.name }

    suspend fun setDarkSurface(surface: DarkSurface) =
        context.settingsDataStore.edit { it[Keys.DARK_SURFACE] = surface.name }

    suspend fun setBottomBarStyle(style: BottomBarStyle) =
        context.settingsDataStore.edit { it[Keys.BOTTOM_BAR_STYLE] = style.name }

    suspend fun setTabTransition(transition: TabTransition) =
        context.settingsDataStore.edit { it[Keys.TAB_TRANSITION] = transition.name }

    suspend fun setFont(font: AppFont) =
        context.settingsDataStore.edit { it[Keys.FONT] = font.name }

    /**
     * Switching to 自定义 arms the override; switching back to 跟随系统 releases it.
     *
     * The stored factor is deliberately *not* cleared, so a user who nudges the size, goes back to
     * following the system, and returns finds the size they had chosen still there. Which of the two
     * is in charge is [TextScaleMode]; the factor is only ever read when it says [TextScaleMode.CUSTOM].
     */
    suspend fun setTextScaleMode(mode: TextScaleMode) =
        context.settingsDataStore.edit { it[Keys.TEXT_SCALE_MODE] = mode.name }

    suspend fun setTextScale(factor: Float) =
        context.settingsDataStore.edit { it[Keys.TEXT_SCALE] = TextScale.snap(factor) }

    /**
     * Restores every appearance-related preference to its declared default in one atomic edit.
     *
     * Removing the keys is deliberate: the read path already owns the defaults, so a future change
     * to a default cannot leave this reset action writing an older value. The grid lives in a
     * separate settings stream but is part of the same 外观 page, so it is included here as well.
     */
    suspend fun resetAppearanceSettings() = context.settingsDataStore.edit { prefs ->
        prefs.remove(Keys.SEED)
        prefs.remove(Keys.VARIANT)
        prefs.remove(Keys.COLOR_MODE)
        prefs.remove(Keys.DYNAMIC_COLOR)
        prefs.remove(Keys.DARK_SURFACE)
        prefs.remove(Keys.BOTTOM_BAR_STYLE)
        prefs.remove(Keys.TAB_TRANSITION)
        prefs.remove(Keys.FONT)
        prefs.remove(Keys.TEXT_SCALE_MODE)
        prefs.remove(Keys.TEXT_SCALE)
        prefs.remove(Keys.CUSTOM_SEEDS)
        prefs.remove(Keys.GRID_COLUMNS)
    }

    // endregion

    // region save target

    val save: Flow<SaveSettings> = context.settingsDataStore.data.map { prefs ->
        SaveSettings(
            relativeDir = prefs[Keys.SAVE_DIR] ?: SaveSettings.DEFAULT_DIR,
            treeUri = prefs[Keys.SAVE_TREE_URI],
            fillFormat = FillFormat.fromStored(prefs[Keys.SAVE_FILL_FORMAT]),
        )
    }

    suspend fun setSaveDir(relativeDir: String) =
        context.settingsDataStore.edit { it[Keys.SAVE_DIR] = relativeDir }

    suspend fun setSaveTreeUri(treeUri: String?) = context.settingsDataStore.edit { prefs ->
        if (treeUri == null) prefs.remove(Keys.SAVE_TREE_URI) else prefs[Keys.SAVE_TREE_URI] = treeUri
    }

    /** Chooses the format a fill writes, from the floating window's caption button. */
    suspend fun setFillFormat(format: FillFormat) = context.settingsDataStore.edit { prefs ->
        prefs[Keys.SAVE_FILL_FORMAT] = format.name
    }

    /** File references written by the most recent 装填 (Load), so the next load can replace them. */
    val lastLoadRefs: Flow<List<String>> = context.settingsDataStore.data.map { prefs ->
        prefs[Keys.LOAD_LAST_REFS]?.split('\n')?.filter { it.isNotBlank() } ?: emptyList()
    }

    suspend fun setLastLoadRefs(refs: List<String>) = context.settingsDataStore.edit { prefs ->
        if (refs.isEmpty()) prefs.remove(Keys.LOAD_LAST_REFS) else prefs[Keys.LOAD_LAST_REFS] = refs.joinToString("\n")
    }

    // endregion

    // region overlay

    val overlay: Flow<OverlaySettings> = context.settingsDataStore.data.map { prefs ->
        val bounds = if (prefs[Keys.OVERLAY_WINDOW_W] != null && prefs[Keys.OVERLAY_WINDOW_H] != null) {
            WindowBounds(
                x = prefs[Keys.OVERLAY_WINDOW_X] ?: 0,
                y = prefs[Keys.OVERLAY_WINDOW_Y] ?: 0,
                width = prefs[Keys.OVERLAY_WINDOW_W] ?: 0,
                height = prefs[Keys.OVERLAY_WINDOW_H] ?: 0,
            )
        } else {
            null
        }
        OverlaySettings(
            enabled = prefs[Keys.OVERLAY_ENABLED] ?: false,
            hideBallOnWindowOpen = prefs[Keys.OVERLAY_HIDE_BALL] ?: true,
            edgeHalfHide = prefs[Keys.OVERLAY_EDGE_HALF_HIDE] ?: true,
            ballSizeDp = OverlaySettings.clampBallSize(prefs[Keys.OVERLAY_BALL_SIZE] ?: OverlaySettings.DEFAULT_BALL_SIZE_DP),
            ballCornerRadiusDp = OverlaySettings.clampBallCorner(
                prefs[Keys.OVERLAY_BALL_CORNER] ?: OverlaySettings.DEFAULT_BALL_CORNER_DP,
            ),
            ballImagePath = prefs[Keys.OVERLAY_BALL_IMAGE],
            windowBounds = bounds,
        )
    }

    suspend fun setOverlayEnabled(enabled: Boolean) =
        context.settingsDataStore.edit { it[Keys.OVERLAY_ENABLED] = enabled }

    suspend fun setHideBallOnWindowOpen(hide: Boolean) =
        context.settingsDataStore.edit { it[Keys.OVERLAY_HIDE_BALL] = hide }

    suspend fun setEdgeHalfHide(enabled: Boolean) =
        context.settingsDataStore.edit { it[Keys.OVERLAY_EDGE_HALF_HIDE] = enabled }

    suspend fun setBallSizeDp(dp: Int) =
        context.settingsDataStore.edit { it[Keys.OVERLAY_BALL_SIZE] = OverlaySettings.clampBallSize(dp) }

    suspend fun setBallCornerRadiusDp(dp: Int) =
        context.settingsDataStore.edit { it[Keys.OVERLAY_BALL_CORNER] = OverlaySettings.clampBallCorner(dp) }

    suspend fun setBallImagePath(path: String?) = context.settingsDataStore.edit { prefs ->
        if (path == null) prefs.remove(Keys.OVERLAY_BALL_IMAGE) else prefs[Keys.OVERLAY_BALL_IMAGE] = path
    }

    suspend fun setWindowBounds(bounds: WindowBounds) = context.settingsDataStore.edit { prefs ->
        prefs[Keys.OVERLAY_WINDOW_X] = bounds.x
        prefs[Keys.OVERLAY_WINDOW_Y] = bounds.y
        prefs[Keys.OVERLAY_WINDOW_W] = bounds.width
        prefs[Keys.OVERLAY_WINDOW_H] = bounds.height
    }

    // endregion

    // region grid

    val grid: Flow<GridSettings> = context.settingsDataStore.data.map { prefs ->
        GridSettings(
            columns = GridSettings.clampColumns(prefs[Keys.GRID_COLUMNS] ?: GridSettings.DEFAULT_COLUMNS),
        )
    }

    suspend fun setGridColumns(columns: Int) =
        context.settingsDataStore.edit { it[Keys.GRID_COLUMNS] = GridSettings.clampColumns(columns) }

    // endregion

    // region legacy

    val legacyMigrated: Flow<Boolean> =
        context.settingsDataStore.data.map { it[Keys.LEGACY_MIGRATED] == true }

    suspend fun setLegacyMigrated() = context.settingsDataStore.edit { it[Keys.LEGACY_MIGRATED] = true }

    // endregion

    // region transcode

    /** Version of the animated-image encoder whose copies are currently on disk. */
    val transcodeVersion: Flow<Int> =
        context.settingsDataStore.data.map { it[Keys.TRANSCODE_VERSION] ?: 0 }

    suspend fun setTranscodeVersion(version: Int) =
        context.settingsDataStore.edit { it[Keys.TRANSCODE_VERSION] = version }

    // endregion
}
