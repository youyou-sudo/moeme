package com.moemo.app.ui.nav

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import com.moemo.app.R
import kotlinx.serialization.Serializable
import kotlin.reflect.KClass

@Serializable
data object HomeRoute

@Serializable
data object CategoriesRoute

/**
 * A category opened from the category list.
 *
 * [initiallyEmpty] carries the count that was already known when the row was tapped. It lets an
 * empty category render its empty state on the first frame instead of showing a loading skeleton
 * while the detail query catches up. The database result remains authoritative: a category that
 * gained a sticker after the tap still switches to its content when the query returns.
 */
@Serializable
data class CategoryDetailRoute(
    val categoryId: String,
    val initiallyEmpty: Boolean = false,
)

@Serializable
data object SettingsRoute

/**
 * The NavHost's start destination, and the "nothing is pushed" state.
 *
 * The three top-level destinations are deliberately *not* in this graph: they are the pages of the
 * tab pager in [AppRoot] and are only ever swiped or tapped, so switching tabs never disposes a
 * screen (and with it a grid's scroll position, its selection, or its loaded stickers). This
 * sentinel stands in for them so the graph has somewhere to be "at", and so the transitions have
 * two real endpoints to work between: this and a detail screen.
 */
@Serializable
data object TabsRoute

/** 关于 is reached from 设置, not from the bottom bar: it is reference material, not a task. */
@Serializable
data object AboutRoute

/** 资源 is reached the same way: a place to look at the downloaded model, not a tab. */
@Serializable
data object ResourcesRoute

/**
 * 外观 — the colour and layout controls, behind one entry on 设置.
 *
 * A second-level screen rather than another section of 设置 itself, for the same reason 资源 and
 * 关于 moved off the tab bar: the settings screen had grown to two dozen rows of switches, sliders
 * and colour swatches, and the rows people actually reach for (颜色, 壁纸取色, 每行图片数量) were
 * buried between a login form and a slider. Now 设置 is a list of *entries* and each entry opens
 * the group it names.
 */
@Serializable
data object AppearanceRoute

/**
 * 悬浮球 — the floating-ball switch and everything it depends on, behind one entry on 设置.
 *
 * The ball is the one setting that needs three permissions to be worth anything (draw-over-other
 * apps, 输入读取, and the size and corner sliders that make it usable), so it was the longest block
 * on the screen by a wide margin. It is also the only section that hides itself entirely on a
 * device that cannot show it, which is easier to express as an entry that is simply not there than
 * as a section that is conditionally absent.
 */
@Serializable
data object FloatingBallRoute

/**
 * 存储使用量 — how much of the phone moemo is using, itemised.
 *
 * 设置's entry carries the total and this page is where the breakdown lives, the same split 资源
 * uses: a collapsed row answers "roughly how much", and the page answers "on what". It is
 * read-only, so it is a page rather than a control.
 */
@Serializable
data object StorageRoute

/**
 * 优化图片 — filter the library by type and size, compress chosen images, and keep the results
 * around to be compared against their originals before either saving or discarding them.
 *
 * It is reached from the bottom of 存储使用量 rather than from 设置 directly: the number that made
 * someone open that page is the byte count, and this is the one place in the app where it can be
 * made smaller. It is a task page, not a report, so it is allowed to be a stack of controls
 * (filters, a list, a full-screen comparison) in a way 存储使用量 deliberately is not.
 */
@Serializable
data object ImageOptimizationRoute

/**
 * 字体 — the face list, one level under 外观.
 *
 * Pushed rather than shown inline for the reason [FontScreen] gives: a font cannot be judged from a
 * thumbnail, so the page has to be as tall as a line of sample text at reading size. It is also the
 * deepest destination in the app, which is fine — nothing opens it by accident.
 */
@Serializable
data object FontRoute

/**
 * The destinations the bottom bar (and the rail) offer.
 *
 * Three of them: M3 asks a navigation bar for three to five equally important places, and 设置 is
 * where the reference screens hang off. Each carries both a filled and an outlined glyph, because a
 * navigation bar shows the filled icon for the active destination and the outlined one for the rest.
 */
enum class TopLevelDestination(
    val route: Any,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val tabIndex: Int,
) {
    Home(HomeRoute, R.string.nav_home, Icons.Filled.Home, Icons.Outlined.Home, 0),
    Categories(CategoriesRoute, R.string.nav_categories, Icons.Filled.Folder, Icons.Outlined.Folder, 1),
    Settings(SettingsRoute, R.string.nav_settings, Icons.Filled.Settings, Icons.Outlined.Settings, 2),
}

/**
 * The tab a pager page holds, or null when the page is out of range.
 *
 * Going through this rather than indexing [TopLevelDestination.entries] at each call site is what
 * lets the pager, the bar and the chrome slot agree on one mapping: a page *is* a tab index, and a
 * destination that is not a page simply has no tab. The fallback at the call sites is always
 * [TopLevelDestination.Home] — the start destination — so a transient mismatch degrades to the app's
 * opening screen instead of crashing.
 */
internal fun topLevelAt(page: Int): TopLevelDestination? = TopLevelDestination.entries.getOrNull(page)

/**
 * How many pages beyond the viewport the tab pager keeps composed.
 *
 * Every top-level destination, so the pager holds the whole app at once — the same invariant the
 * alpha crossfade it replaced held, and for the same reason: a grid that is disposed while another
 * tab is on screen comes back at the top of its scroll, its remembered Coil requests are dropped and
 * its entrance animations replay. `HorizontalPager` would normally compose only the visible page
 * and drop the rest, so this asks it for the other two as well.
 *
 * It is expressed as "every other tab" rather than as a constant, so adding a fourth destination
 * keeps the guarantee instead of quietly losing it.
 */
internal val persistentPageCount: Int = TopLevelDestination.entries.size - 1

/**
 * The destinations that are pushed *above* the tabs, as route types.
 *
 * Kept as data rather than as five `hasRoute` calls at the one place that asks, because this list
 * is what the shell's chrome and accessibility decisions are made from: a screen in here covers the
 * tab layer, so the bottom bar's 首页 / 分类 / 设置 are hidden while it is on screen — a second- or
 * third-level menu is navigated back out of with the back arrow or the system back gesture, and
 * offering the top level underneath it invites a sideways move out of a hierarchy.
 *
 * Adding a sub-page means adding it here. That is deliberate: forgetting would not break anything
 * visibly, it would just leave the three top-level buttons sitting under a page that has already
 * covered them.
 */
internal val COVERING_ROUTES: List<KClass<*>> = listOf(
    CategoryDetailRoute::class,
    AppearanceRoute::class,
    FloatingBallRoute::class,
    StorageRoute::class,
    ImageOptimizationRoute::class,
    FontRoute::class,
    ResourcesRoute::class,
    AboutRoute::class,
)

/**
 * True when this destination is one of the [COVERING_ROUTES] — i.e. something is stacked over the
 * three top-level destinations.
 *
 * [hasRoute] walks the destination's own hierarchy, so a destination pushed on top of another
 * counted screen is still reported as covering.
 */
internal fun NavDestination?.coversTabs(): Boolean =
    this != null && COVERING_ROUTES.any { route -> hasRoute(route) }


