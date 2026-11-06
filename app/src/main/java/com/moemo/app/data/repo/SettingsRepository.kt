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
import kotlin.math.roundToInt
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
    /**
     * 悬浮球的圆角：球半径的百分比，0 是直角，100 是正圆。
     *
     * 存比例而不是 dp，是因为同一个 dp 在大球上看起来更方。只有比例能保证「调成圆形」这件事
     * 在球放大之后仍然成立——这正是从 dp 换过来的原因。
     */
    val ballCornerPercent: Int = DEFAULT_BALL_CORNER_PERCENT,
    val ballImagePath: String? = null,
    val windowBounds: WindowBounds? = null,
    /**
     * 悬浮窗每行几张。和主列表的 [GridSettings.columns] 是两个设置：窗口比屏幕小得多，
     * 3–9 列的下限放在这里会挤成一团，所以窗口允许到 2 列。
     */
    val windowColumns: Int = DEFAULT_WINDOW_COLUMNS,
    /**
     * 小窗是否实时跟随主列表的图片列数。
     *
     * 开启后小窗忽略 [windowColumns]，直接画 [GridSettings.columns]，并随它变化；关闭时两处仍是
     * 各自独立的设置。默认关闭，保留原来的行为。
     */
    val syncWindowColumnsWithGrid: Boolean = false,
) {
    companion object {
        const val DEFAULT_WINDOW_COLUMNS = 4

        /** 悬浮窗的下限：窗口很小，2 列还看得清，1 列一屏只有一张。 */
        const val MIN_WINDOW_COLUMNS = 2
        const val MAX_WINDOW_COLUMNS = 9

        fun clampWindowColumns(columns: Int): Int =
            columns.coerceIn(MIN_WINDOW_COLUMNS, MAX_WINDOW_COLUMNS)

        const val DEFAULT_BALL_SIZE_DP = 56

        /**
         * How small the ball may be drawn. The touch target is the ball's window, which stays at
         * Material's 48dp minimum on its own (see the overlay's BALL_TOUCH_TARGET_DP).
         */
        const val MIN_BALL_SIZE_DP = 24
        const val MAX_BALL_SIZE_DP = 120

        /** 圆角按比例存：100% 恰好是半个球边长，也就是正圆；0 是直角。 */
        const val DEFAULT_BALL_CORNER_PERCENT = 0
        const val MIN_BALL_CORNER_PERCENT = 0
        const val MAX_BALL_CORNER_PERCENT = 100

        fun clampBallSize(dp: Int) = dp.coerceIn(MIN_BALL_SIZE_DP, MAX_BALL_SIZE_DP)

        fun clampBallCornerPercent(percent: Int) =
            percent.coerceIn(MIN_BALL_CORNER_PERCENT, MAX_BALL_CORNER_PERCENT)

        /**
         * 旧版本把圆角存成 dp，升级时按当时那一对「dp 与球大小」折成比例，外观不会跳。
         *
         * 100% 是半个球边长，所以 `dp / (边长 / 2)` 就是百分比。球大小为 0 时按 1 处理，
         * 让这个函数对任何输入都只返回一个合法比例。
         */
        fun cornerPercentOf(cornerDp: Int, ballSizeDp: Int): Int = clampBallCornerPercent(
            (cornerDp * 200f / ballSizeDp.coerceAtLeast(1)).roundToInt(),
        )
    }

    /**
     * 小窗实际绘制的列数：同步开启时取主列表的列数，否则用它自己的。
     *
     * 放在模型里而不是 UI 里，是因为「同步到底听谁的」是这个设置唯一的语义，值得单独被单测钉住。
     */
    fun drawnWindowColumns(gridColumns: Int): Int =
        if (syncWindowColumnsWithGrid) gridColumns else windowColumns
}

/**
 * 主列表每行图片数量，[MIN_COLUMNS]..[MAX_COLUMNS] 之间每一档都可选，不跳档。
 *
 * 早先只允许奇数（3/5/7/9），好处是屏幕正中永远落在中间那一列上；现在改成逐档可选，
 * 偶数行在正中会留一条缝——这是让每一档都能直接选中的代价，不是疏忽。
 *
 * 下限是 3：一屏只放一两张时，每张都要占满宽度、列表一屏看不到几张，翻起来比缩略图还累。
 * 悬浮窗是另一套列数（[OverlaySettings.windowColumns]），窗口小，下限可以到 2。
 */
data class GridSettings(
    val columns: Int = DEFAULT_COLUMNS,
) {
    companion object {
        const val DEFAULT_COLUMNS = 4

        /** 主列表的下限：再少就不像网格了，一屏看不到几张。 */
        const val MIN_COLUMNS = 3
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
    
        val SAVE_DIR = stringPreferencesKey("save.relativeDir")
        val SAVE_TREE_URI = stringPreferencesKey("save.treeUri")
        val SAVE_FILL_FORMAT = stringPreferencesKey("save.fillFormat")
        val LOAD_LAST_REFS = stringPreferencesKey("load.lastRefs")

        val OVERLAY_ENABLED = booleanPreferencesKey("overlay.enabled")
        val OVERLAY_HIDE_BALL = booleanPreferencesKey("overlay.hideBallOnWindowOpen")
        val OVERLAY_EDGE_HALF_HIDE = booleanPreferencesKey("overlay.edgeHalfHide")
        val OVERLAY_BALL_SIZE = intPreferencesKey("overlay.ballSizeDp")
        val OVERLAY_BALL_CORNER_PERCENT = intPreferencesKey("overlay.ballCornerPercent")

        /** 旧版本按 dp 存的圆角。只为折算成比例而读，写入已经换到上面那个键。 */
        val OVERLAY_BALL_CORNER_LEGACY = intPreferencesKey("overlay.ballCornerRadiusDp")
        val OVERLAY_BALL_IMAGE = stringPreferencesKey("overlay.ballImagePath")
        val OVERLAY_WINDOW_X = intPreferencesKey("overlay.window.x")
        val OVERLAY_WINDOW_Y = intPreferencesKey("overlay.window.y")
        val OVERLAY_WINDOW_W = intPreferencesKey("overlay.window.width")
        val OVERLAY_WINDOW_H = intPreferencesKey("overlay.window.height")

        val GRID_COLUMNS = intPreferencesKey("grid.columns")
        val OVERLAY_WINDOW_COLUMNS = intPreferencesKey("overlay.windowColumns")
        val OVERLAY_SYNC_WINDOW_COLUMNS = booleanPreferencesKey("overlay.syncWindowColumnsWithGrid")

        val HIDE_FROM_RECENTS = booleanPreferencesKey("privacy.hideFromRecents")

        val CATEGORY_DYNAMIC_ORDER = booleanPreferencesKey("categories.dynamicOrder")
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
        val ballSize = OverlaySettings.clampBallSize(
            prefs[Keys.OVERLAY_BALL_SIZE] ?: OverlaySettings.DEFAULT_BALL_SIZE_DP,
        )
        OverlaySettings(
            enabled = prefs[Keys.OVERLAY_ENABLED] ?: false,
            windowColumns = OverlaySettings.clampWindowColumns(
                prefs[Keys.OVERLAY_WINDOW_COLUMNS] ?: OverlaySettings.DEFAULT_WINDOW_COLUMNS,
            ),
            syncWindowColumnsWithGrid = prefs[Keys.OVERLAY_SYNC_WINDOW_COLUMNS] ?: false,
            hideBallOnWindowOpen = prefs[Keys.OVERLAY_HIDE_BALL] ?: true,
            edgeHalfHide = prefs[Keys.OVERLAY_EDGE_HALF_HIDE] ?: true,
            ballSizeDp = ballSize,
            // The legacy fallback only covers the window between launch and the one-shot
            // migration; it derives the same percentage that migration writes.
            ballCornerPercent = prefs[Keys.OVERLAY_BALL_CORNER_PERCENT]?.let {
                OverlaySettings.clampBallCornerPercent(it)
            } ?: OverlaySettings.cornerPercentOf(
                cornerDp = prefs[Keys.OVERLAY_BALL_CORNER_LEGACY] ?: 0,
                ballSizeDp = ballSize,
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

    suspend fun setBallCornerPercent(percent: Int) = context.settingsDataStore.edit {
        it[Keys.OVERLAY_BALL_CORNER_PERCENT] = OverlaySettings.clampBallCornerPercent(percent)
    }

    /**
     * 把旧版本按 dp 存的圆角折算成比例，只做一次。
     *
     * 折算要一对「当时的 dp 与球大小」，晚一步算就可能对不上：用户已经拖过尺寸滑块了。
     * 所以启动时立刻换算并删掉旧键，之后的读取只有一个来源。
     */
    suspend fun migrateBallCornerToPercent() = context.settingsDataStore.edit { prefs ->
        if (prefs[Keys.OVERLAY_BALL_CORNER_PERCENT] != null) return@edit
        val ballSize = OverlaySettings.clampBallSize(
            prefs[Keys.OVERLAY_BALL_SIZE] ?: OverlaySettings.DEFAULT_BALL_SIZE_DP,
        )
        prefs[Keys.OVERLAY_BALL_CORNER_PERCENT] = OverlaySettings.cornerPercentOf(
            cornerDp = prefs[Keys.OVERLAY_BALL_CORNER_LEGACY] ?: 0,
            ballSizeDp = ballSize,
        )
        prefs.remove(Keys.OVERLAY_BALL_CORNER_LEGACY)
    }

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

    /** 悬浮窗自己的列数；窗口里的捏合写的是这个键，不是主列表的那个。 */
    suspend fun setWindowColumns(columns: Int) = context.settingsDataStore.edit { prefs ->
        prefs[Keys.OVERLAY_WINDOW_COLUMNS] = OverlaySettings.clampWindowColumns(columns)
    }

    /** 小窗是否实时跟随主列表的列数；不影响 [windowColumns]，关掉同步就回到它。 */
    suspend fun setSyncWindowColumnsWithGrid(enabled: Boolean) =
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.OVERLAY_SYNC_WINDOW_COLUMNS] = enabled
        }

    // endregion

    // region categories

    /**
     * 设置 → 分类的「分类动态顺序」。
     *
     * 开启时，分类在首页标签条、分类页与悬浮窗底栏都按「使用频率」（该分类所有表情的 `use_count`
     * 之和）排序；这只是显示层的一种排序，不写回 `sort_order`，所以关掉后总能恢复用户手动排好的顺序。
     */
    val categoryDynamicOrder: Flow<Boolean> =
        context.settingsDataStore.data.map { it[Keys.CATEGORY_DYNAMIC_ORDER] ?: false }

    suspend fun setCategoryDynamicOrder(enabled: Boolean) =
        context.settingsDataStore.edit { it[Keys.CATEGORY_DYNAMIC_ORDER] = enabled }

    // endregion

    // region legacy

    val legacyMigrated: Flow<Boolean> =
        context.settingsDataStore.data.map { it[Keys.LEGACY_MIGRATED] == true }

    suspend fun setLegacyMigrated() = context.settingsDataStore.edit { it[Keys.LEGACY_MIGRATED] = true }

    // endregion

    // region privacy

    /**
     * 设置 → 隐私的「隐藏后台」：开启后最近任务里不显示 moemo。
     *
     * 只存意图，不存结果：这个开关最终写在**任务**上（见 `MainActivity`），而任务比进程活得久，
     * 它的状态不能反过来当作设置的来源。
     */
    val hideFromRecents: Flow<Boolean> =
        context.settingsDataStore.data.map { it[Keys.HIDE_FROM_RECENTS] ?: false }

    suspend fun setHideFromRecents(hidden: Boolean) =
        context.settingsDataStore.edit { it[Keys.HIDE_FROM_RECENTS] = hidden }

    // endregion
}
