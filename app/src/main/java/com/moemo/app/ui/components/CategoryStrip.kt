package com.moemo.app.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.moemo.app.data.db.CategoryEntity
import com.moemo.app.data.db.CategoryPreview
import com.moemo.app.data.db.StickerEntity
import com.moemo.app.data.repo.StickerRepository
import com.moemo.app.media.ImageStore
import com.moemo.app.media.MimeTypes
import com.moemo.app.media.WebmTranscoder
import com.moemo.app.ui.theme.LocalReduceMotion
import com.moemo.app.ui.theme.spatial
import java.io.File
import kotlinx.coroutines.flow.Flow
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/**
 * Scope id for the unfiltered library: the scope a library view model starts on. It is not a tab
 * any more — the grid it backs is the whole library as one long sectioned list, so "everything" is
 * what the screen already shows rather than a place the strip could point at. Category ids are
 * UUIDs, so nothing can collide with it.
 */
const val ALL_STICKERS_ID = "__all__"

/**
 * Scope id for 最近使用 — the stickers the user has reached for, newest first. It is a view over
 * `stickers.last_used_at` (ordered by its `recent_order_at` snapshot) rather than a row of
 * `categories`, so the strip, the grid and the search each have to name it. Category ids are
 * UUIDs, so nothing can collide with it.
 */
const val RECENT_ID = "__recent__"

/**
 * Scope id for the "未分类" bucket — stickers that belong to no category. It is not a row of
 * `categories`, so the strip, the category list and the detail route each have to name it.
 */
const val UNCATEGORIZED_ID = "__uncategorized__"

/** One tab of the strip: a pseudo-tab ([RECENT_ID] / [UNCATEGORIZED_ID]) or a category. */
data class CategoryTab(
    /** [RECENT_ID], [UNCATEGORIZED_ID], or a category id. */
    val id: String,
    /** The tab's name. The strip itself is icon-only, so this is what it answers to. */
    val name: String,
    /** The still drawn as the tab's icon; null falls back to the folder glyph. */
    val preview: CategoryPreview?,
    /** The glyph kept for a tab with no usable image — 最近使用 gets one of its own. */
    val icon: ImageVector = Icons.Outlined.Folder,
) {
    /**
     * Whether this tab is backed by a row of `categories` — the only tabs a drag may move.
     *
     * The pseudo-tabs are pinned in front of the categories: 最近使用 is the library ordered by use,
     * and "未分类" is a bucket — neither has a `sort_order`. There is no answer to give if a drop
     * asked them to trade places with a category, so they never take part in the order at all.
     */
    val isCategory: Boolean get() = id != ALL_STICKERS_ID && id != RECENT_ID && id != UNCATEGORIZED_ID
}

/**
 * The tabs of the category strip: 最近使用 while anything has been used, the uncategorized bucket
 * while it holds anything, then the categories in their own saved order.
 *
 * The strip is the long library list's table of contents: each tab is the title row of one run of
 * that list, and tapping it jumps there. There is no 全部 tab — the list already is everything, so
 * a tab pointing at the whole of it would have nowhere to go.
 *
 * A category is drawn as its newest sticker ([previews]), which is the same image the category list
 * shows for it, so a tab and a row of one category never disagree about what it looks like.
 *
 * [usedCount] makes 最近使用 conditional for the same reason 未分类 is: nothing can be imported
 * into that run from the tab itself, so an empty one would be a door that never opens. A library
 * nothing has been used from yet shows neither.
 */
fun categoryTabs(
    categories: List<CategoryEntity>,
    previews: Map<String, CategoryPreview>,
    uncategorizedCount: Int,
    usedCount: Int,
): List<CategoryTab> = buildList {
    // 最近使用 leads. The clock is a glyph of its own: it is not a category and has no newest
    // sticker to be drawn as.
    if (usedCount > 0) add(CategoryTab(RECENT_ID, "最近使用", null, Icons.Outlined.Schedule))
    // 未分类 earns a tab only while it holds something; the categories below are always listed.
    if (uncategorizedCount > 0) add(CategoryTab(UNCATEGORIZED_ID, "未分类", null))
    categories.forEach { category ->
        add(CategoryTab(category.id, category.name, previews[category.id]))
    }
}

/**
 * The categories in the order the UI should draw them.
 *
 * With 分类动态顺序 off, this is exactly the list handed in — the user's saved `sort_order`. With
 * it on, the most-used category comes first and the rest follow by summed `use_count`. A category
 * that has never been used has no entry in [usage]; it counts as 0 and keeps its relative place.
 *
 * The sort is stable, which is the second half of that promise: categories with equal usage keep
 * the saved order among themselves, so enabling the feature and using nothing does not shuffle the
 * list, and disabling it always returns to the order the user chose.
 *
 * Pure and display-only on purpose: dynamic order is a *view* of the table, not a write. It never
 * persists a new `sort_order`, which is why turning it off can always restore the manual order.
 */
fun categoriesInDisplayOrder(
    categories: List<CategoryEntity>,
    usage: Map<String, Long>,
    dynamicOrder: Boolean,
): List<CategoryEntity> {
    if (!dynamicOrder) return categories
    return categories.sortedByDescending { usage[it.id] ?: 0L }
}

/**
 * The category ids of [tabs], in the order they are drawn: exactly the tabs a drag may move.
 *
 * The pseudo-tabs are not part of it — see [CategoryTab.isCategory].
 */
internal fun categoryIdsOf(tabs: List<CategoryTab>): List<String> =
    tabs.filter { it.isCategory }.map { it.id }

/**
 * [tabs] wearing [order]: the pinned pseudo-tabs stay in front, the categories follow [order], and
 * any category [order] does not name keeps its place behind them.
 *
 * That last rule is what makes a drag safe against the database. An order is only a snapshot, so a
 * category created while a write is in flight must not fall out of the strip; keeping it at its
 * place is wrong for one frame at worst, while dropping it would make the tab disappear. A named
 * category that no longer exists is ignored for the same reason in reverse.
 */
internal fun tabsInCategoryOrder(tabs: List<CategoryTab>, order: List<String>?): List<CategoryTab> {
    if (order == null) return tabs
    val byId = tabs.filter { it.isCategory }.associateBy { it.id }
    val named = order.mapNotNull { byId[it] }
    val namedIds = named.mapTo(HashSet()) { it.id }
    return buildList(tabs.size) {
        addAll(tabs.filter { !it.isCategory })
        addAll(named)
        addAll(tabs.filter { it.isCategory && it.id !in namedIds })
    }
}

/**
 * [order] with the category at [from] taken out and inserted at [to]. Both indexes count the
 * categories only, not the pinned tabs in front of them.
 */
internal fun movedCategoryOrder(order: List<String>, from: Int, to: Int): List<String> =
    order.toMutableList().apply { add(to, removeAt(from)) }

/**
 * The stickers a grid shows for [scopeId]: the whole library, the recently used ones, the
 * uncategorized bucket, or one category. Search stays inside whatever the strip has selected, so
 * the tab a user is looking at never disagrees with the results under it.
 */
fun StickerRepository.observeScope(query: String, scopeId: String): Flow<List<StickerEntity>> =
    when (scopeId) {
        ALL_STICKERS_ID -> observe(query)
        RECENT_ID -> observeRecentlyUsed(query)
        UNCATEGORIZED_ID -> observeUncategorized(query)
        else -> observeInCategory(scopeId, query)
    }

/** Which edge of the strip carries the line that separates the tabs from the content beside them. */
enum class StripDivider { NONE, TOP, BOTTOM }

/** The size [CategoryAvatar] is drawn at in the category list. */
val CATEGORY_AVATAR_SIZE = 40.dp

/** The corner of the rounded square a category avatar is drawn in. */
val CATEGORY_AVATAR_CORNER = 12.dp

/** The padding drawn between a plate and the artwork on it. Everything nested derives from it. */
private val PLATE_PADDING = 2.dp

/**
 * One strip's measurements. Everything else is derived from [plate] — the rounded square a tab's
 * artwork sits on — so a smaller strip stays proportional instead of merely being squeezed.
 *
 * @param plate the rounded square a tab's artwork is drawn on
 * @param corner the plate's corner; the artwork's is this minus [PLATE_PADDING]
 * @param slot the touch target one tab offers. It may be roomier than the plate, so the artwork can
 *   shrink without the finger's job shrinking with it
 * @param height the strip's own height, its divider included
 */
data class CategoryStripMetrics(
    val plate: Dp,
    val corner: Dp,
    val slot: Dp,
    val height: Dp,
) {
    /** The artwork inside the plate. */
    val icon: Dp get() = plate - PLATE_PADDING * 2

    /**
     * Nested corners are never the same value; the artwork's corner is the plate's minus the padding
     * between them, which keeps the pair looking deliberate rather than merely stacked.
     */
    val iconCorner: Dp get() = corner - PLATE_PADDING
}

/** The strip as the home screen's top bar wears it: the full-sized tab on a 56dp bar. */
val CATEGORY_STRIP_METRICS = CategoryStripMetrics(
    plate = CATEGORY_AVATAR_SIZE,
    corner = CATEGORY_AVATAR_CORNER,
    slot = 48.dp,
    height = 56.dp,
)

/**
 * The strip as the floating window's bottom bar wears it: a smaller plate on a shorter bar, because
 * the window is small and the grid above it is what the room is for. Its touch target is trimmed to
 * 44dp rather than the 48dp M3 asks for — the one place this app trades a little reach for a little
 * space, and a single number to move if a thumb disagrees.
 */
val COMPACT_STRIP_METRICS = CategoryStripMetrics(
    plate = 32.dp,
    corner = 10.dp,
    slot = 48.dp,
    height = 48.dp,
)

/**
 * How much a tab grows while a finger holds it for a drag.
 *
 * Enough to read as "lifted off the row", and small enough that the plate still fits inside the
 * slot it is drawn in: the row clips its children, so a plate that outgrew its slot would show a
 * cut edge against its neighbour instead of a floating tab.
 */
private const val DRAGGED_TAB_SCALE = 1.1f

/**
 * How strongly the plate of an unselected glyph tab is painted; the selected one is full tone.
 *
 * Nothing about a tab's size or its artwork's opacity answers the selection: the plate is the whole
 * answer, and this is the one tone it takes while the tab is out.
 */
internal const val GLYPH_PLATE_REST_ALPHA = 0.6f

/** How strongly the selection plate is drawn: 0 absent, 1 the fully selected tone. */
internal fun categoryTabPlate(progress: Float): Float = progress.coerceIn(0f, 1f)

/**
 * The opacity a glyph tab's plate is painted at, from [GLYPH_PLATE_REST_ALPHA] when it is out to 1
 * when it is selected.
 *
 * A glyph tab paints its plate itself, and the plate is always the selection's tone — at rest that
 * is a disc the size of the glyph's box. Painted at full strength there it would be the same fill
 * as the selected chip, and a strip of unselected tabs would read as a strip of selected ones; the
 * disc's tone is therefore the one thing a selection still moves.
 */
internal fun categoryGlyphPlateAlpha(progress: Float): Float =
    GLYPH_PLATE_REST_ALPHA + (1f - GLYPH_PLATE_REST_ALPHA) * categoryTabPlate(progress)

/**
 * How far a glyph tab's plate is inset from the plate box, in dp: the plate's own padding at rest,
 * 0 when selected.
 *
 * The plate is drawn as one shape that grows out of the glyph's resting disc, so at progress 0 the
 * shape is exactly the artwork box the disc has always filled, and at 1 it is the full plate.
 */
internal fun categoryGlyphPlateInset(progress: Float, metrics: CategoryStripMetrics): Dp =
    (metrics.plate - metrics.icon) / 2 * (1f - categoryTabPlate(progress))

/**
 * The corner radius a glyph tab's plate is drawn with, in dp: half the resting disc at 0 (a
 * circle), the plate's own corner at 1. Interpolating it is what makes the disc into a rounded
 * square instead of fading a second shape over the first.
 */
internal fun categoryGlyphPlateCorner(progress: Float, metrics: CategoryStripMetrics): Dp {
    val p = categoryTabPlate(progress)
    val radius = metrics.icon / 2
    return radius + (metrics.corner - radius) * p
}

/**
 * The category strip: one scrollable row of icon-only tabs, drawn the way Telegram draws the packs
 * in its sticker panel.
 *
 * The home screen hangs it under the app name (its top bar) and the floating window puts it under
 * the grid (its bottom bar): one strip, two placements, the same icons and the same behavior — sized
 * by [metrics], so the window can wear a smaller one than a full screen does.
 *
 * A tap is answered by the tab itself: selecting it moves the plate and its tone, and no Material
 * ripple is drawn over it — the ripple's wash sits exactly where the plate is about to appear, so
 * the two would read as competing answers to one tap.
 *
 * A tab never shrinks and never turns half-transparent when it is not the chosen one. The strip is
 * a row of controls before it is a selection indicator, and a shrunk, faded tab reads as disabled
 * instead of as merely unselected — twice over on the floating window's small bottom bar. The plate
 * alone says which tab the grid below is showing.
 *
 * A **category** can also be moved: a long press buzzes ([HapticFeedbackType.GestureThresholdActivate],
 * the same threshold the category list uses) and the tab lifts off its place, then a drag puts it
 * down somewhere else and every swap ticks. The two pseudo-tabs stay pinned, because they are not
 * rows of `categories` and have no `sort_order` to write — see [CategoryTab.isCategory].
 */
@Composable
fun CategoryStrip(
    tabs: List<CategoryTab>,
    selectedId: String,
    onSelect: (String) -> Unit,
    /**
     * Persists a drag's result: the category ids, in the order the strip now draws them, without the
     * pseudo-tabs. Called once per swap, not once per drop, so the order that survives a process
     * death is always the one that was last under the finger.
     */
    onReorder: (categoryIds: List<String>) -> Unit,
    imageStore: ImageStore,
    modifier: Modifier = Modifier,
    metrics: CategoryStripMetrics = CATEGORY_STRIP_METRICS,
    divider: StripDivider = StripDivider.NONE,
    /**
     * 这条胶囊条所在的页面是否就是用户正看着的那一页。三张顶层页始终 composed，浮在别处的条
     * 若照旧 animate=true 仍会解码头像动图——见 [categoryAvatarsAnimate]。
     */
    active: Boolean = true,
    /**
     * Whether a tab is being dragged. Only the floating window listens: its root arbitrates every
     * drag that begins on the strip as a window resize, and a drag that already holds a tab must
     * keep it even when the finger leans into the resize band (see `resizeGestures`).
     */
    onReorderDragState: ((dragging: Boolean) -> Unit)? = null,
) {
    // 头像动图的门控：页面活跃 + 窗口 resumed + 未开 reduceMotion，再与「拖动时不播」求与。
    // 条本身不拖动时 dragging 恒 false；被拖的那一颗按自身拖动状态另算。
    val avatarsAnimate = categoryAvatarsAnimate(
        pageActive = active,
        windowResumed = rememberResumed(),
        reduceMotion = LocalReduceMotion.current,
        dragging = false,
    )
    val listState = rememberLazyListState()
    val haptics = LocalHapticFeedback.current

    // The strip draws [tabs] until a drag starts moving them; from then on the order lives here.
    // The database is a round trip away and the finger is not, and waiting for it would make the
    // tab under the finger lag a whole swap behind the one it just traded places with.
    var draggedOrder by remember { mutableStateOf<List<String>?>(null) }
    val displayedTabs = remember(tabs, draggedOrder) { tabsInCategoryOrder(tabs, draggedOrder) }
    // Follow the database again once it has caught up. A change of membership also drops the local
    // order: a category created or deleted elsewhere means this order was written against tabs that
    // no longer exist, so it has nothing left to say about where the others go.
    LaunchedEffect(tabs, draggedOrder) {
        val order = draggedOrder ?: return@LaunchedEffect
        val incoming = categoryIdsOf(tabs)
        if (order == incoming || order.toSet() != incoming.toSet()) draggedOrder = null
    }

    val reorderableState = rememberReorderableLazyListState(listState) { from, to ->
        val order = draggedOrder ?: categoryIdsOf(tabs)
        // A drag target is always another [ReorderableItem], so a pseudo-tab can neither be picked
        // up nor dropped on; the indexes still count the pinned tabs in front of the categories.
        val firstCategory = displayedTabs.count { !it.isCategory }
        val fromIndex = from.index - firstCategory
        val toIndex = to.index - firstCategory
        if (fromIndex !in order.indices || toIndex !in order.indices || fromIndex == toIndex) {
            return@rememberReorderableLazyListState
        }
        val next = movedCategoryOrder(order, fromIndex, toIndex)
        draggedOrder = next
        onReorder(next)
        // One tick per place the tab passes, the same detent the category list gives a row that moves.
        haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
    }

    // Keeps the selected tab on screen: a screen comes back on whatever tab it was left on, which
    // may be scrolled past the edge the strip is currently showing.
    LaunchedEffect(selectedId, displayedTabs) {
        // A drag is moving the row right now; scrolling it would pull the tab out from under the
        // finger. A drop changes [displayedTabs] again, so this still runs once the strip is still.
        if (reorderableState.isAnyItemDragging) return@LaunchedEffect
        val index = displayedTabs.indexOfFirst { it.id == selectedId }
        if (index < 0) return@LaunchedEffect
        val visible = listState.layoutInfo.visibleItemsInfo
        val first = visible.firstOrNull()?.index ?: return@LaunchedEffect
        val last = visible.lastOrNull()?.index ?: first
        if (index < first || index > last) listState.animateScrollToItem(index)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .height(metrics.height),
    ) {
        if (divider == StripDivider.TOP) StripDividerLine()
        LazyRow(
            state = listState,
            // Tabs are narrow, so the row already shows that more of it exists; this inset keeps the
            // first and last artwork off the window's edge.
            contentPadding = PaddingValues(horizontal = 12.dp),
            // A slight gap on top of the room each slot already leaves around its plate: the
            // tabs read as one row instead of a row of separated chips.
            horizontalArrangement = Arrangement.spacedBy(1.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f),
        ) {
            items(displayedTabs, key = { it.id }) { tab ->
                if (tab.isCategory) {
                    ReorderableItem(reorderableState, key = tab.id) { isDragging ->
                        CategoryTabItem(
                            tab = tab,
                            selected = tab.id == selectedId,
                            imageStore = imageStore,
                            metrics = metrics,
                            onClick = { onSelect(tab.id) },
                            // A dragged tab is moving under the finger already; its avatar settles
                            // on the still poster, the same rule the category list's rows follow.
                            animate = avatarsAnimate && !isDragging,
                            dragging = isDragging,
                            modifier = Modifier.longPressDraggableHandle(
                                onDragStarted = {
                                    // The buzz is what announces "this one can move now"; the
                                    // drop itself is silent, the swaps after it tick.
                                    onReorderDragState?.invoke(true)
                                    haptics.performHapticFeedback(
                                        HapticFeedbackType.GestureThresholdActivate,
                                    )
                                },
                                onDragStopped = { onReorderDragState?.invoke(false) },
                            ),
                        )
                    }
                } else {
                    // 最近使用 / 未分类: pinned. They still answer a tap, but there is no order to move
                    // them into, so nothing lifts and nothing buzzes.
                    CategoryTabItem(
                        tab = tab,
                        selected = tab.id == selectedId,
                        imageStore = imageStore,
                        metrics = metrics,
                        onClick = { onSelect(tab.id) },
                        animate = avatarsAnimate,
                    )
                }
            }
        }
        if (divider == StripDivider.BOTTOM) StripDividerLine()
    }
}

@Composable
private fun StripDividerLine() {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

/**
 * One tab. The selection is a single [progress], and the plate is the only thing drawn from it: a
 * glyph tab's plate is one shape that grows out of the disc the glyph rests on (see
 * [categoryGlyphPlateInset]) and fills in, while a tab with artwork brings its own colour and only
 * gets a plate behind it.
 *
 * The tab's own size and opacity are deliberately absent from that list. They used to ride the same
 * spring, so an unselected tab sat at nine tenths and six tenths — which on the floating window's
 * small strip made every tab but one look disabled. Size and tone are now fixed, and the plate says
 * which tab is current.
 *
 * The value is read inside `drawBehind` only, so a selection re-draws two chips instead of
 * recomposing them. The animation also starts at its target — `animateFloatAsState` takes the
 * initial target as the first value — so a tab that composes already selected appears at rest
 * instead of springing up from unselected.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CategoryTabItem(
    tab: CategoryTab,
    selected: Boolean,
    imageStore: ImageStore,
    metrics: CategoryStripMetrics,
    onClick: () -> Unit,
    // 页面活跃态折出的「头像能不能播」，由 [CategoryStrip] 算好传下来。
    animate: Boolean,
    modifier: Modifier = Modifier,
    dragging: Boolean = false,
) {
    val progress = animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        // The host's default spatial spring: the strip used it for the plate's growth before this
        // change, so the tempo the eye already knows is kept. `spatial` already collapses to a jump
        // when the platform asks for reduced motion.
        animationSpec = spatial<Float>(),
        label = "categoryTabSelection",
    )
    // The one statement that this tab has left its place: it grows a little while a finger holds it.
    // Animated, unlike the press, because it is a transition into a mode rather than a touch echo.
    val lift by animateFloatAsState(
        targetValue = if (dragging) DRAGGED_TAB_SCALE else 1f,
        animationSpec = spatial<Float>(),
        label = "categoryTabLift",
    )
    val plateColor = MaterialTheme.colorScheme.secondaryContainer
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()

    // Whether this tab shows artwork or the plain glyph. The same tests `CategoryAvatar` makes, so
    // the two never disagree about which mark is on screen: a poster on disk, or a WebM the avatar
    // can decode for itself.
    val hasArtwork = remember(tab.preview, imageStore) {
        tab.preview?.let { preview ->
            categoryAvatarStillKey(imageStore, preview) != null ||
                categoryAvatarWebmFile(imageStore, preview) != null
        } ?: false
    }

    // The plate, as one shape rather than a disc with a second plate fading over it: a glyph tab's
    // plate starts exactly where its resting disc is and grows into the selected rounded square, so
    // the fill never shows two tones at once (which is what a lighter ring around the icon looked
    // like). A tab with artwork brings its own colour, so its plate only fades in behind the picture.
    val plateModifier = if (hasArtwork) {
        Modifier
            .clip(RoundedCornerShape(metrics.corner))
            .drawBehind {
                drawRect(plateColor.copy(alpha = categoryTabPlate(progress.value)))
            }
    } else {
        Modifier.drawBehind {
            val progressNow = progress.value
            val inset = categoryGlyphPlateInset(progressNow, metrics).toPx()
            drawRoundRect(
                color = plateColor.copy(alpha = categoryGlyphPlateAlpha(progressNow)),
                topLeft = Offset(inset, inset),
                size = Size(size.width - inset * 2f, size.height - inset * 2f),
                cornerRadius = CornerRadius(categoryGlyphPlateCorner(progressNow, metrics).toPx()),
            )
        }
    }

@OptIn(ExperimentalMaterial3Api::class)
    TooltipBox(
        positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(tab.name) } },
        state = rememberTooltipState(),
        // A category's long press is the drag: the tooltip would fire on the same timeout and sit
        // over the very tab being moved. The pinned tabs have no drag, so they keep the name.
        enableUserInput = !tab.isCategory,
    ) {
    Box(
        modifier = Modifier
            .size(metrics.slot)
            // The avatar below already carries the name and `selectable` merges it into this node;
            // setting it here too made TalkBack read the tab's name twice.
            .selectable(
                selected = selected,
                // No ripple: the plate already answers the tap, and a ripple over the same spot
                // reads as a second answer to it. The indication has to be null as well as the
                // source: a null source alone would let the framework create one and draw the
                // indication anyway.
                interactionSource = interaction,
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            )
            // On the Box that carries the slot, not on the artwork: the handle measures the tab,
            // and the tab is the whole touch target.
            .then(modifier),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(metrics.plate)
                .then(plateModifier)
                .graphicsLayer {
                    val scale = lift * if (pressed) 0.96f else 1f
                    scaleX = scale
                    scaleY = scale
                },
            contentAlignment = Alignment.Center,
        ) {
            CategoryAvatar(
                avatar = tab.preview,
                imageStore = imageStore,
                size = metrics.icon,
                corner = metrics.iconCorner,
                icon = tab.icon,
                // The tab draws a glyph tab's plate itself (it morphs into the selected one), so the
                // glyph must not paint a second disc underneath it.
                glyphBackground = hasArtwork,
                contentDescription = tab.name,
                animate = animate,
            )
        }
    }
}
}

/**
 * 一个分类头像此刻是否允许播放动图。
 *
 * 两条互相独立的理由，求与而不是互相覆盖：一是页面级/生命周期级门控（[stickerAnimationsAllowed]——
 * 当前页、窗口 resumed、未要求减少动效），二是分类列表「拖动时不动」（被拖动的头像在手指下移动，
 * 再叠一层运动是噪音，poster 已经是同一张画）。后者是 [CategoryAvatar] 原本就有的语义，这里把它与
 * 前者合并，谁都不能把谁关掉。
 */
internal fun categoryAvatarsAnimate(
    pageActive: Boolean,
    windowResumed: Boolean,
    reduceMotion: Boolean,
    dragging: Boolean,
): Boolean = stickerAnimationsAllowed(pageActive, windowResumed, reduceMotion) && !dragging

/**
 * A category's mark, wherever it is drawn — the category list and the tab strip both come through
 * here, so the two can never disagree about what a category looks like.
 *
 * The image is the category's newest sticker ([CategoryPreview]), drawn as a rounded square rather
 * than on the old circular plate so a transparent sticker reads as artwork instead of picking up a
 * coloured background. A category with no usable image keeps the plain folder glyph.
 *
 * **An animation moves here too.** A category is represented by whichever sticker is newest in it,
 * so if that sticker is a GIF the mark has to be the same animation the grid shows, not its first
 * frame frozen. The two layers are the grid's own design (see [StickerImage]): the poster draws
 * immediately and the animation is composited over it once a frame is ready, so the avatar is never
 * a hole while the first frame decodes.
 *
 * A **WebM mark has no poster file of its own** unless the thumbnail pass has run: its picture is
 * the animation, decoded straight from the stored file by [WebmSticker] — the same file the grid
 * plays, so a sticker can never look different here and there.
 *
 * Both the filesystem check (behind [categoryAvatarStillKey]) and the request are remembered against
 * the preview, so a row does not stat or rebuild anything while it is recomposing.
 */
@Composable
fun CategoryAvatar(
    avatar: CategoryPreview?,
    imageStore: ImageStore,
    size: Dp,
    corner: Dp,
    modifier: Modifier = Modifier,
    icon: ImageVector = Icons.Outlined.Folder,
    contentDescription: String? = null,
    /**
     * Whether a glyph fallback paints its own circular plate. True everywhere except the tab strip,
     * which draws the plate itself so the resting disc and the selected chip are one shape: the
     * glyph then only contributes its mark, never a second fill of the same colour.
     */
    glyphBackground: Boolean = true,
    /**
     * Whether the mark animates when the sticker behind it is an animation. Off while the user is
     * dragging categories around: a moving avatar under a finger being dragged is noise, and the
     * still poster is already the right picture.
     */
    animate: Boolean = true,
) {
    val context = LocalContext.current

    // The still the mark draws: the poster, or — for a WebM without one — nothing, because the
    // animation itself is the picture below.
    val stillKey = remember(avatar?.stickerId, avatar?.thumbnailKey, avatar?.storageKey, avatar?.mimeType, imageStore) {
        avatar?.let { categoryAvatarStillKey(imageStore, it) }
    }
    val request = remember(stillKey, imageStore, context) {
        stillKey?.let { categoryAvatarRequest(context, imageStore, it) }
    }
    // A row in the database whose file has gone missing draws nothing, which reads as a broken row;
    // the glyph is the honest answer there too.
    var unusable by remember(request) { mutableStateOf(false) }

    val webmFile = remember(avatar?.stickerId, avatar?.storageKey, avatar?.mimeType, avatar?.isAnimated, imageStore) {
        avatar?.let { categoryAvatarWebmFile(imageStore, it) }
    }
    val animatedKey = categoryAvatarAnimatedKey(avatar, animate)

    if ((request == null && webmFile == null) || unusable) {
        CategoryAvatarGlyph(
            size = size,
            icon = icon,
            contentDescription = contentDescription,
            background = glyphBackground,
            modifier = modifier,
        )
        return
    }

    var animatedReady by remember(stillKey, avatar?.storageKey, animatedKey) { mutableStateOf(false) }

    if (webmFile != null) {
        Box(
            modifier
                .size(size)
                .clip(RoundedCornerShape(corner)),
        ) {
            if (request != null) {
                AsyncImage(
                    model = request,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    onError = { unusable = true },
                    // Hidden rather than removed once a frame is ready: the poster is the animation's
                    // first frame, so leaving it visible would show through every transparent pixel.
                    // The same reason, and the same fix, as the grid tile.
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = if (animatedReady) 0f else 1f },
                )
            }
            WebmSticker(
                file = webmFile,
                animate = animate,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                onFirstFrame = { animatedReady = true },
            )
        }
        return
    }

    if (animatedKey == null) {
        AsyncImage(
            model = request,
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            onError = { unusable = true },
            modifier = modifier
                .size(size)
                .clip(RoundedCornerShape(corner)),
        )
        return
    }

    val animatedRequest = remember(animatedKey, imageStore, context) {
        categoryAvatarAnimatedRequest(context, imageStore, animatedKey)
    }
    Box(
        modifier
            .size(size)
            .clip(RoundedCornerShape(corner)),
    ) {
        AsyncImage(
            model = request,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            onError = { unusable = true },
            // Hidden rather than removed once the animation is ready: the poster is the animation's
            // first frame, so leaving it visible would show through every transparent pixel. The
            // same reason, and the same fix, as the grid tile.
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = if (animatedReady) 0f else 1f },
        )
        AsyncImage(
            model = animatedRequest,
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            onSuccess = { animatedReady = true },
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/**
 * The still a category's mark draws, or null when it has none.
 *
 * A WebM has no still of its own unless the thumbnail pass has run; the mark then draws the
 * animation itself (see [categoryAvatarWebmFile]).
 */
internal fun categoryAvatarStillKey(imageStore: ImageStore, preview: CategoryPreview): String? =
    stillFileKey(
        root = imageStore.root,
        thumbnailKey = preview.thumbnailKey,
        storageKey = preview.storageKey,
        originalIsStill = MimeTypes.isImage(preview.mimeType),
    )

/**
 * The animated WebM a category's mark plays, or null when the newest sticker is not one.
 *
 * Existence is checked here rather than inside the player so a row whose file went missing falls to
 * the glyph instead of drawing an empty plate.
 */
internal fun categoryAvatarWebmFile(imageStore: ImageStore, preview: CategoryPreview): File? {
    if (!preview.isAnimated || !MimeTypes.isWebm(preview.mimeType)) return null
    // A device without the native decoder cannot turn a WebM into a picture at all; the glyph is a
    // better answer than a plate that never fills.
    if (!WebmTranscoder.isSupported()) return null
    val storageKey = preview.storageKey ?: return null
    val file = imageStore.file(storageKey)
    return if (file.exists()) file else null
}

/**
 * The file a category avatar plays when the sticker behind it animates, or null when the mark must
 * stay a still.
 *
 * A GIF or animated WebP is the stored file itself. A WebM answers null on purpose: it is decoded by
 * [WebmSticker] instead of handed to the image loader, which cannot read it.
 *
 * Pure, so the rule is pinned by a unit test instead of by whatever a device happens to display.
 */
internal fun categoryAvatarAnimatedKey(
    avatar: CategoryPreview?,
    animate: Boolean,
): String? = when {
    avatar == null || !animate || !avatar.isAnimated -> null
    MimeTypes.isWebm(avatar.mimeType) -> null
    else -> avatar.storageKey
}

/** The plain icon a category without a usable image keeps. */
@Composable
private fun CategoryAvatarGlyph(
    size: Dp,
    icon: ImageVector,
    contentDescription: String?,
    background: Boolean,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .then(
                if (background) {
                    Modifier.background(MaterialTheme.colorScheme.secondaryContainer)
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.size(size * 0.5f),
        )
    }
}

// I have nothing but my burger and I want nothing more