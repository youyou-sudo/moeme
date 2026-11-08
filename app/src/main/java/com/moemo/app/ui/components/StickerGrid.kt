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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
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
import kotlin.math.abs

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
private const val SWEEP_HOLD_MS = 110L
private const val SWEEP_DRIFT_PX = 12f
private const val SWEEP_SLOP_PX = 5f
private const val SWEEP_EDGE_RATIO = 0.18f
private const val SWEEP_MIN_EDGE_PX = 72f
private const val SWEEP_MAX_EDGE_PX = 144f
private const val SWEEP_SCROLL_PX = 22f
private const val SWEEP_TICK_MS = 16L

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
) {
    val selecting = selection?.selecting == true
    // Null when no one can store a new count: a grid that cannot save what a pinch chooses has no
    // business moving under the fingers.
    val pinch = if (onColumnsChange != null) {
        rememberPinchedColumns(
            stored = columns,
            enabled = !selecting,
            onColumnsChange = onColumnsChange,
            minColumns = columnRange.first,
            maxColumns = columnRange.last,
        )
    } else {
        null
    }
    val columnCount = pinch?.columns ?: columns.coerceIn(columnRange)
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

    val latestStickers = rememberUpdatedState(stickers)
    // The preview callbacks can change between recompositions while the finger stays down, so the
    // gesture reads them through updated state instead of the values it was built with.
    val latestPreviewStart = rememberUpdatedState(onPreviewStart)
    val latestPreviewChange = rememberUpdatedState(onPreviewChange)
    val latestPreviewEnd = rememberUpdatedState(onPreviewEnd)

    // A pointer position is in the grid's own coordinates, but an item's offset is measured from the
    // content area: the content padding is applied when the item is placed, not baked into its
    // offset. Hit testing therefore has to step over the padding itself — see [gridIndexAt].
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
            stickers = stickers,
            imageStore = imageStore,
            columns = columnCount,
            decodeMax = decodeMax,
            enabled = !selecting && !importing,
        )

        StickerGridLayer(
            stickers = stickers,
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
                // The pinch goes outside the sweep: a column count and a selection are two claims
                // on the same fingers, and the pinch watching the touch first is what keeps a
                // two-finger gesture from being read as a sweep — the sweep only arms once a long
                // press has opened the selection, and the pinch is off by then.
                .then(pinch?.modifier ?: Modifier)
                .sweepSelect(
                    gridState = state,
                    selectionState = selection,
                    idsProvider = { latestStickers.value.map { it.id } },
                    startPaddingPx = startPaddingPx,
                    topPaddingPx = topPaddingPx,
                )
                .previewOnHold(
                    enabled = onPreviewStart != null,
                    gridState = state,
                    startPaddingPx = startPaddingPx,
                    topPaddingPx = topPaddingPx,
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
        items(
            items = stickers,
            key = { it.id },
        ) { sticker ->
            StickerTile(
                sticker = sticker,
                imageStore = imageStore,
                selected = selection?.selectedIds?.contains(sticker.id) == true,
                animate = animate,
                decodeMax = decodeMax,
                saved = savedIds.contains(sticker.id),
                onClick = { onTap(sticker) },
                onLongPress = { onLongPress(sticker) },
                modifier = Modifier.animateItem(
                    fadeInSpec = fadeSpec,
                    placementSpec = placementSpec,
                    fadeOutSpec = fadeSpec,
                ),
                enabled = interactive,
            )
        }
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
) {
    val context = LocalContext.current
    val imageLoader = SingletonImageLoader.get(context)
    val latestStickers = rememberUpdatedState(stickers)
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
                val ahead = if (scrolling) PREFETCH_ROWS else PREFETCH_ROWS_IDLE
                val width = minOf(cols * ahead, PREFETCH_MAX_ITEMS)
                val end = minOf(items.size, lastVisible + 1 + width)
                val size = currentDecodeMax
                withContext(Dispatchers.IO) {
                    for (index in (lastVisible + 1) until end) {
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
    stickerAt: (Int) -> StickerEntity?,
    onStart: (StickerEntity) -> Unit,
    onChange: (StickerEntity) -> Unit,
    onEnd: () -> Unit,
): Modifier = this.pointerInput(enabled, gridState, startPaddingPx, topPaddingPx) {
    if (!enabled) return@pointerInput
    val longPressMs = viewConfiguration.longPressTimeoutMillis
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val index = gridState.indexAt(down.position, startPaddingPx, topPaddingPx)
            ?: return@awaitEachGesture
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
                    val hovered = gridState.indexAt(change.position, startPaddingPx, topPaddingPx)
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

/**
 * Press-and-sweep selection: a press sets an anchor and dragging grows the run between the anchor
 * and the finger, like selecting text — whichever way the finger goes. Moving back towards the
 * anchor retracts the run, and the rows it gives up lose their mark even when they were already
 * selected before the sweep began, so a reversal feels like undoing the same drag instead of
 * growing a second run. Holding near an edge scrolls the grid.
 *
 * The sweep listens even on a grid that is not selecting. There the tile's own long press opens the
 * selection under the finger and this gesture picks the hold up from the selection state: the run
 * the finger already covers is applied the moment the sweep arms, so a hold that grows into a drag
 * selects straight away instead of asking for a second press. That is also why the gesture is keyed
 * on [SelectionState] and not on its `selecting` flag — a flag would tear the coroutine down on the
 * very frame the long press fires.
 */
private fun Modifier.sweepSelect(
    gridState: LazyGridState,
    selectionState: SelectionState?,
    idsProvider: () -> List<String>,
    startPaddingPx: Float,
    topPaddingPx: Float,
): Modifier = this.pointerInput(selectionState, startPaddingPx, topPaddingPx) {
    val selection = selectionState ?: return@pointerInput

    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val startIndex = gridState.indexAt(down.position, startPaddingPx, topPaddingPx)
            ?: return@awaitEachGesture
        if (startIndex !in idsProvider().indices) return@awaitEachGesture

        // A press inside a selection sweeps at once; a press on a bare grid waits for the tile's
        // long press, the only thing that can open a selection there.
        val selectingAtDown = selection.selecting
        var anchor = startIndex
        var focus = startIndex
        var painted = selection.selectedIds
        var armed = false
        var scrollDirection = 0
        var lastPosition = down.position
        val holdUntil = down.uptimeMillis + SWEEP_HOLD_MS

        fun arm() {
            armed = true
            anchor = gridState.indexAt(down.position, startPaddingPx, topPaddingPx) ?: startIndex
            val ids = idsProvider()
            // The anchor joins the sweep: pressing a tile inside a selection picks that tile, and
            // the long press that opened the selection picked it already. A run step alone would
            // not do it — while the finger is still on the anchor the run is empty — so the press
            // makes it selected here.
            painted = selection.selectedIds + listOfNotNull(ids.getOrNull(anchor))
            focus = gridState.indexAt(lastPosition, startPaddingPx, topPaddingPx) ?: anchor
            painted = sweepRange(painted, ids, anchor, anchor, focus)
            selection.setSelection(painted)
        }

        while (true) {
            val event = withTimeoutOrNull(SWEEP_TICK_MS) { awaitPointerEvent() }
            if (event == null) {
                // A quiet tick: the long press that opens a selection sends no event of its own, so
                // this is where a hold that has turned into a sweep is noticed.
                if (!armed && !selectingAtDown && selection.selecting) arm()
                if (armed && scrollDirection != 0) {
                    gridState.dispatchRawDelta(scrollDirection * SWEEP_SCROLL_PX)
                }
                continue
            }

            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) break
            lastPosition = change.position

            if (!armed) {
                if (!selectingAtDown && selection.selecting) {
                    arm()
                } else {
                    // A consumed event means the grid already owns the gesture and is scrolling.
                    if (change.isConsumed) break
                    if (selectingAtDown) {
                        // Inside a selection a vertical drag is still a way to scroll the grid. On a
                        // bare grid it must not be read that way: the long press that opens the
                        // selection ignores the drift, so ending here would lose the gesture the
                        // hold is about to give us.
                        val moved = change.position - down.position
                        val looksVertical =
                            abs(moved.y) > SWEEP_DRIFT_PX && abs(moved.y) > abs(moved.x) * 1.4f
                        if (looksVertical) break
                        val held = change.uptimeMillis >= holdUntil
                        if (abs(moved.x) > SWEEP_SLOP_PX || held) arm()
                    }
                }
            }

            if (armed) {
                event.changes.forEach { it.consume() }
                val index = gridState.indexAt(change.position, startPaddingPx, topPaddingPx)
                if (index != null && index != focus) {
                    painted = sweepRange(painted, idsProvider(), anchor, focus, index)
                    focus = index
                    selection.setSelection(painted)
                }
                scrollDirection = edgeDirection(change.position.y, size.height)
            }
        }
    }
}

private fun edgeDirection(y: Float, height: Int): Int {
    if (height <= 0) return 0
    val zone = (height * SWEEP_EDGE_RATIO).coerceIn(SWEEP_MIN_EDGE_PX, SWEEP_MAX_EDGE_PX)
    return when {
        y < zone -> -1
        y > height - zone -> 1
        else -> 0
    }
}

/**
 * One step of a press-and-sweep: [painted] with the run from [anchor] to [to] applied, given that
 * the finger was over [from] before this move.
 *
 * The run is the same however the finger got there — every row between the anchor and the finger is
 * selected, whichever side of the anchor they lie on — so the first drag can go either way. Moving
 * back towards the anchor takes off the rows the run no longer covers, including rows that were
 * already selected before the sweep began; that is what makes a reversal undo the same drag instead
 * of growing a second run. The anchor stays in the run at every step, which is what keeps a sweep
 * from emptying the selection — and so ending the selection mode — halfway through the drag.
 */
internal fun sweepRange(
    painted: Set<String>,
    ids: List<String>,
    anchor: Int,
    from: Int,
    to: Int,
): Set<String> {
    if (ids.isEmpty()) return painted
    val last = ids.lastIndex
    val oldFrom = minOf(anchor, from).coerceIn(0, last)
    val oldTo = maxOf(anchor, from).coerceIn(0, last)
    val newFrom = minOf(anchor, to).coerceIn(0, last)
    val newTo = maxOf(anchor, to).coerceIn(0, last)
    if (oldFrom == newFrom && oldTo == newTo) return painted
    val out = painted.toMutableSet()
    for (index in oldFrom..oldTo) {
        if (index !in newFrom..newTo) out.remove(ids[index])
    }
    for (index in newFrom..newTo) out.add(ids[index])
    return out
}

/** One visible tile as hit testing sees it: its list index and its bounds in the content area. */
internal data class GridTileBounds(
    val index: Int,
    val offset: IntOffset,
    val size: IntSize,
)

/**
 * The tile under [position], or null when the finger is on the padding between tiles.
 *
 * [position] arrives in the grid's own coordinates, but an item's offset is measured from the start
 * of the *content area*: [androidx.compose.foundation.lazy.grid.LazyGridItemInfo.offset] ignores the
 * content padding, which is applied later, when the item is placed. So the padding has to be
 * subtracted here. Without it, a press anywhere past the top of the first visible row lands one row
 * lower (the padding reads like a row of travel), which is the bug this signature exists for.
 */
internal fun gridIndexAt(
    position: Offset,
    startPaddingPx: Float,
    topPaddingPx: Float,
    tiles: List<GridTileBounds>,
): Int? {
    val x = position.x - startPaddingPx
    val y = position.y - topPaddingPx
    return tiles.firstOrNull { tile ->
        x >= tile.offset.x && x < tile.offset.x + tile.size.width &&
            y >= tile.offset.y && y < tile.offset.y + tile.size.height
    }?.index
}

private fun LazyGridState.indexAt(
    position: Offset,
    startPaddingPx: Float,
    topPaddingPx: Float,
): Int? = gridIndexAt(
    position = position,
    startPaddingPx = startPaddingPx,
    topPaddingPx = topPaddingPx,
    tiles = layoutInfo.visibleItemsInfo.map {
        GridTileBounds(index = it.index, offset = it.offset, size = it.size)
    },
)

// I have nothing but my burger and I want nothing more
