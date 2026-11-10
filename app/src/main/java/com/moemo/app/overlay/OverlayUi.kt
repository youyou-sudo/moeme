package com.moemo.app.overlay

import android.view.ViewGroup
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.moemo.app.AppContainer
import com.moemo.app.data.db.StickerEntity
import com.moemo.app.data.repo.GridSettings
import com.moemo.app.data.repo.OverlaySettings
import com.moemo.app.data.repo.SaveSettings
import com.moemo.app.data.repo.ThemeSettings
import com.moemo.app.data.repo.WindowBounds
import com.moemo.app.media.FillFormat
import com.moemo.app.media.SaveMode
import com.moemo.app.ui.components.COMPACT_STRIP_METRICS
import com.moemo.app.ui.components.CategoryStrip
import com.moemo.app.ui.components.COMPACT_SEARCH_FIELD_HEIGHT
import com.moemo.app.ui.components.SearchField
import com.moemo.app.ui.components.LongPressTimeout
import com.moemo.app.ui.components.StripDivider
import com.moemo.app.ui.components.SkeletonGrid
import com.moemo.app.ui.components.StickerGrid
import com.moemo.app.ui.components.categoriesInDisplayOrder
import com.moemo.app.ui.components.categoryTabs
import com.moemo.app.ui.components.rememberLibraryList
import com.moemo.app.ui.theme.DURATION_SHORT4_MS
import com.moemo.app.ui.theme.EmphasizedAccelerateEasing
import com.moemo.app.ui.theme.LocalReduceMotion
import com.moemo.app.ui.theme.colorSchemeFor
import com.moemo.app.ui.theme.expressiveSpatialSpring
import com.moemo.app.ui.theme.rememberPlatformReduceMotion
import com.moemo.app.ui.theme.whenMotionEnabled
import com.petterp.floatingx.core.FxControl
import com.petterp.floatingx.core.layout.FxGravity
import com.petterp.floatingx.core.layout.FxHorizontal
import com.petterp.floatingx.core.layout.FxVertical
import com.petterp.floatingx.core.update
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Drag bookkeeping for a resize gesture. Screen positions are absolute, so the window moving under
 * the finger does not feed back into the size.
 */
private class ResizeTracker {
    var startLeft = 0f
    var startTop = 0f
    var startWidth = 0f
    var startHeight = 0f
    var startScreenX = 0f
    var startScreenY = 0f

    val startRight: Float get() = startLeft + startWidth
    val startBottom: Float get() = startTop + startHeight

    fun start(
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        screenX: Float,
        screenY: Float,
    ) {
        startLeft = left
        startTop = top
        startWidth = width
        startHeight = height
        startScreenX = screenX
        startScreenY = screenY
    }
}

/** The app theme, resolved the same way for overlay content as for the main activity. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun OverlayTheme(container: AppContainer, content: @Composable () -> Unit) {
    val theme by container.settings.theme.collectAsStateWithLifecycle(initialValue = ThemeSettings())
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val scheme = remember(context, theme, dark) {
        colorSchemeFor(context, theme, dark)
    }
    // The theme is entered from a service, not from an Activity, so the app's LocalReduceMotion —
    // which MoemoTheme provides — never reaches this composition. The platform read below is live,
    // so the window's own motion honours the setting even when it is flipped while the window is
    // hidden. Without an explicit motion scheme this theme would fall back to standard(), and the
    // same CategoryStrip would move at a different tempo here than on the home screen.
    val reduceMotion = rememberPlatformReduceMotion()
    CompositionLocalProvider(LocalReduceMotion provides reduceMotion) {
        MaterialTheme(
            colorScheme = scheme,
            motionScheme = MotionScheme.expressive(),
            content = content,
        )
    }
}

/**
 * The floating ball. Tap toggles the window and long press removes the overlay; both are
 * delivered through the control's listener, so this only draws.
 *
 * What is drawn and what is touched are two boxes: the window keeps Material's 48dp touch target
 * while the ball inside it is drawn at the size the slider asks for, and at 48dp and above they are
 * the same box.
 */
@Composable
fun OverlayBallContent(container: AppContainer) {
    val settings by container.settings.overlay.collectAsStateWithLifecycle(initialValue = OverlaySettings())
    // Reading the preview is what makes the ball shrink under the size slider's finger; the stored
    // setting takes over again as soon as the drag has been written.
    val ballSizeDp = container.overlayBall.drawnSizeDp(settings.ballSizeDp)
    // A percentage rather than dp, so the corner keeps its shape when the ball is resized.
    val ballCornerPercent = container.overlayBall.drawnCornerPercent(settings.ballCornerPercent)
    val shape = RoundedCornerShape(ballCornerRadiusDp(ballSizeDp, ballCornerPercent).dp)
    // A docked ball is drawn fainter so the sliver on screen reads as "put away" rather than as a
    // ball somebody left half off the edge. The fade shares the dock's timing instead of blinking.
    val collapsed = container.overlayBall.collapsed
    val reduceMotion = LocalReduceMotion.current
    val ballAlpha by animateFloatAsState(
        targetValue = if (collapsed) BALL_HALF_HIDDEN_ALPHA else 1f,
        animationSpec = tween(if (reduceMotion) 0 else BALL_FADE_MS),
        label = "ballAlpha",
    )
    Box(
        modifier = Modifier.size(ballTouchTargetDp(ballSizeDp.roundToInt()).dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(ballSizeDp.dp)
                .graphicsLayer { alpha = ballAlpha }
                .clip(shape),
        ) {
            val imagePath = settings.ballImagePath
            if (imagePath != null && File(imagePath).exists()) {
                val context = LocalContext.current
                AsyncImage(
                    model = ImageRequest.Builder(context).data(File(imagePath)).build(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "记",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
        }
    }
}

/**
 * The floating sticker window: a draggable header, a search field and the sticker grid. There is no
 * visible resize handle; dragging any border or corner resizes, and while a resize drag is active
 * the window wears a blue outline. The window's position is owned by the library; its size is owned
 * here, and the library keeps the anchored edge fixed as the content resizes.
 */
@Composable
fun OverlayWindowContent(
    container: AppContainer,
    control: FxControl,
    keyboard: KeyboardFocusFeature,
    windowState: OverlayWindowState,
    initialSize: WindowBounds,
    onSizeCommitted: (WindowBounds) -> Unit,
    onClose: () -> Unit,
    onOpenApp: () -> Unit,
    onPreviewStart: (StickerEntity) -> Unit,
    onPreviewChange: (StickerEntity) -> Unit,
    onPreviewEnd: () -> Unit,
    onExitFinished: () -> Unit,
) {
    val density = LocalDensity.current

    // The window's size in pixels. It is applied to the content view's layout params, which is the
    // non-proportional, platform-level way to size a WRAP_CONTENT window: the library's window just
    // follows, instead of Compose having to re-measure a fixed box on every drag frame.
    var sizePx by remember(initialSize) {
        mutableStateOf(IntSize(initialSize.width, initialSize.height))
    }

    LaunchedEffect(sizePx) {
        val view = control.contentView ?: return@LaunchedEffect
        val lp = view.layoutParams
        if (lp != null) {
            lp.width = sizePx.width
            lp.height = sizePx.height
            view.layoutParams = lp
        } else {
            view.layoutParams = ViewGroup.LayoutParams(sizePx.width, sizePx.height)
        }
    }

    // True while a resize drag is in flight; drives the blue outline feedback.
    var resizing by remember { mutableStateOf(false) }

    // Drag bookkeeping. The finger is tracked in absolute screen coordinates (see resizeGestures),
    // so a window that moves under the finger cannot feed back into the size.
    val tracker = remember { ResizeTracker() }

    fun commitSize() {
        onSizeCommitted(
            WindowBounds(x = 0, y = 0, width = sizePx.width, height = sizePx.height),
        )
    }

    fun beginResize(handle: ResizeHandle, screen: Offset) {
        val position = control.position
        val area = control.host.bounds().rect
        val width = sizePx.width.toFloat()
        val height = sizePx.height.toFloat()
        tracker.start(
            left = position.x,
            top = position.y,
            width = width,
            height = height,
            screenX = screen.x,
            screenY = screen.y,
        )
        resizing = true
        // Anchor the sides that must not move, once. The library keeps them put while the size
        // changes, so the far edge stays fixed as the window grows from the dragged edge.
        val horizontal = if (handle.keepLeft) FxHorizontal.START else FxHorizontal.END
        val vertical = if (handle.keepTop) FxVertical.TOP else FxVertical.BOTTOM
        val dx = if (handle.keepLeft) position.x - area.left else area.right - position.x - width
        val dy = if (handle.keepTop) position.y - area.top else area.bottom - position.y - height
        control.update {
            anchor(FxGravity.of(horizontal, vertical), dx = dx, dy = dy)
        }
    }

    fun endResize() {
        resizing = false
        commitSize()
    }

    /**
     * Resizes from a border or corner. The dragged edge follows the finger and the opposite edge
     * stays put (the library is anchored to it in [beginResize]). [screen] is the finger's absolute
     * screen position, so the moving window cannot inflate the drag.
     */
    fun resizeBy(handle: ResizeHandle, screen: Offset) {
        val area = control.host.bounds().rect
        val minSize = with(density) { 240.dp.toPx() }
        val dragX = screen.x - tracker.startScreenX
        val dragY = screen.y - tracker.startScreenY

        val affectsWidth = handle != ResizeHandle.BOTTOM
        val affectsHeight = handle != ResizeHandle.LEFT && handle != ResizeHandle.RIGHT

        var width = tracker.startWidth
        if (affectsWidth) {
            val room = if (handle.keepLeft) area.right - tracker.startLeft else tracker.startRight - area.left
            width = (if (handle.keepLeft) tracker.startWidth + dragX else tracker.startWidth - dragX)
                .coerceIn(minSize, room.coerceAtLeast(minSize))
        }

        var height = tracker.startHeight
        if (affectsHeight) {
            val room = if (handle.keepTop) area.bottom - tracker.startTop else tracker.startBottom - area.top
            height = (if (handle.keepTop) tracker.startHeight + dragY else tracker.startHeight - dragY)
                .coerceIn(minSize, room.coerceAtLeast(minSize))
        }

        sizePx = IntSize(width.roundToInt(), height.roundToInt())
    }

    var query by windowState.queryState
    // The window draws the same long sectioned list the home screen does, so it reads the same two
    // flows: the whole library (narrowed by the search text) and 最近使用 for its first section.
    val searching = query.isNotBlank()
    val flow = remember(query) { container.stickers.observe(query) }
    val stickers by flow.collectAsStateWithLifecycle(initialValue = emptyList())
    val recentFlow = remember(query) { container.stickers.observeRecentlyUsed(query) }
    val recent by recentFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        flow.first()
        ready = true
    }
    // 小窗默认用自己的列数：捏合改的是这个窗口，不是主列表——主列表下限 3 列，而窗口的密度
    // 是另一回事。打开「同步小窗与主应用的图片列数」后，小窗实时跟随主列表的列数，两处共用一个数。
    val windowSettings by container.settings.overlay
        .collectAsStateWithLifecycle(initialValue = OverlaySettings())
    val gridSettings by container.settings.grid
        .collectAsStateWithLifecycle(initialValue = GridSettings())
    // 同步时列的取值范围也跟着换成主列表的 3..9：小窗自己的 2 列下限在主列表里没有对应档位，
    // 写进去会被 clamp 掉，两边就对不上了。
    val windowColumns = windowSettings.drawnWindowColumns(gridSettings.columns)
    val windowColumnRange = if (windowSettings.syncWindowColumnsWithGrid) {
        GridSettings.MIN_COLUMNS..GridSettings.MAX_COLUMNS
    } else {
        OverlaySettings.MIN_WINDOW_COLUMNS..OverlaySettings.MAX_WINDOW_COLUMNS
    }
    val saveSettings by container.settings.save.collectAsStateWithLifecycle(initialValue = SaveSettings())
    val categories by container.categories.observeAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val categoryDynamicOrder by container.settings.categoryDynamicOrder
        .collectAsStateWithLifecycle(initialValue = false)
    val categoryUsage by container.stickers.observeCategoryUsage()
        .collectAsStateWithLifecycle(initialValue = emptyMap())
    val previews by container.stickers.observeCategoryPreviews()
        .collectAsStateWithLifecycle(initialValue = emptyMap())
    val categoryCounts by container.stickers.observeCategoryCounts()
        .collectAsStateWithLifecycle(initialValue = emptyMap())
    // Whether 最近使用 has anything to show; the tab exists only after the first use.
    val usedCount by container.stickers.observeUsedCount().collectAsStateWithLifecycle(initialValue = 0)
    val orderedCategories = remember(categories, categoryUsage, categoryDynamicOrder) {
        categoriesInDisplayOrder(categories, categoryUsage, categoryDynamicOrder)
    }
    val tabs = remember(orderedCategories, previews, categoryCounts, usedCount) {
        categoryTabs(orderedCategories, previews, categoryCounts[null] ?: 0, usedCount)
    }
    val scope = rememberCoroutineScope()
    // The message is kept after it hides so the exit animation still has something to draw. A new
    // message replaces it and restarts the timer.
    var message by remember { mutableStateOf<OverlayMessage?>(null) }
    var messageVisible by remember { mutableStateOf(false) }
    var savedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    // Whether the little format list under the caption button is open. It is window chrome.
    var formatMenuOpen by remember { mutableStateOf(false) }
    // Whether a category tab is being dragged. Hoisted out of the strip because the window's resize
    // gesture is decided at the root: a drag that already holds a tab must not resize the window.
    var reorderingTabs by remember { mutableStateOf(false) }
    val gridState = windowState.gridState
    // One long list, sectioned by the strip: the tabs are the list's table of contents and a tap
    // jumps to a title row. A search is a flat list of hits with no strip to jump anywhere.
    val library = rememberLibraryList(tabs, stickers, recent, searching, gridState)
    val section = library.section
    // The search field tucks itself away while the grid is pulled up — the list travelling further
    // down — and slides back the moment it is pulled down, the way a phone's own toolbar behaves.
    // It never hides out from under a focused caret: the keyboard is up and the query is in use.
    var searchHidden by remember { mutableStateOf(false) }
    var searchFocused by remember { mutableStateOf(false) }
    LaunchedEffect(gridState) {
        var lastIndex = gridState.firstVisibleItemIndex
        var lastOffset = gridState.firstVisibleItemScrollOffset
        snapshotFlow { gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset }
            .collect { (index, offset) ->
                when {
                    // Back at the very top there is nothing above the field: show it again.
                    index == 0 && offset == 0 -> searchHidden = false
                    index > lastIndex || (index == lastIndex && offset > lastOffset) -> searchHidden = true
                    index < lastIndex || (index == lastIndex && offset < lastOffset) -> searchHidden = false
                }
                lastIndex = index
                lastOffset = offset
            }
    }

    // Opening grows the window into place; closing shrinks and fades it before the service hides
    // the system window. The callback is what makes the close two-phase, so the exit is visible
    // instead of the window disappearing on the frame of the tap.
    val open by windowState.open
    val appear = remember { Animatable(0f) }
    var hasOpened by remember { mutableStateOf(false) }
    // Captured here because the effect body is not a composable scope and so cannot read the
    // reduced-motion flag itself.
    val appearSpec = expressiveSpatialSpring<Float>().whenMotionEnabled()
    // 最近使用 is a section of the long list, so it is on screen from the first frame of every
    // open. Settling its order as the window closes keeps that first frame right, instead of
    // letting the section re-order itself under the entrance animation.
    LaunchedEffect(open) { if (!open) container.stickers.commitRecentOrder() }

    LaunchedEffect(open) {
        if (open) {
            hasOpened = true
            // Geometry takes the M3 expressive spatial spring and lands with a little bounce,
            // rather than a hand-authored curve.
            appear.animateTo(1f, appearSpec)
        } else if (hasOpened) {
            appear.animateTo(
                targetValue = 0f,
                animationSpec = tween(
                    durationMillis = DURATION_SHORT4_MS,
                    easing = EmphasizedAccelerateEasing,
                ),
            )
            onExitFinished()
        }
    }

    LaunchedEffect(message, messageVisible) {
        if (message == null || !messageVisible) return@LaunchedEffect
        delay(MESSAGE_VISIBLE_MS)
        messageVisible = false
    }

    fun flashSaved(ids: Set<String>) {
        savedIds = savedIds + ids
        scope.launch {
            delay(1600)
            savedIds = savedIds - ids
        }
    }

    fun showMessage(text: String, kind: OverlayMessageKind) {
        message = OverlayMessage(text, kind)
        messageVisible = true
    }

    fun save(stickers: List<StickerEntity>, mode: SaveMode) {
        if (stickers.isEmpty()) return
        val ids = stickers.map { it.id }.toSet()
        scope.launch {
            val outcome = saveStickers(container, stickers, mode)
            if (outcome.total == 0) {
                showMessage(outcome.message ?: "保存失败", OverlayMessageKind.ERROR)
                return@launch
            }
            if (outcome.saved > 0) flashSaved(ids)
            val kind = when {
                outcome.failed > 0 -> OverlayMessageKind.ERROR
                outcome.saved == 0 -> OverlayMessageKind.INFO
                else -> OverlayMessageKind.SUCCESS
            }
            val format = saveSettings.fillFormat.label
            val text = when (mode) {
                SaveMode.LOAD -> when {
                    outcome.failed > 0 -> "已装填 ${outcome.total} 张 · ${outcome.failed} 张失败"
                    outcome.saved == 0 -> "已在装填目录"
                    stickers.size == 1 -> "已装填 · $format"
                    else -> "已装填 ${outcome.total} 张 · $format"
                }

                SaveMode.DOWNLOAD -> when {
                    outcome.failed > 0 -> "已下载 ${outcome.total} 张 · ${outcome.failed} 张失败"
                    outcome.saved == 0 -> "已在相册中"
                    stickers.size == 1 -> "已下载"
                    else -> "已下载 ${outcome.total} 张"
                }
            }
            showMessage(text, kind)
        }
    }

    // The bottom bar covers the window's bottom corners, which is exactly where a corner drag starts,
    // so its height goes to the gesture layer: a drag that begins on the strip is arbitrated by
    // direction — along the tabs it scrolls them, leaning up it resizes. 0 = no strip, no arbitration.
    val stripVisible = tabs.size > 1 && !searching
    val stripHeightPx = with(density) {
        if (stripVisible) COMPACT_STRIP_METRICS.height.toPx() else 0f
    }
    // The room the floating search bar takes from the grid: the field plus the air around it.
    val searchBand = COMPACT_SEARCH_FIELD_HEIGHT + (SEARCH_BAND_PADDING_DP * 2).dp
    // A few dp of vertical travel makes the enter/exit feel like the window is being lifted in
    // rather than merely fading.
    val enterLiftPx = with(density) { WINDOW_ENTER_LIFT_DP.dp.toPx() }

    Box(
        Modifier
            .fillMaxSize()
            .resizeGestures(
                stripHeightPx = stripHeightPx,
                // Read inside the gesture loop, so a drag that starts as a reorder keeps the strip
                // even when the finger leans past the resize threshold.
                stripReorderActive = { reorderingTabs },
                onResizeStart = ::beginResize,
                onResize = ::resizeBy,
                onResizeEnd = ::endResize,
            ),
    ) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = if (resizing) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
            modifier = Modifier
                .fillMaxSize()
                // Transparent ring around the visible window. It is part of the system window, so the
                // resize zones reach outside the visible border by this much.
                .padding(WINDOW_MARGIN_DP.dp)
                .graphicsLayer {
                    val progress = appear.value
                    alpha = progress
                    scaleX = 0.9f + 0.1f * progress
                    scaleY = 0.9f + 0.1f * progress
                    translationY = (1f - progress) * enterLiftPx
                    transformOrigin = TransformOrigin(0.5f, 0.5f)
                },
        ) {
            Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(HEADER_HEIGHT_DP.dp)
                        .padding(horizontal = HEADER_PADDING_DP.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Left action: "maximize" — open the full app. It collapses the floating
                    // window first so the app is not left with the small window on top of it.
                    WindowCaptionButton(
                        glyph = WindowGlyph.MAXIMIZE,
                        contentDescription = "打开主界面",
                        onClick = {
                            formatMenuOpen = false
                            onOpenApp()
                        },
                    )
                    Spacer(Modifier.weight(1f))
                    // Middle action: choose the format a fill writes. The button itself is the
                    // mode readout, so the bar does not need a label.
                    FillFormatButton(
                        format = saveSettings.fillFormat,
                        expanded = formatMenuOpen,
                        onClick = { formatMenuOpen = !formatMenuOpen },
                    )
                    Spacer(Modifier.weight(1f))
                    // Right action: "minimize" — collapse the window back into the floating ball.
                    WindowCaptionButton(
                        glyph = WindowGlyph.MINIMIZE,
                        contentDescription = "最小化悬浮窗",
                        onClick = {
                            formatMenuOpen = false
                            onClose()
                        },
                    )
                }

                // The search bar floats in this box rather than taking a row of the column: a bar
                // that comes and goes must not resize what it sits over, or every sticker under it
                // would shift each time it appeared.
                Box(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        // The bar leaves by sliding up, and this is where that stops: above it is
                        // the caption row, which it slides away behind.
                        .clipToBounds(),
                ) {
                    // The same list the home screen draws: the shared StickerGrid, so the window
                    // gets the library's tiles, gaps, motion, poster prefetch and pinch instead of a
                    // second copy of them. With 同步 on, the count is the main list's and a pinch
                    // here writes it back; otherwise the window keeps its own count.
                    LongPressTimeout {
                        if (!ready) {
                            SkeletonGrid(
                                columns = windowColumns,
                                columnRange = windowColumnRange,
                            )
                        } else {
                            StickerGrid(
                                stickers = stickers,
                                // Non-null draws the library as one long sectioned list; a search
                                // clears it and leaves the flat list of hits.
                                sections = library.sections,
                                imageStore = container.images,
                                // The window has no multi-select: a press-and-hold is a preview, and a
                                // release must never also fill the sticker that was just previewed.
                                selection = null,
                                savedIds = savedIds,
                                onTap = { sticker -> save(listOf(sticker), SaveMode.LOAD) },
                                // Non-null on purpose: the tile's own long press then consumes the
                                // gesture until the finger lifts, so the peek cannot fall through to a tap.
                                onLongPress = {},
                                onPreviewStart = onPreviewStart,
                                onPreviewChange = onPreviewChange,
                                onPreviewEnd = onPreviewEnd,
                                columns = windowColumns,
                                onColumnsChange = { columns ->
                                    // 同步时小窗和主列表是同一个数，捏合就写回主列表；否则只改窗口。
                                    scope.launch {
                                        if (windowSettings.syncWindowColumnsWithGrid) {
                                            container.settings.setGridColumns(columns)
                                        } else {
                                            container.settings.setWindowColumns(columns)
                                        }
                                    }
                                },
                                columnRange = windowColumnRange,
                                // The floating search bar's band, always reserved so hiding the bar
                                // moves nothing. Scrolled tiles pass under it like any other floating
                                // header.
                                contentPadding = PaddingValues(top = searchBand),
                                // The window's tiles are meant to run to its frame; a section title
                                // flush against that frame reads as a cut-off glyph, so the name keeps
                                // a couple of dp of its own. Home has its own 16dp grid inset and
                                // leaves this at zero.
                                sectionHeaderInset = 3.dp,
                                state = gridState,
                            )
                        }
                    }

                    SearchBarOverlay(
                        visible = !searchHidden || searchFocused,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .fillMaxWidth(),
                    ) {
                        // An opaque plate under the field, or the wall of stickers would read
                        // through the pill while it is on its way out.
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            SearchField(
                                query = query,
                                onQueryChange = { query = it },
                                // The window is small, so its field is smaller again than a full
                                // screen's.
                                height = COMPACT_SEARCH_FIELD_HEIGHT,
                                // FloatingX keeps system windows unfocusable; a focused field has to
                                // say so, or the keyboard never comes up.
                                onFocusChanged = { focused ->
                                    searchFocused = focused
                                    keyboard.setFocusable(focused)
                                },
                                modifier = Modifier.padding(
                                    start = 12.dp,
                                    end = 12.dp,
                                    top = SEARCH_BAND_PADDING_DP.dp,
                                    bottom = SEARCH_BAND_PADDING_DP.dp,
                                ),
                            )
                        }
                    }

                    // The success/notice pill floats over the grid instead of taking a row of the
                    // column: a message that comes and goes must not resize the wall of stickers.
                    OverlayMessageHost(
                        visible = messageVisible,
                        message = message,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }

                // The bottom bar: the strip the home screen hangs under its app name, here along the
                // window's lower edge — the one place a thumb already rests, which is what a window
                // floating over another app is for. It is the long list's table of contents: a tab
                // jumps to that section's title row, and the plate follows the scroll.
                AnimatedVisibility(visible = stripVisible) {
                    CategoryStrip(
                        tabs = tabs,
                        selectedId = section?.id ?: "",
                        onSelect = { id ->
                            val target = library.headerItem(id)
                            if (target >= 0) {
                                // A tab is a request to go somewhere: land the section's title row
                                // at the top of the grid in one step. The window keeps its scroll
                                // position across open/close, so this is the only way it moves.
                                scope.launch { gridState.scrollToItem(target) }
                            }
                        },
                        // 长按拖动分类图标排序，与首页顶栏、分类页写的是同一张 categories 表。
                        // 开了分类动态顺序时，手动拖动先落地用户拖出来的顺序，再关掉动态顺序；
                        // 悬浮窗是独立窗口，只给提示，没有可跳回的应用内设置页。
                        onReorder = { ids ->
                            scope.launch {
                                if (container.categories.reorderManually(ids)) {
                                    showMessage("已关闭分类动态顺序", OverlayMessageKind.INFO)
                                }
                            }
                        },
                        imageStore = container.images,
                        metrics = COMPACT_STRIP_METRICS,
                        divider = StripDivider.TOP,
                        // 悬浮窗是一个独立窗口：它只在这扇窗开着时被组合，窗口自身的生命周期已经决定
                        // 了它何时可见，没有「被别的页盖住」这回事，所以这里恒为活跃。T1 的网格在
                        // 悬浮窗里也用默认 active=true，保持一致。
                        active = true,
                        // 拖动分类时告诉窗口这一笔不属于缩放：底栏正好压着下边缘与两个下角的
                        // 触发带，手指稍微斜一点就会把排序变成改窗口大小。
                        onReorderDragState = { reorderingTabs = it },
                    )
                }
                }

            if (formatMenuOpen) {
                // A dismiss layer under the menu: tapping the wall of stickers should close the
                // list, not also fill whichever sticker the finger happened to land on.
                Box(
                    Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) { detectTapGestures { formatMenuOpen = false } },
                )
                FillFormatMenu(
                    current = saveSettings.fillFormat,
                    onSelect = { format ->
                        formatMenuOpen = false
                        showMessage("填充格式 · " + format.label, OverlayMessageKind.INFO)
                        scope.launch { container.settings.setFillFormat(format) }
                    },
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = (HEADER_HEIGHT_DP + 2).dp),
                )
            }

            }
        }
    }
}

/** The two things the window's own caption bar can do, drawn the way a desktop window draws them. */
private enum class WindowGlyph { MINIMIZE, MAXIMIZE }

/**
 * The floating search bar: it slides up behind the caption row when the grid is pulled up, and
 * slides back out when the grid is pulled down.
 *
 * It is a composable of its own rather than an [AnimatedVisibility] written in place, and that is
 * not a matter of taste: inside the window's column the scoped overload would be picked, and the
 * scope is needed anyway to keep the hidden bar out of the composition. A bar that is merely
 * invisible still takes its share of the taps, and it would be sitting right on the caption buttons.
 */
@Composable
private fun SearchBarOverlay(
    visible: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = slideInVertically(tween(SEARCH_TOGGLE_MS)) { -it } + fadeIn(tween(SEARCH_TOGGLE_MS)),
        exit = slideOutVertically(tween(SEARCH_TOGGLE_MS)) { -it } + fadeOut(tween(SEARCH_TOGGLE_MS)),
    ) {
        content()
    }
}

private val CAPTION_BUTTON_DP = 40.dp
private val CAPTION_BUTTON_CORNER_DP = 4.dp
private val CAPTION_GLYPH_DP = 12.dp
private val CAPTION_GLYPH_STROKE_DP = 1.2.dp

/**
 * A caption button: the glyph carries the whole meaning, so nothing is labelled and the bar stays
 * as short as the chrome around it. Drawn rather than taken from the Material icon set, whose
 * minimize is a rule far shorter than its maximize and whose "open in full" is a pair of arrows
 * rather than the window outline desktop users reach for.
 */
@Composable
private fun WindowCaptionButton(
    glyph: WindowGlyph,
    contentDescription: String,
    onClick: () -> Unit,
) {
    val tint = MaterialTheme.colorScheme.onSurface
    Box(
        modifier = Modifier
            .size(CAPTION_BUTTON_DP)
            .clip(RoundedCornerShape(CAPTION_BUTTON_CORNER_DP))
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(
            Modifier
                .size(CAPTION_GLYPH_DP)
                .semantics { this.contentDescription = contentDescription },
        ) {
            val stroke = CAPTION_GLYPH_STROKE_DP.toPx()
            when (glyph) {
                // Minimize: one rule across the middle.
                WindowGlyph.MINIMIZE -> drawLine(
                    color = tint,
                    start = Offset(0f, size.height / 2f),
                    end = Offset(size.width, size.height / 2f),
                    strokeWidth = stroke,
                )
                // Maximize (here: "fill the screen", i.e. open the app): a hollow square.
                WindowGlyph.MAXIMIZE -> drawRect(
                    color = tint,
                    topLeft = Offset(stroke / 2f, stroke / 2f),
                    size = Size(size.width - stroke, size.height - stroke),
                    style = Stroke(width = stroke),
                )
            }
        }
    }
}

/**
 * The format a fill writes, shown as the mode in English capitals. The whole button is the readout:
 * the caption bar is only [CAPTION_BUTTON_DP] tall, so a second label would not fit or be read.
 */
@Composable
private fun FillFormatButton(
    format: FillFormat,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .height(CAPTION_BUTTON_DP)
            .clip(RoundedCornerShape(CAPTION_BUTTON_CORNER_DP))
            .background(
                if (expanded) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
            )
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = "填充格式，当前 " + format.label
            },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                text = format.label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.5.sp,
                color = if (expanded) {
                    MaterialTheme.colorScheme.onSecondaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
            Icon(
                imageVector = Icons.Filled.ArrowDropDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

/**
 * The list under [FillFormatButton]. It is drawn inside the floating window rather than in a Compose
 * popup: a system-overlay window cannot draw or receive touches outside its own bounds, and a popup
 * from a service context would have to become another window just to show four short rows.
 */
@Composable
private fun FillFormatMenu(
    current: FillFormat,
    onSelect: (FillFormat) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.width(124.dp),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        tonalElevation = 3.dp,
        shadowElevation = 8.dp,
    ) {
        Column(Modifier.padding(vertical = 4.dp)) {
            FillFormat.entries.forEach { format ->
                val selected = format == current
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(36.dp)
                        .clickable(role = Role.Button) { onSelect(format) }
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = format.label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = if (selected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        modifier = Modifier.weight(1f),
                    )
                    if (selected) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
    }
}

/** How a floating notice reads: success, neutral information, or a failure. */
private enum class OverlayMessageKind { SUCCESS, INFO, ERROR }

/**
 * The message currently being shown; kept after hiding so the exit animation still has content.
 * Deliberately not a data class: identity equality makes two identical messages count as a new
 * event, which restarts the visibility timer when the same sticker is filled twice in a row.
 */
private class OverlayMessage(val text: String, val kind: OverlayMessageKind)

/**
 * Hosts the notice animation outside the enclosing Column's scope. Called from inside the grid's
 * Box: a scoped `AnimatedVisibility` would otherwise be resolved against the Column receiver and
 * rejected by Compose's DSL markers.
 */
@Composable
private fun OverlayMessageHost(
    visible: Boolean,
    message: OverlayMessage?,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible && message != null,
        modifier = modifier,
        enter = fadeIn(tween(MESSAGE_ANIM_MS)) +
            slideInVertically(tween(MESSAGE_ANIM_MS)) { it / 2 },
        exit = fadeOut(tween(MESSAGE_ANIM_MS)) +
            slideOutVertically(tween(MESSAGE_ANIM_MS)) { it / 2 },
    ) {
        // Filling sticker after sticker replaces the notice several times a second; without a
        // swap animation the text simply changes and the user cannot tell a new notice from the
        // old one. The leaving pill clears first, then the new one fades in.
        AnimatedContent(
            // Null while the pill is hidden: an arriving notice must not flash the stale one while
            // the pill slides in, and with a null initial state there is nothing to fade out.
            targetState = if (visible) message else null,
            transitionSpec = {
                if (initialState == null) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else {
                    fadeIn(
                        tween(
                            durationMillis = MESSAGE_SWAP_ENTER_MS,
                            delayMillis = MESSAGE_SWAP_EXIT_MS,
                        ),
                    ) togetherWith fadeOut(tween(durationMillis = MESSAGE_SWAP_EXIT_MS))
                }
            },
            contentAlignment = Alignment.Center,
            label = "overlay-notice-swap",
        ) { notice ->
            notice?.let { OverlayMessagePill(it) }
        }
    }
}

/**
 * The notice that floats over the grid after a fill. A pill rather than a bare text row: it reads as
 * one object, carries its own icon and tone, and its shadow lifts it off the wall of stickers.
 */
@Composable
private fun OverlayMessagePill(message: OverlayMessage) {
    val (container, content) = when (message.kind) {
        OverlayMessageKind.SUCCESS ->
            MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer

        OverlayMessageKind.INFO ->
            MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer

        OverlayMessageKind.ERROR ->
            MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
    }
    val icon = when (message.kind) {
        OverlayMessageKind.SUCCESS -> Icons.Filled.CheckCircle
        OverlayMessageKind.INFO -> Icons.Outlined.Info
        OverlayMessageKind.ERROR -> Icons.Filled.Warning
    }

    Surface(
        shape = RoundedCornerShape(50),
        color = container,
        contentColor = content,
        tonalElevation = 3.dp,
        shadowElevation = 6.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = message.text,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Opacity of the ball while it is docked half off a screen edge. */
private const val BALL_HALF_HIDDEN_ALPHA = 0.7f

/** How long the ball takes to fade between full and docked opacity. */
private const val BALL_FADE_MS = 160

/** How far below its resting place the window starts (and returns to) while entering/exiting, in dp. */
private const val WINDOW_ENTER_LIFT_DP = 10

/** How long a notice stays before it slides away. */
private const val MESSAGE_VISIBLE_MS = 1800L

/** Enter/exit duration for that notice. */
private const val MESSAGE_ANIM_MS = 180

/** How long the outgoing notice takes to clear before the next one starts fading in. */
private const val MESSAGE_SWAP_EXIT_MS = 120

/** How long the arriving notice takes to fade in once the old one has cleared. */
private const val MESSAGE_SWAP_ENTER_MS = 180

internal const val EDGE_TOUCH_DP = 28
internal const val CORNER_TOUCH_DP = 48

/**
 * The window's caption bar. It is chrome, not content, so it stands at the height of a desktop
 * title bar instead of the 48dp a Material touch row would ask for: the stickers below are what the
 * window is for, and every dp spent on the bar is one the grid does not get.
 */
internal const val HEADER_HEIGHT_DP = 40

/** Side inset of the caption buttons, so they are not flush with the window's edge. */
private const val HEADER_PADDING_DP = 4

/** Air above and below the floating search field, so it neither crowds the bar nor the first row. */
private const val SEARCH_BAND_PADDING_DP = 4

/** How long the search field takes to roll up or down. */
private const val SEARCH_TOGGLE_MS = 180

/** Transparent border kept around the visible window so the resize zones reach outside it, in dp. */
internal const val WINDOW_MARGIN_DP = 16

/**
 * How far down from the window's top the move/resize split runs, in dp: the caption bar only, which
 * is the transparent margin plus the bar itself. Matches the service's drag region.
 */
internal const val HEADER_ZONE_DP = WINDOW_MARGIN_DP + HEADER_HEIGHT_DP

/**
 * Invisible resize gesture layer, installed on the window's root box so it is an ancestor of the
 * content: it sees every touch first (Initial pass) but claims a gesture only once it turns into a
 * drag past touch slop. A plain tap is never consumed, so stickers, the search field and the close
 * button still work; only a real border/corner drag resizes, and that is when the blue outline shows.
 *
 * The finger is reported in absolute screen coordinates via [android.view.MotionEvent.getRawX]/Y
 * (`event.motionEvent`), which are independent of the window. Pointer positions relative to the
 * window would be skewed whenever the window itself moves under the finger (dragging the far edge
 * pins the opposite side), and that is what made that drag jitter.
 *
 * [stripHeightPx] is the height of the window's tab strip, or 0 when it has none. A drag that begins
 * inside the strip's row is arbitrated by direction, so the strip keeps its swipe and the bottom
 * corners it covers keep their resize. [stripReorderActive] is that arbitration's second half: once
 * a tab has been picked up by a long press, the strip owns the touch outright — a reorder that leans
 * into the resize band must move the tab, not the window.
 */
private fun Modifier.resizeGestures(
    stripHeightPx: Float,
    stripReorderActive: () -> Boolean,
    onResizeStart: (ResizeHandle, Offset) -> Unit,
    onResize: (ResizeHandle, Offset) -> Unit,
    onResizeEnd: () -> Unit,
): Modifier = pointerInput(stripHeightPx) {
    val edgePx = EDGE_TOUCH_DP.dp.toPx()
    val cornerPx = CORNER_TOUCH_DP.dp.toPx()
    val topPx = HEADER_ZONE_DP.dp.toPx()
    val marginPx = WINDOW_MARGIN_DP.dp.toPx()
    val slop = viewConfiguration.touchSlop
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val handle = resizeHandleAt(
            position = down.position,
            width = size.width.toFloat(),
            height = size.height.toFloat(),
            edgePx = edgePx,
            cornerPx = cornerPx,
            topPx = topPx,
        ) ?: return@awaitEachGesture
        // The strip is inset from the window by the resize margin, so its row spans the window's
        // width minus one margin on each side. Only a drag that starts inside that row is arbitrated.
        val startsOnStrip = stripHeightPx > 0f &&
            down.position.y >= size.height - stripHeightPx &&
            down.position.x >= marginPx &&
            down.position.x <= size.width - marginPx
        val downScreen = rawScreen(currentEvent.motionEvent, down.position)
        var started = false
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) break
            // A second finger means a pinch on the grid's column count, not a resize. This window is
            // small enough that a pinch often starts inside the border band, so the resize stands
            // down instead of fighting the grid for the same touch — including when the border drag
            // had already claimed the first finger, which is the case that used to resize the window
            // and re-column its tiles at the same time.
            if (event.changes.count { it.pressed } > 1) {
                if (started) onResizeEnd()
                return@awaitEachGesture
            }
            val screen = rawScreen(event.motionEvent, change.position)
            if (!started) {
                val dx = screen.x - downScreen.x
                val dy = screen.y - downScreen.y
                if (abs(dx) < slop && abs(dy) < slop) continue
                // A swipe along the tabs, or a tab already picked up for a reorder: hand the touch
                // to the strip rather than claiming this edge for a resize.
                if (startsOnStrip && (stripReorderActive() || swipeAlongStrip(dx, dy))) {
                    return@awaitEachGesture
                }
                started = true
                onResizeStart(handle, screen)
            }
            change.consume()
            onResize(handle, screen)
        }
        if (started) onResizeEnd()
    }
}

/** Screen-space position of a pointer: the raw MotionEvent coordinate, or the local one as a fallback. */
private fun rawScreen(event: android.view.MotionEvent?, local: Offset): Offset =
    if (event != null) Offset(event.rawX, event.rawY) else local

// I have nothing but my burger and I want nothing more