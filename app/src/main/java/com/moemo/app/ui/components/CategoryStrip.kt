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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.moemo.app.data.db.CategoryEntity
import com.moemo.app.data.db.CategoryPreview
import com.moemo.app.data.db.StickerEntity
import com.moemo.app.data.repo.StickerRepository
import com.moemo.app.media.AnimatedDisplayCopies
import com.moemo.app.media.ImageStore
import com.moemo.app.media.MimeTypes
import com.moemo.app.ui.theme.spatial
import kotlinx.coroutines.flow.Flow

/**
 * Scope id for the unfiltered library: the leading tab of the strip, and the scope a grid starts
 * on. Category ids are UUIDs, so nothing can collide with it.
 */
const val ALL_STICKERS_ID = "__all__"

/**
 * Scope id for the "未分类" bucket — stickers that belong to no category. It is not a row of
 * `categories`, so the strip, the category list and the detail route each have to name it.
 */
const val UNCATEGORIZED_ID = "__uncategorized__"

/** One tab of the strip: a pseudo-tab ([ALL_STICKERS_ID] / [UNCATEGORIZED_ID]) or a category. */
data class CategoryTab(
    /** [ALL_STICKERS_ID], [UNCATEGORIZED_ID], or a category id. */
    val id: String,
    /** The tab's name. The strip itself is icon-only, so this is what it answers to. */
    val name: String,
    /** The still drawn as the tab's icon; null falls back to the folder glyph. */
    val preview: CategoryPreview?,
    /** The glyph kept for a tab with no usable image — "all" gets one of its own. */
    val icon: ImageVector = Icons.Outlined.Folder,
)

/**
 * The tabs of the category strip: everything, the uncategorized bucket while it holds anything,
 * then the categories in their own saved order.
 *
 * A category is drawn as its newest sticker ([previews]), which is the same image the category list
 * shows for it, so a tab and a row of one category never disagree about what it looks like.
 */
fun categoryTabs(
    categories: List<CategoryEntity>,
    previews: Map<String, CategoryPreview>,
    uncategorizedCount: Int,
): List<CategoryTab> = buildList {
    add(CategoryTab(ALL_STICKERS_ID, "全部", null, Icons.Outlined.GridView))
    // 未分类 earns a tab only while it holds something; the categories below are always listed.
    if (uncategorizedCount > 0) add(CategoryTab(UNCATEGORIZED_ID, "未分类", null))
    categories.forEach { category ->
        add(CategoryTab(category.id, category.name, previews[category.id]))
    }
}

/**
 * The stickers a grid shows for [scopeId]: the whole library, the uncategorized bucket, or one
 * category. Search stays inside whatever the strip has selected, so the tab a user is looking at
 * never disagrees with the results under it.
 */
fun StickerRepository.observeScope(query: String, scopeId: String): Flow<List<StickerEntity>> =
    when (scopeId) {
        ALL_STICKERS_ID -> observe(query)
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
    slot = 44.dp,
    height = 44.dp,
)

/** How much of itself an unselected tab keeps. The selected one stands out by plate, size and tone. */
internal const val TAB_UNSELECTED_SCALE = 0.9f
internal const val TAB_UNSELECTED_ALPHA = 0.6f

/**
 * The scale a tab draws at, from [rest] when it is out to 1 when it is selected.
 *
 * [rest] is 1 where the strip is asked not to scale at all (see [CategoryStrip.scaleAndFade]): the
 * tab is then drawn at full size in both states, and the plate alone answers the selection.
 *
 * Not clamped at 1: the progress is a spring value and geometry is allowed to carry whatever
 * landing it produced. The distance it moves is a tenth of the chip, so the visible result stays
 * within a fraction of a dp either way.
 */
internal fun categoryTabScale(
    progress: Float,
    rest: Float = TAB_UNSELECTED_SCALE,
): Float = rest + (1f - rest) * progress

/**
 * The opacity a tab draws at. Clamped at both ends, because only geometry may overshoot: an opacity
 * above 1 is not a colour, and an overshooting fade reads as a glitch.
 *
 * [rest] is 1 where the strip is asked not to fade at all, which keeps every tab fully opaque.
 */
internal fun categoryTabAlpha(
    progress: Float,
    rest: Float = TAB_UNSELECTED_ALPHA,
): Float = rest + (1f - rest) * progress.coerceIn(0f, 1f)

/** How strongly the selection plate is drawn: 0 absent, 1 the fully selected tone. */
internal fun categoryTabPlate(progress: Float): Float = progress.coerceIn(0f, 1f)

/**
 * The opacity a glyph tab's plate is painted at, from [rest] when it is out to 1 when selected.
 *
 * A glyph tab paints its plate itself and the plate is always the selection's tone — at rest that is
 * a disc the size of the glyph's box. Where the whole tab fades ([rest] = 1) the group's own alpha
 * dims that disc, so the plate needs no say in it. Where the tab must not fade, the plate has to
 * carry the dimming instead: painted at full strength it would be the same fill as the selected
 * chip, and a strip of unselected tabs would read as a strip of selected ones.
 */
internal fun categoryGlyphPlateAlpha(progress: Float, rest: Float): Float =
    rest + (1f - rest) * categoryTabPlate(progress)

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
 * A tap is answered by the tab itself: selecting it moves the plate, the artwork's size and its
 * tone, and no Material ripple is drawn over them. The two together read as two competing answers
 * to one tap — the ripple's wash sits exactly where the plate is about to appear.
 */
@Composable
fun CategoryStrip(
    tabs: List<CategoryTab>,
    selectedId: String,
    onSelect: (String) -> Unit,
    imageStore: ImageStore,
    modifier: Modifier = Modifier,
    metrics: CategoryStripMetrics = CATEGORY_STRIP_METRICS,
    divider: StripDivider = StripDivider.NONE,
    /**
     * Whether an unselected tab is drawn smaller and fainter than the selected one. On where the
     * strip is one element among many; off in the floating window, where the tabs are small and
     * the only way to change scope, and a shrunk, half-transparent tab reads as a disabled control
     * rather than as one that is merely not chosen. The selection plate still marks the current tab
     * either way.
     */
    scaleAndFade: Boolean = true,
) {
    val listState = rememberLazyListState()

    // Keeps the selected tab on screen: a screen comes back on whatever tab it was left on, which
    // may be scrolled past the edge the strip is currently showing.
    LaunchedEffect(selectedId, tabs) {
        val index = tabs.indexOfFirst { it.id == selectedId }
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
            items(tabs, key = { it.id }) { tab ->
                CategoryTabItem(
                    tab = tab,
                    selected = tab.id == selectedId,
                    imageStore = imageStore,
                    metrics = metrics,
                    scaleAndFade = scaleAndFade,
                    onClick = { onSelect(tab.id) },
                )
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
 * One tab. The selection is a single [progress]: the plate's tone, the artwork's size and its
 * opacity are three views of one answer to one tap, so they ride one spring and arrive together.
 *
 * A glyph tab's plate is drawn as one shape too — see [categoryGlyphPlateInset] — so it grows out
 * of the disc the glyph rests on instead of a second, same-coloured plate fading over it.
 *
 * Driving them separately is what made the transition feel unsmooth. The plate faded in on the
 * *effects* spring while the icon grew on the *default spatial* one — and the effects spring is
 * much the stiffer of the two, so the tone arrived well before the size did and the tab visibly
 * tinted before it had finished growing. The plate's colour was also read during composition when
 * the size and opacity were already read inside `graphicsLayer`, so the strip recomposed on every
 * frame of the change just to re-tint one background — on the floating window that is while the
 * grid below is rebuilding itself for the new scope, which is exactly when a dropped frame shows.
 *
 * The value is therefore read only inside `graphicsLayer` and `drawBehind`: a selection re-draws
 * two chips instead of recomposing them. The animation also starts at its target —
 * `animateFloatAsState` takes the initial target as the first value — so a tab that composes
 * already selected appears at rest instead of springing up from unselected, which is the pop the
 * old snap-then-animate dance existed to prevent.
 */
@Composable
private fun CategoryTabItem(
    tab: CategoryTab,
    selected: Boolean,
    imageStore: ImageStore,
    metrics: CategoryStripMetrics,
    scaleAndFade: Boolean,
    onClick: () -> Unit,
) {
    val progress = animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        // The host's default spatial spring: the strip used it for the size before this change, so
        // the tempo the eye already knows is kept and only the clock count drops. `spatial` already
        // collapses to a jump when the platform asks for reduced motion.
        animationSpec = spatial<Float>(),
        label = "categoryTabSelection",
    )
    val plateColor = MaterialTheme.colorScheme.secondaryContainer

    // What an unselected tab is drawn at. 1 on both means no shrunk and no half-transparent tab:
    // the plate alone still tells the selected one apart.
    val restScale = if (scaleAndFade) TAB_UNSELECTED_SCALE else 1f
    val restAlpha = if (scaleAndFade) TAB_UNSELECTED_ALPHA else 1f
    // The glyph plate's own resting strength. 1 where the group fades, because the group's alpha
    // already dims the disc; the unselected alpha where it does not, so the disc keeps exactly the
    // faint tone it has always had rather than becoming the selected chip's fill.
    val plateRest = if (scaleAndFade) 1f else TAB_UNSELECTED_ALPHA

    // Whether this tab shows a still of one of its stickers or the plain glyph. The same file test
    // `CategoryAvatar` makes, so the two never disagree about which mark is on screen.
    val hasArtwork = remember(tab.preview, imageStore) {
        tab.preview?.let { stillFileKey(imageStore.root, it.thumbnailKey, it.storageKey) } != null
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
                color = plateColor.copy(alpha = categoryGlyphPlateAlpha(progressNow, plateRest)),
                topLeft = Offset(inset, inset),
                size = Size(size.width - inset * 2f, size.height - inset * 2f),
                cornerRadius = CornerRadius(categoryGlyphPlateCorner(progressNow, metrics).toPx()),
            )
        }
    }

    Box(
        modifier = Modifier
            .size(metrics.slot)
            .selectable(
                selected = selected,
                // No ripple: the plate, scale and tone already answer the tap, and a ripple over
                // the same spot reads as a second answer to it. The indication has to be null as
                // well as the source: a null source alone would let the framework create one and
                // draw the indication anyway.
                interactionSource = null,
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(metrics.plate)
                .graphicsLayer {
                    val scale = categoryTabScale(progress.value, restScale)
                    scaleX = scale
                    scaleY = scale
                    alpha = categoryTabAlpha(progress.value, restAlpha)
                }
                .then(plateModifier),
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
            )
        }
    }
}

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
 * immediately and the animation is composited over it once it has decoded, so the avatar is never a
 * hole while Coil works. The file played is the downscaled copy [AnimatedDisplayCopies] builds, or
 * the original when the original is a container the image loader can play by itself.
 *
 * Both the filesystem check (behind [stillFileKey]) and the request are remembered against the
 * preview, so a row does not stat or rebuild anything while it is recomposing.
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
    val request = remember(avatar, imageStore, context) {
        avatar
            ?.let { stillFileKey(imageStore.root, it.thumbnailKey, it.storageKey) }
            ?.let { categoryAvatarRequest(context, imageStore, it) }
    }
    // A row in the database whose file has gone missing draws nothing, which reads as a broken row;
    // the glyph is the honest answer there too.
    var unusable by remember(request) { mutableStateOf(false) }

    if (request == null || unusable) {
        CategoryAvatarGlyph(
            size = size,
            icon = icon,
            contentDescription = contentDescription,
            background = glyphBackground,
            modifier = modifier,
        )
        return
    }

    // A category whose sticker was imported a moment ago has no copy yet, and the idle sweep may not
    // have reached it. Asking here is what makes the mark start moving now instead of on some later
    // visit — the same reason the grid tile asks for its own copy (see [StickerImage]).
    var builtKey by remember(avatar?.categoryId, animate) { mutableStateOf<String?>(null) }
    LaunchedEffect(avatar?.categoryId, animate) {
        val preview = avatar
        if (animate && preview != null && preview.isAnimated && preview.animatedKey == null) {
            builtKey = AnimatedDisplayCopies.ensure(
                imageStore = imageStore,
                stickerId = preview.categoryId,
                animated = preview.isAnimated,
                storageKey = preview.storageKey,
                mimeType = preview.mimeType,
            )
        }
    }

    val animatedKey = categoryAvatarAnimatedKey(avatar, animate, builtKey)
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
    var animatedReady by remember(animatedKey) { mutableStateOf(false) }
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
            alpha = if (animatedReady) 0f else 1f,
            modifier = Modifier.fillMaxSize(),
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
 * The file a category avatar plays when the sticker behind it animates, or null when it must stay a
 * still.
 *
 * Deliberately the same order a grid tile uses (see [stickerAnimatedKey]): the copy recorded on the
 * row, then the original — and the original only for a container the image loader can play itself.
 * A WebM has no image decoder here, so a category whose newest sticker is a WebM keeps its poster
 * rather than drawing nothing; that is also what the tile does.
 *
 * Pure, so the rule is pinned by a unit test instead of by whatever a device happens to display.
 */
internal fun categoryAvatarAnimatedKey(
    avatar: CategoryPreview?,
    animate: Boolean,
    builtKey: String? = null,
): String? = when {
    avatar == null || !animate || !avatar.isAnimated -> null
    avatar.animatedKey != null -> avatar.animatedKey
    builtKey != null -> builtKey
    else -> avatar.storageKey?.takeIf { MimeTypes.isImage(avatar.mimeType) }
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