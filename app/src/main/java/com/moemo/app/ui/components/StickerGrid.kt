package com.moemo.app.ui.components

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import coil3.SingletonImageLoader
import com.moemo.app.data.db.StickerEntity
import com.moemo.app.data.repo.GridSettings
import com.moemo.app.media.ImageStore
import com.moemo.app.ui.components.selection.SelectionState
import com.moemo.app.ui.theme.LocalReduceMotion
import com.moemo.app.ui.theme.MotionSpeed
import com.moemo.app.ui.theme.effects
import com.moemo.app.ui.theme.spatial
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private val GAP = 4.dp

/**
 * Where a sticker grid's tiles sit: 16dp either side, and room at the bottom for the corner action.
 *
 * Exported because the skeleton that stands in for a grid has to wear the *same* padding. It did
 * not, and the difference — the grid has no top inset where the skeleton had 8dp — moved the whole
 * list up by 8dp the moment the real tiles replaced the plates.
 *
 * A caller argument on both the grid and the skeleton, not a default on either: 分类's list and the
 * floating window also draw a `SkeletonGrid`, and neither wants a sticker grid's insets.
 */
val STICKER_GRID_PADDING: PaddingValues = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp)

private const val LONG_PRESS_MS = 450L

/** How many rows past the viewport to warm while scrolling, and once it settles. */
private const val PREFETCH_ROWS = 8
private const val PREFETCH_ROWS_IDLE = 24

/**
 * Ceiling on how many items one look-ahead warms, whatever the column count.
 *
 * The rows above are the unit the look-ahead was written in, but a row is not a fixed amount of work:
 * at 9 columns 24 rows is 216 decodes where at 3 columns it is 72, and every one of them is a bitmap
 * the user may never scroll to. The cap keeps the idle warm-up proportional to the screen instead of
 * to the column count.
 */
private const val PREFETCH_MAX_ITEMS = 96

/** Long press timeout used across the app: the same 450ms the gesture controllers use. */
@Composable
fun LongPressTimeout(content: @Composable () -> Unit) {
    val base = LocalViewConfiguration.current
    val custom = remember(base) {
        object : ViewConfiguration by base {
            override val longPressTimeoutMillis: Long = LONG_PRESS_MS
        }
    }
    CompositionLocalProvider(LocalViewConfiguration provides custom, content = content)
}

@Composable
fun StickerGrid(
    stickers: List<StickerEntity>,
    imageStore: ImageStore,
    selection: SelectionState?,
    savedIds: Set<String>,
    onTap: (StickerEntity) -> Unit,
    onLongPress: (StickerEntity) -> Unit,
    /**
     * Hold-to-preview: [onPreviewStart] for the sticker under the finger when the hold begins,
     * [onPreviewChange] when dragging moves the finger onto a different sticker (the preview swaps
     * its artwork instead of travelling), and [onPreviewEnd] when the finger lifts.
     */
    onPreviewStart: ((StickerEntity) -> Unit)? = null,
    onPreviewChange: ((StickerEntity) -> Unit)? = null,
    onPreviewEnd: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    columns: Int = GridSettings.DEFAULT_COLUMNS,
    onColumnsChange: ((Int) -> Unit)? = null,
    /**
     * 这一格网格允许的列数范围。主列表是 3..9，悬浮窗是 2..9——窗口小，2 列还看得清，
     * 3 列在一屏只有一张时会挤。
     */
    columnRange: IntRange = GridSettings.MIN_COLUMNS..GridSettings.MAX_COLUMNS,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    state: LazyGridState = rememberLazyGridState(),
    importing: Boolean = false,
    /**
     * 这一页是不是用户正看着的那一页。三张顶层页在会话里始终 composed（见 AppRoot 的 pager），
     * 所以一页被滑走之后，它的网格仍然在这里——没有这个开关，它还在后台逐帧解码。页面层只回答
     * 「当前 tab 且没有被详情盖住」；窗口是否 resumed、是否开了 reduce motion 在网格里合并
     * （见 [stickerAnimationsAllowed]）。
     */
    active: Boolean = true,
    /**
     * When non-null the grid draws these runs one under the other, each opened by its title row,
     * instead of one flat list: the library as a single long scroll (see [StickerSection]). The
     * rows are then the grid's content and [stickers] is not consulted — grouping is the caller's
     * answer to "which run is this sticker in", and the grid only draws it.
     */
    sections: List<StickerSection>? = null,
    /**
     * The air a section title keeps at its own left and right edges, inside its title row.
     *
     * Zero for a grid whose content is already inset: the home library holds its titles 16dp off
     * the screen edge, level with the tiles. The floating window's grid runs to the window frame —
     * its tiles are meant to — and a title flush against that frame reads as a cut-off glyph, so
     * the window asks for a couple of dp of its own.
     */
    sectionHeaderInset: Dp = 0.dp,
) {
    // A lazy list is one flat stream either way. The sectioned one interleaves title rows with
    // tiles, so a lazy item index is no longer a sticker index; [itemToSticker] is the translation
    // that the gesture layer and the poster warm-up both go through.
    val entries = remember(sections) { sections?.let(::sectionEntries) }
    // Keyed on both: a flat grid's rows change without [entries] existing, and the grouped rows
    // are then the projection of the entries. Cheap either way — it is one pass over a list.
    val gridStickers = remember(entries, stickers) {
        entries?.mapNotNull { (it as? SectionEntry.Tile)?.sticker } ?: stickers
    }
    val itemToSticker: (Int) -> Int? = remember(entries) {
        val list = entries
        { index: Int -> if (list == null) index else stickerIndexOfItem(list, index) }
    }

    val selecting = selection?.selecting == true
    // Page-level + lifecycle gating, deliberately *not* a scroll signal. Pausing on scroll used to
    // swap every tile back to its still poster and dispose the decoded animation, which flashed on
    // each gesture and had to be decoded again on release — Coil never caches an animated result.
    // A page boundary is the one place that is safe: the poster under each animation covers the
    // restart (see [StickerImage]), so a returning page resumes without a blank or a flash.
    val windowResumed = rememberResumed()
    val reduceMotion = LocalReduceMotion.current
    val animate = stickerAnimationsAllowed(
        pageActive = active,
        windowResumed = windowResumed,
        reduceMotion = reduceMotion,
    )

    val latestStickers = rememberUpdatedState(gridStickers)
    // The preview callbacks can change between recompositions while the finger stays down, so the
    // gesture reads them through updated state instead of the values it was built with.
    val latestPreviewStart = rememberUpdatedState(onPreviewStart)
    val latestPreviewChange = rememberUpdatedState(onPreviewChange)
    val latestPreviewEnd = rememberUpdatedState(onPreviewEnd)

    // 捏合与滑动多选是每个贴纸网格共用的手势层；这里只负责把它接到本网格的列表、内边距和选中状态上。
    val gestures = rememberGridGestures(
        storedColumns = columns,
        selection = selection,
        state = state,
        ids = { latestStickers.value.map { it.id } },
        contentPadding = contentPadding,
        onColumnsChange = onColumnsChange,
        columnRange = columnRange,
        itemToSticker = itemToSticker,
    )
    val columnCount = gestures.columns

    // The preview hold hit-tests rows the way the shared sweep does, so it has to step over the same
    // content padding — see [gridIndexAt].
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val startPaddingPx = with(density) { contentPadding.calculateStartPadding(layoutDirection).toPx() }
    val topPaddingPx = with(density) { contentPadding.calculateTopPadding().toPx() }

    BoxWithConstraints(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // The pixels a tile is actually drawn at, measured from the grid's own width rather than
        // assumed from the screen: a 9-column tile is ~101px here where a 3-column one is ~325px,
        // and the floating window's grid is narrower than the screen at the same column count.
        // StickerImage decodes at this size instead of at the 256px poster file, which at 9 columns
        // is 6.4x the pixels of what is on screen — per tile, on every newly visible tile.
        val gapPx = with(density) { GAP.toPx() }
        val endPaddingPx = with(density) { contentPadding.calculateEndPadding(layoutDirection).toPx() }
        val tileWidthPx = (
            (constraints.maxWidth - startPaddingPx - endPaddingPx - gapPx * (columnCount - 1)) /
                columnCount
            ).toInt().coerceAtLeast(1)
        val decodeMax = remember(tileWidthPx) { tileDecodeMax(tileWidthPx) }

        // An import is already saturating the decoder; a selection wants the grid to answer instantly.
        PrefetchStickerPosters(
            state = state,
            stickers = gridStickers,
            imageStore = imageStore,
            columns = columnCount,
            decodeMax = decodeMax,
            enabled = !selecting && !importing,
            itemToSticker = itemToSticker,
        )

        StickerGridLayer(
            stickers = gridStickers,
            entries = entries,
            sectionHeaderInset = sectionHeaderInset,
            imageStore = imageStore,
            selection = selection,
            animate = animate,
            savedIds = savedIds,
            columns = columnCount,
            decodeMax = decodeMax,
            contentPadding = contentPadding,
            state = state,
            modifier = Modifier
                .fillMaxSize()
                // Pinch and sweep come from the shared gesture layer; the preview hold is this grid's
                // own, because only the library peeks at artwork from the grid.
                .then(gestures.modifier)
                .previewOnHold(
                    enabled = onPreviewStart != null,
                    gridState = state,
                    startPaddingPx = startPaddingPx,
                    topPaddingPx = topPaddingPx,
                    itemToSticker = itemToSticker,
                    stickerAt = { index -> latestStickers.value.getOrNull(index) },
                    onStart = { sticker -> latestPreviewStart.value?.invoke(sticker) },
                    onChange = { sticker -> latestPreviewChange.value?.invoke(sticker) },
                    onEnd = { latestPreviewEnd.value?.invoke() },
                ),
            onTap = onTap,
            onLongPress = onLongPress,
        )
    }
}

/**
 * The grid of stickers: a lazy grid at a fixed column count.
 *
 * The count is fixed in the layout sense only — one number per layout pass — because it can also be
 * changed with a two-finger pinch, which re-flows the grid one column at a time. See
 * [rememberPinchedColumns].
 */
@Composable
private fun StickerGridLayer(
    stickers: List<StickerEntity>,
    /** The sectioned list's items, or null for one flat grid of [stickers]. */
    entries: List<SectionEntry>?,
    /** See [StickerGrid]; carried through so the title row can honour it. */
    sectionHeaderInset: Dp,
    imageStore: ImageStore,
    selection: SelectionState?,
    animate: Boolean,
    savedIds: Set<String>,
    columns: Int,
    decodeMax: Int,
    contentPadding: PaddingValues,
    state: LazyGridState,
    modifier: Modifier,
    onTap: (StickerEntity) -> Unit,
    onLongPress: (StickerEntity) -> Unit,
    interactive: Boolean = true,
) {
    // A row that is inserted, removed or moved animates to its new slot — the grid equivalent of the
    // list motion M3 asks for. Size is spatial (it may bounce into place); fading is effects (it may
    // not). Both are read once here rather than per tile, and both collapse under reduced motion.
    val placementSpec = spatial<IntOffset>(MotionSpeed.Default)
    val fadeSpec = effects<Float>(MotionSpeed.Fast)

    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        state = state,
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(GAP),
        verticalArrangement = Arrangement.spacedBy(GAP),
        userScrollEnabled = interactive,
        modifier = modifier,
    ) {
        if (entries == null) {
            items(
                items = stickers,
                key = { it.id },
            ) { sticker ->
                StickerGridTile(
                    sticker = sticker,
                    imageStore = imageStore,
                    selection = selection,
                    animate = animate,
                    decodeMax = decodeMax,
                    savedIds = savedIds,
                    interactive = interactive,
                    onTap = onTap,
                    onLongPress = onLongPress,
                    modifier = Modifier.animateItem(
                        fadeInSpec = fadeSpec,
                        placementSpec = placementSpec,
                        fadeOutSpec = fadeSpec,
                    ),
                )
            }
        } else {
            // The sectioned list: a title row, then that run's tiles. The title takes the whole
            // line — a 1x1 item would be squeezed into one tile's width and would shrink as the
            // pinch adds columns — and it scrolls off with its own run; the strip above the grid is
            // what says which run is on screen.
            entries.forEach { entry ->
                when (entry) {
                    is SectionEntry.Header -> item(
                        key = entry.key,
                        span = { GridItemSpan(maxLineSpan) },
                    ) {
                        SectionHeaderRow(entry, sectionHeaderInset)
                    }

                    is SectionEntry.Tile -> item(key = entry.key) {
                        StickerGridTile(
                            // The entries and this list come from the same sections, so the index
                            // is in range by construction.
                            sticker = stickers[entry.stickerIndex],
                            imageStore = imageStore,
                            selection = selection,
                            animate = animate,
                            decodeMax = decodeMax,
                            savedIds = savedIds,
                            interactive = interactive,
                            onTap = onTap,
                            onLongPress = onLongPress,
                            modifier = Modifier.animateItem(
                                fadeInSpec = fadeSpec,
                                placementSpec = placementSpec,
                                fadeOutSpec = fadeSpec,
                            ),
                        )
                    }
                }
            }
        }
    }
}

/**
 * One tile of a grid, with the selection, saved and press answers every grid that draws the library
 * gives it. The flat grid and the sectioned one both come through here, so the two cannot drift.
 */
@Composable
private fun StickerGridTile(
    sticker: StickerEntity,
    imageStore: ImageStore,
    selection: SelectionState?,
    animate: Boolean,
    decodeMax: Int,
    savedIds: Set<String>,
    interactive: Boolean,
    onTap: (StickerEntity) -> Unit,
    onLongPress: (StickerEntity) -> Unit,
    modifier: Modifier = Modifier,
) {
    StickerTile(
        sticker = sticker,
        imageStore = imageStore,
        selected = selection?.selectedIds?.contains(sticker.id) == true,
        animate = animate,
        decodeMax = decodeMax,
        saved = savedIds.contains(sticker.id),
        onClick = { onTap(sticker) },
        onLongPress = { onLongPress(sticker) },
        modifier = modifier,
        enabled = interactive,
    )
}

/**
 * A section's title row: the one line that says which category the stickers under it are filed in.
 *
 * It is a full-width row of list content, not a pinned one: the title scrolls off with the run it
 * names. A sticky version was removed — the strip above the grid already says which run is on
 * screen, so a title that stayed on top only took a row away from the tiles the eye was on.
 *
 * The count is part of the title because a section can hold nothing: 0 is what tells a user who
 * jumped here from an empty category's tab that they are in the right place, and that it is empty.
 *
 * [inset] is padding inside the row rather than around it: the name may need a little air from a
 * frame it would otherwise touch, while the row itself still spans the grid's content width.
 */
@Composable
private fun SectionHeaderRow(header: SectionEntry.Header, inset: Dp) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { heading() }
            .padding(start = inset, end = inset, top = 16.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = header.title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Text(
            text = header.count.toString(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.outline,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

@Composable
fun StickerTile(
    sticker: StickerEntity,
    imageStore: ImageStore,
    selected: Boolean,
    animate: Boolean,
    // How large this tile is drawn, so the artwork is not decoded at the poster file's full 256px.
    decodeMax: Int = STICKER_DECODE_MAX,
    saved: Boolean,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = MaterialTheme.shapes.small,
) {
    // One source for both gestures: the press feedback reads the same press the click consumes, so a
    // tap is answered once instead of a second detector guessing at it.
    val interaction = remember { MutableInteractionSource() }
    // The press scale and the rounded clip share one graphics layer. A separate `clip()` is a second
    // layer, and this grid has one tile per sticker — a screen of them at 9 columns is ~150 layers
    // the render thread replays per frame, which is exactly the "slow issue draw commands" measured
    // there. Clipping inside the scale is what the two modifiers meant together anyway.
    val press = Modifier.rememberPressFeedback(interaction, clipShape = shape)

    Box(
        modifier = modifier
            .aspectRatio(1f)
            // Outside the clip so the whole rounded tile scales under the finger, background and
            // ripple included, instead of its contents moving inside a fixed plate.
            .then(press)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .semantics { if (selected) stateDescription = "已选中" }
            .then(
                if (enabled) {
                    Modifier.combinedClickable(
                        onClick = onClick,
                        onLongClick = onLongPress,
                        interactionSource = interaction,
                    )
                } else {
                    Modifier
                },
            ),
    ) {
        StickerImage(
            sticker = sticker,
            imageStore = imageStore,
            animate = animate,
            decodeMax = decodeMax,
            // A tile is a clickable node, so it needs a name even when the sticker has no title.
            contentDescription = sticker.title.ifBlank { "表情" },
            modifier = Modifier.fillMaxSize(),
        )
        if (selected) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f)),
            )
            SelectionCheckBadge(modifier = Modifier.align(Alignment.TopEnd))
        }
        AnimatedVisibility(
            visible = saved,
            enter = fadeIn(effects<Float>(MotionSpeed.Fast)) +
                scaleIn(
                    initialScale = 0.6f,
                    animationSpec = spatial<Float>(MotionSpeed.Fast),
                ),
            exit = fadeOut(effects<Float>(MotionSpeed.Fast)) +
                scaleOut(
                    targetScale = 0.6f,
                    animationSpec = spatial<Float>(MotionSpeed.Fast),
                ),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(6.dp),
        ) {
            // A lifted primary disc instead of the old flat inverse-surface dot: it reads as a
            // success mark on top of the artwork, and it springs in and out like the selection badge.
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shadowElevation = 3.dp,
                modifier = Modifier.size(24.dp),
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = "已保存",
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SelectionCheckBadge(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .padding(4.dp)
            .size(20.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Filled.Check,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.size(14.dp),
        )
    }
}

/**
 * Whether a grid's tiles may play, from the three conditions that are not the tile's own.
 *
 * [pageActive] is the page-level answer: this grid is the page the user is actually on and nothing
 * (a pushed detail, the sticker sheet) covers it. It is the signal the old hard-coded `true` was
 * missing — every tab page stays composed, so without it the home grid kept decoding while the user
 * sat on 设置, which is the AnimatedImageTh spin this gate exists to stop. [windowResumed] lets a
 * backgrounded window stop too (a WebM already checks this, a GIF/animated WebP does not). And
 * [reduceMotion] keeps posters still when the system asks for less motion.
 *
 * Not a scroll signal on purpose: pausing mid-scroll swapped tiles to their posters and discarded
 * the decoded animation (Coil caches no animated result), which flashed on every gesture. The grid
 * only starts and stops at page boundaries, where the poster under the animation covers the restart.
 */
internal fun stickerAnimationsAllowed(
    pageActive: Boolean,
    windowResumed: Boolean,
    reduceMotion: Boolean,
): Boolean = pageActive && windowResumed && !reduceMotion

/**
 * Warms the posters just past the viewport so a tile paints from the memory cache as it scrolls
 * into view, instead of decoding on the frame it first appears. This is what keeps the first pass
 * over a freshly opened library from stuttering.
 *
 * The request is built by the same helper the tile uses, including the same decode size, so the
 * warm entry is the one the tile reads; otherwise the look-ahead would decode an image the tile then
 * decodes again. That size is part of Coil's memory-cache key, so the two must be handed the same
 * number and cannot each derive their own.
 */
@Composable
private fun PrefetchStickerPosters(
    state: LazyGridState,
    stickers: List<StickerEntity>,
    imageStore: ImageStore,
    columns: Int,
    decodeMax: Int,
    enabled: Boolean,
    /** Maps a lazy item index to the sticker it draws; a section title row draws none. */
    itemToSticker: (Int) -> Int?,
) {
    val context = LocalContext.current
    val imageLoader = SingletonImageLoader.get(context)
    val latestStickers = rememberUpdatedState(stickers)
    val latestItemToSticker = rememberUpdatedState(itemToSticker)
    val warmed = remember(state) { mutableSetOf<String>() }
    // 列数不进 key，只在 flow 里读：换列只多发一次值，由 distinctUntilChanged 去重。
    val currentColumns by rememberUpdatedState(columns)
    val currentDecodeMax by rememberUpdatedState(decodeMax)

    LaunchedEffect(state, enabled, imageLoader, context) {
        if (!enabled) return@LaunchedEffect
        snapshotFlow {
            val last = state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            Triple(last, state.isScrollInProgress, currentColumns)
        }
            .distinctUntilChanged()
            .collect { (lastVisible, scrolling, cols) ->
                if (lastVisible < 0) return@collect
                val items = latestStickers.value
                val itemOf = latestItemToSticker.value
                // The last item in view can be a section title row (it draws no artwork of its
                // own), so the warm-up starts after the last *sticker* behind it. A viewport with
                // no sticker in it at all warms the start of the list rather than nothing.
                val lastSticker = state.layoutInfo.visibleItemsInfo.asReversed()
                    .firstNotNullOfOrNull { itemOf(it.index) } ?: -1
                val ahead = if (scrolling) PREFETCH_ROWS else PREFETCH_ROWS_IDLE
                val width = minOf(cols * ahead, PREFETCH_MAX_ITEMS)
                val end = minOf(items.size, lastSticker + 1 + width)
                val size = currentDecodeMax
                withContext(Dispatchers.IO) {
                    for (index in (lastSticker + 1) until end) {
                        val sticker = items.getOrNull(index) ?: continue
                        val key = stickerStillKey(imageStore, sticker) ?: continue
                        // The decode size is part of the key the tile will read, so a warm entry at
                        // one size does not cover a tile that is now drawn at another.
                        if (!warmed.add("$size:$key")) continue
                        if (warmed.size > 500) warmed.clear()
                        imageLoader.enqueue(stickerStillRequest(context, imageStore, key, size))
                    }
                }
            }
    }
}

/**
 * How often a still finger is re-checked against the long-press timeout, in milliseconds. A resting
 * finger sends no pointer events, so the timeout cannot be read from events alone.
 */
private const val PREVIEW_TICK_MS = 16L

/**
 * Hold-to-preview: a press that stays put on a tile for the long-press timeout reports [onStart];
 * dragging the held finger onto another tile reports [onChange] for it, so the preview *switches*
 * its artwork the way a chat app's sticker preview does; lifting the finger reports [onEnd].
 *
 * It only observes — nothing here is consumed — so a tap still fills and a scroll still scrolls.
 * Once the hold passes, the tile's own long-press detector consumes the gesture, which is also what
 * keeps the grid from scrolling out from under the finger while it is switching previews.
 */
private fun Modifier.previewOnHold(
    enabled: Boolean,
    gridState: LazyGridState,
    startPaddingPx: Float,
    topPaddingPx: Float,
    /**
     * Maps a lazy item index to the sticker it draws. A section title row draws none, and a press
     * that lands on one is not a peek.
     */
    itemToSticker: (Int) -> Int?,
    stickerAt: (Int) -> StickerEntity?,
    onStart: (StickerEntity) -> Unit,
    onChange: (StickerEntity) -> Unit,
    onEnd: () -> Unit,
): Modifier = this.pointerInput(enabled, gridState, startPaddingPx, topPaddingPx) {
    if (!enabled) return@pointerInput
    val longPressMs = viewConfiguration.longPressTimeoutMillis
    // Hit testing names a lazy item; only a sticker item can be peeked at.
    fun stickerIndexAt(position: Offset): Int? =
        gridState.indexAt(position, startPaddingPx, topPaddingPx)?.let(itemToSticker)

    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val index = stickerIndexAt(down.position) ?: return@awaitEachGesture
        if (stickerAt(index) == null) return@awaitEachGesture
        var previewing = false
        var previewedIndex = index
        try {
            while (true) {
                // Once the preview is up there is nothing left to time: wait for the finger to lift.
                val event = if (previewing) {
                    awaitPointerEvent()
                } else {
                    withTimeoutOrNull(PREVIEW_TICK_MS) { awaitPointerEvent() }
                }
                if (event == null) {
                    // A quiet tick: the finger is resting, so this is where the timeout is noticed.
                    if (!previewing && SystemClock.uptimeMillis() - down.uptimeMillis >= longPressMs) {
                        val sticker = stickerAt(index) ?: break
                        previewing = true
                        onStart(sticker)
                    }
                    continue
                }
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) break
                if (!previewing) {
                    // Past the touch slop this is a scroll, not a hold: the grid keeps the gesture.
                    if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                    if (change.uptimeMillis - down.uptimeMillis >= longPressMs) {
                        val sticker = stickerAt(index) ?: break
                        previewing = true
                        onStart(sticker)
                    }
                } else {
                    // Dragging over another tile switches the preview to it. A finger between tiles
                    // (or off the grid) keeps whatever was previewed last.
                    val hovered = stickerIndexAt(change.position)
                    if (hovered != null && hovered != previewedIndex) {
                        val sticker = stickerAt(hovered)
                        if (sticker != null) {
                            previewedIndex = hovered
                            onChange(sticker)
                        }
                    }
                }
            }
        } finally {
            // The window can be torn down while a peek is up (minimised, service stopped): the layer
            // must not be left on screen with nothing tracking the finger.
            if (previewing) onEnd()
        }
    }
}

// I have nothing but my burger and I want nothing more
