package com.moemo.app.ui.optimization

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.size.Precision
import com.moemo.app.data.db.PendingOptimization
import com.moemo.app.data.db.StickerEntity
import com.moemo.app.media.ImageStore
import com.moemo.app.media.MimeTypes
import com.moemo.app.ui.components.LongPressTimeout
import com.moemo.app.ui.components.StickerImage
import com.moemo.app.ui.components.WebmSticker
import com.moemo.app.ui.components.rememberGridGestures
import com.moemo.app.ui.components.selection.SelectionState
import com.moemo.app.ui.detail.formatBytes
import com.moemo.app.ui.theme.LocalReduceMotion
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

private val GRID_GAP = 4.dp

/**
 * The grid's padding. The bottom tabs are part of this screen's column, so the grid ends above
 * them and needs no room for an overlay; the end padding matches the filter panel's so chips and
 * tiles line up on the same vertical edge.
 */
internal val OPTIMIZATION_GRID_PADDING = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp)

/**
 * A pending result's decode ceiling. The comparison dialog draws one result over a whole screen,
 * and 1024 is the size the contract names as the cap for files this page opens itself (the
 * originals go through StickerImage, which has its own policy).
 */
private const val OPTIMIZED_DECODE_MAX = 1024

/**
 * The tile-sized decode for the same files. A tile is ~90-160dp wide across the counts a pinch can
 * pick, so decoding an animated GIF at [OPTIMIZED_DECODE_MAX] would keep a screenful of oversized
 * frames in memory for pixels nothing can show. The two sizes have different request keys, so the
 * comparison can still ask for the large one without evicting the tiles.
 */
private const val OPTIMIZED_TILE_DECODE_MAX = 256

/** How much the selection scrim dims the artwork — the same weight StickerGrid uses. */
private const val SELECTED_SCRIM_ALPHA = 0.32f

/**
 * The shape both tabs share: a lazy grid of square tiles that pinches for a column count and sweeps
 * a selection, exactly as the library's grid does on the home page. Only the tile differs between
 * 筛选 and 优化列表, so only the tile is per-tab.
 *
 * The pinch writes the count the home grid and 外观 also use: these pages show the same library, so
 * they share one density instead of keeping two copies of it in step.
 */
@Composable
private fun <T> OptimizationGrid(
    rows: List<T>,
    key: (T) -> String,
    selection: SelectionState,
    columns: Int,
    onColumnsChange: (Int) -> Unit,
    tile: @Composable (T) -> Unit,
) {
    val state = rememberLazyGridState()
    val gestures = rememberGridGestures(
        storedColumns = columns,
        selection = selection,
        state = state,
        ids = { rows.map(key) },
        contentPadding = OPTIMIZATION_GRID_PADDING,
        onColumnsChange = onColumnsChange,
    )
    LongPressTimeout {
        LazyVerticalGrid(
            columns = GridCells.Fixed(gestures.columns),
            state = state,
            contentPadding = OPTIMIZATION_GRID_PADDING,
            horizontalArrangement = Arrangement.spacedBy(GRID_GAP),
            verticalArrangement = Arrangement.spacedBy(GRID_GAP),
            modifier = Modifier
                .fillMaxSize()
                .then(gestures.modifier),
        ) {
            items(items = rows, key = key) { row -> tile(row) }
        }
    }
}

/** The 筛选 grid: the filterable library as a grid of square tiles. */
@Composable
internal fun OptimizationStickerGrid(
    stickers: List<StickerEntity>,
    imageStore: ImageStore,
    selection: SelectionState,
    columns: Int,
    onColumnsChange: (Int) -> Unit,
    onTap: (StickerEntity) -> Unit,
    onLongPress: (StickerEntity) -> Unit,
) {
    OptimizationGrid(
        rows = stickers,
        key = { it.id },
        selection = selection,
        columns = columns,
        onColumnsChange = onColumnsChange,
    ) { sticker ->
        StickerFilterTile(
            sticker = sticker,
            imageStore = imageStore,
            selected = sticker.id in selection.selectedIds,
            onClick = { onTap(sticker) },
            onLongPress = { onLongPress(sticker) },
        )
    }
}

/** The 优化列表 grid: each pending result drawn from the optimized file itself. */
@Composable
internal fun OptimizationPendingGrid(
    pending: List<PendingOptimization>,
    imageStore: ImageStore,
    selection: SelectionState,
    columns: Int,
    onColumnsChange: (Int) -> Unit,
    onTap: (PendingOptimization) -> Unit,
    onLongPress: (PendingOptimization) -> Unit,
) {
    // A grid of pending results is rows to compare, not a gallery to watch: reduced-motion users
    // asked for posters everywhere, and the compare dialog is where moving pictures belong.
    val animate = !LocalReduceMotion.current
    OptimizationGrid(
        rows = pending,
        key = { it.id },
        selection = selection,
        columns = columns,
        onColumnsChange = onColumnsChange,
    ) { result ->
        PendingTile(
            pending = result,
            imageStore = imageStore,
            animate = animate,
            selected = result.id in selection.selectedIds,
            onClick = { onTap(result) },
            onLongPress = { onLongPress(result) },
        )
    }
}

@Composable
private fun StickerFilterTile(
    sticker: StickerEntity,
    imageStore: ImageStore,
    selected: Boolean,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
) {
    TileSurface(
        selected = selected,
        contentDescription = sticker.tileDescription(),
        onClickLabel = "查看详情",
        onLongClickLabel = "选择",
        onClick = onClick,
        onLongPress = onLongPress,
    ) {
        StickerImage(
            sticker = sticker,
            imageStore = imageStore,
            // A dense grid is a place to scan for candidates, not a place to watch animation: the
            // still poster is cheaper and lets the format badge be the thing that moves.
            animate = false,
            // The tile's own semantics already name it; a second description on the artwork would
            // make a screen reader announce the same sticker twice.
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        OverlayLabel(
            // Locale-independent: a file extension is an ASCII token, not display text whose
            // case depends on the user's language.
            text = sticker.fileExt.uppercase(),
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(4.dp),
        )
        OverlayLabel(
            text = formatBytes(sticker.fileSize),
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(4.dp),
        )
    }
}

@Composable
private fun PendingTile(
    pending: PendingOptimization,
    imageStore: ImageStore,
    animate: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
) {
    val original = formatBytes(pending.originalBytes)
    val optimized = formatBytes(pending.optimizedBytes)
    TileSurface(
        selected = selected,
        contentDescription = "${pending.title}，原 $original，优化后 $optimized，${savingsLabel(pending.originalBytes, pending.optimizedBytes)}",
        onClickLabel = "对比",
        onLongClickLabel = "选择",
        onClick = onClick,
        onLongPress = onLongPress,
    ) {
        OptimizedFileImage(
            file = imageStore.file(pending.optimizedKey),
            mimeType = pending.mimeType,
            animate = animate,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            decodeMax = OPTIMIZED_TILE_DECODE_MAX,
            modifier = Modifier.fillMaxSize(),
        )
        SizeDeltaChip(
            originalBytes = pending.originalBytes,
            optimizedBytes = pending.optimizedBytes,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(4.dp),
        )
    }
}

/**
 * The square tile both grids share: artwork, a selection scrim, and the two gestures.
 *
 * It is a [Box] with one `combinedClickable`, like [com.moemo.app.ui.components.StickerGrid]'s
 * tile, so a tap in selection mode can toggle without a second detector guessing which press it
 * was. Long-press timing comes from [LongPressTimeout] around the grid instead of a hard-coded
 * timeout here, so a tap feels the same in every grid in the app.
 */
@Composable
private fun TileSurface(
    selected: Boolean,
    contentDescription: String,
    onClickLabel: String,
    onLongClickLabel: String,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .semantics {
                this.contentDescription = contentDescription
                this.selected = selected
                if (selected) stateDescription = "已选中"
            }
            .combinedClickable(
                onClickLabel = onClickLabel,
                onLongClickLabel = onLongClickLabel,
                onClick = onClick,
                onLongClick = onLongPress,
            ),
    ) {
        content()
        if (selected) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.scrim.copy(alpha = SELECTED_SCRIM_ALPHA)),
            )
            SelectionBadge(modifier = Modifier.align(Alignment.TopEnd))
        }
    }
}

@Composable
private fun SelectionBadge(modifier: Modifier = Modifier) {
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

/** A small tonal label laid over artwork: the format badge on 筛选, the size delta on 优化列表. */
@Composable
private fun OverlayLabel(text: String, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = modifier,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
        )
    }
}

/**
 * "原 4.2 MB ⇒ 1.1 MB" over a pending result, with the saving under it.
 *
 * A result that grew is painted in the error tone instead of the primary one: the page exists to
 * reclaim bytes, so a result that costs more must not look like the successful case. The tone is
 * the only thing separating the two — both are a chip with two sizes on it.
 */
@Composable
private fun SizeDeltaChip(
    originalBytes: Long,
    optimizedBytes: Long,
    modifier: Modifier = Modifier,
) {
    val bigger = optimizedBytes > originalBytes
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (bigger) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.primaryContainer
        },
        contentColor = if (bigger) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onPrimaryContainer
        },
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = sizeDeltaText(originalBytes, optimizedBytes),
                style = MaterialTheme.typography.labelSmall,
                // Two lines, not one: on a phone a 3-column tile is narrow enough that the delta
                // wraps, and an ellipsis here would hide the number the chip exists to report.
                maxLines = 2,
                textAlign = TextAlign.Center,
            )
            Text(
                text = savingsLabel(originalBytes, optimizedBytes),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

/**
 * Draws one optimized file, whatever container it came in.
 *
 * A pending result is always GIF or WebP, but the door is left open for a WebM: the model's
 * [PendingOptimization.mimeType] is what decides, and a WebM has no image decoder here — Coil
 * would draw nothing for it — so it is played by [WebmSticker] instead. Everything else goes
 * through Coil with a file request, which is also what makes an animated GIF play (coil-gif is
 * on the classpath).
 *
 * A shared [OPTIMIZED_DECODE_MAX] keeps the grid and the comparison from each holding their own
 * bitmap of the same file under different cache keys.
 */
@Composable
internal fun OptimizedFileImage(
    file: File,
    mimeType: String,
    animate: Boolean,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Fit,
    // The grid asks for a tile-sized decode; the comparison uses the default, full-screen one.
    decodeMax: Int = OPTIMIZED_DECODE_MAX,
) {
    if (MimeTypes.isWebm(mimeType)) {
        WebmSticker(
            file = file,
            animate = animate,
            contentDescription = contentDescription,
            contentScale = contentScale,
            modifier = modifier,
        )
        return
    }
    val context = LocalContext.current
    val request = remember(file, context, decodeMax) {
        ImageRequest.Builder(context)
            .data(file)
            .size(decodeMax)
            .precision(Precision.INEXACT)
            // The decode size is part of Coil's key: the grid's small entry and the comparison's
            // full-screen one are different bitmaps and must not evict each other.
            .memoryCacheKey("moemo:optimized:${file.absolutePath}:$decodeMax")
            .build()
    }
    AsyncImage(
        model = request,
        contentDescription = contentDescription,
        contentScale = contentScale,
        modifier = modifier,
    )
}

/** `原 4.2 MB ⇒ 1.1 MB` — the comparison's delta and the pending tile's chip use one wording. */
internal fun sizeDeltaText(originalBytes: Long, optimizedBytes: Long): String =
    "原 ${formatBytes(originalBytes)} ⇒ ${formatBytes(optimizedBytes)}"

/**
 * The saving as a percentage of the original: 节省 74% / 增大 12% / 大小不变.
 *
 * Signed so the caller can tell a saved byte from a spent one without re-deriving the sum; a
 * negative number is what turns the chip to the error tone.
 */
internal fun savingsPercent(originalBytes: Long, optimizedBytes: Long): Int {
    if (originalBytes <= 0L) return 0
    return (((originalBytes - optimizedBytes) * 100.0) / originalBytes).roundToInt()
}

internal fun savingsLabel(originalBytes: Long, optimizedBytes: Long): String =
    when (val percent = savingsPercent(originalBytes, optimizedBytes)) {
        in 1..Int.MAX_VALUE -> "节省 $percent%"
        in Int.MIN_VALUE..-1 -> "增大 ${-percent}%"
        else -> "大小不变"
    }

/** The title plus the facts a screen reader needs to choose a tile: format and size. */
private fun StickerEntity.tileDescription(): String {
    val name = title.ifBlank { originalFilename }.ifBlank { "图片" }
    // ROOT rather than the device locale: a file extension is an ASCII token (GIF, not Turkish GİF).
    return "$name，${fileExt.uppercase(Locale.ROOT)}，${formatBytes(fileSize)}"
}
