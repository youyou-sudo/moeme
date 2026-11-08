package com.moemo.app.ui.optimization

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.moemo.app.AppContainer
import com.moemo.app.data.db.PendingOptimization
import com.moemo.app.data.db.StickerEntity
import com.moemo.app.data.repo.GridSettings
import com.moemo.app.media.ImageStore
import com.moemo.app.ui.components.LocalMessages
import com.moemo.app.ui.components.MoemoTopAppBar
import com.moemo.app.ui.components.SkeletonGrid
import com.moemo.app.ui.components.selection.SelectionState
import kotlinx.coroutines.launch

/**
 * 优化图片 — the page behind 存储使用量's bottom entry.
 *
 * It is a task page: the filter panel narrows the library to something worth compressing, a tap
 * opens one image's facts and history, and the 优化列表 tab holds the results until the user has
 * compared them and chosen to keep them. Nothing here writes over an original by itself — the
 * only file that gets replaced is the one the comparison's 保存优化 says so.
 *
 * The screen itself owns no state beyond what the ViewModel exposes, so a rotation, a bottom sheet
 * round trip or the full-screen comparison cannot lose a filter, a selection or a job's progress.
 */
@Composable
fun ImageOptimizationScreen(container: AppContainer, onBack: () -> Unit) {
    val viewModel: ImageOptimizationViewModel = viewModel(
        factory = viewModelFactory { initializer { ImageOptimizationViewModel(container) } },
    )

    val stickers by viewModel.stickers.collectAsStateWithLifecycle()
    val pending by viewModel.pending.collectAsStateWithLifecycle()
    val filtered by viewModel.filtered.collectAsStateWithLifecycle()
    val filter by viewModel.filter.collectAsStateWithLifecycle()
    val tab by viewModel.tab.collectAsStateWithLifecycle()
    val progress by viewModel.progress.collectAsStateWithLifecycle()
    val qualityRequest by viewModel.qualityRequest.collectAsStateWithLifecycle()
    val detailSticker by viewModel.detailSticker.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val comparePending by viewModel.comparePending.collectAsStateWithLifecycle()
    val compareError by viewModel.compareError.collectAsStateWithLifecycle()
    val applying by viewModel.applyingOptimizations.collectAsStateWithLifecycle()
    val loadError by viewModel.loadError.collectAsStateWithLifecycle()
    // 网格列数和首页、分类页是同一个设置：同一个图库不该有两套密度。
    val grid by container.settings.grid.collectAsStateWithLifecycle(initialValue = GridSettings())
    val scope = rememberCoroutineScope()
    val onColumnsChange: (Int) -> Unit = { columns ->
        scope.launch { container.settings.setGridColumns(columns) }
    }

    val messages = LocalMessages.current
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { message -> messages.show(message) }
    }

    // Back leaves a selection before it leaves the page. The two tabs select different rows with
    // different verbs, so the guard has to follow the tab that is on screen.
    val selection = if (tab == OptimizationTab.FILTER) viewModel.selection else viewModel.pendingSelection
    BackHandler(enabled = selection.selecting) { selection.clear() }

    Column(Modifier.fillMaxSize()) {
        MoemoTopAppBar(
            title = "优化图片",
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "返回",
                    )
                }
            },
        )

        progress?.let { job -> OptimizationJobBar(job = job) }

        if (tab == OptimizationTab.FILTER) {
            OptimizationFilterPanel(
                filter = filter,
                resultCount = filtered.size,
                onTypeChange = viewModel::setTypeFilter,
                onSizeChange = viewModel::setSizeFilter,
                onCustomSize = viewModel::setCustomSize,
                onReset = viewModel::resetFilter,
            )
        }

        Box(Modifier.weight(1f)) {
            when {
                loadError -> OptimizationEmptyState(
                    icon = Icons.Outlined.ErrorOutline,
                    title = "图库读取失败",
                    body = "数据库暂时无法读取，请重试；如果持续出现，请返回并重启应用。",
                    actionLabel = "重试",
                    onAction = viewModel::retryLoad,
                )

                tab == OptimizationTab.FILTER -> FilterContent(
                    loading = stickers == null,
                    filtered = filtered,
                    filter = filter,
                    imageStore = container.images,
                    selection = viewModel.selection,
                    columns = grid.columns,
                    onColumnsChange = onColumnsChange,
                    onOpenDetail = viewModel::openDetail,
                    onReset = viewModel::resetFilter,
                )

                else -> PendingContent(
                    loading = pending == null,
                    pending = pending.orEmpty(),
                    imageStore = container.images,
                    selection = viewModel.pendingSelection,
                    columns = grid.columns,
                    onColumnsChange = onColumnsChange,
                    onOpenCompare = viewModel::openCompare,
                    onOpenFilter = { viewModel.selectTab(OptimizationTab.FILTER) },
                )
            }
        }

        if (selection.selecting) {
            BatchBar(
                count = selection.count,
                onClear = { selection.clear() },
                onOptimize = if (tab == OptimizationTab.FILTER) {
                    { viewModel.requestQualityForSelection() }
                } else {
                    null
                },
                onSave = if (tab == OptimizationTab.PENDING) viewModel::saveSelectedPending else null,
                onDiscard = if (tab == OptimizationTab.PENDING) viewModel::discardSelectedPending else null,
                enabled = progress == null && !applying,
            )
        } else {
            OptimizationTabs(
                tab = tab,
                pendingCount = pending?.size ?: 0,
                onSelect = viewModel::selectTab,
            )
        }
    }

    detailSticker?.let { sticker ->
        StickerOptimizationDetailSheet(
            sticker = sticker,
            imageStore = container.images,
            history = history,
            canOptimize = progress == null && !applying,
            onOptimize = {
                // The sheet is a reading surface; picking a quality is the next question, so it
                // closes first and the picker opens on top of the grid instead of two sheets
                // fighting for the same window.
                viewModel.closeDetail()
                viewModel.requestQualityFor(sticker.id)
            },
            onDismiss = viewModel::closeDetail,
        )
    }

    qualityRequest?.let {
        OptimizationQualitySheet(
            enabled = progress == null,
            onPick = viewModel::confirmQuality,
            onDismiss = viewModel::dismissQualityRequest,
        )
    }

    comparePending?.let { result ->
        // A pending row belongs to a sticker that the CASCADE foreign key keeps alive; the lookup
        // is still null-guarded because a row can be observed for a frame after its sticker leaves.
        val sticker = stickers.orEmpty().firstOrNull { it.id == result.stickerId }
        if (sticker != null) {
            OptimizationCompareDialog(
                pending = result,
                sticker = sticker,
                imageStore = container.images,
                applying = applying,
                // A batch optimization can replace the very pending row this dialog is showing, so
                // its two decisions stay disabled until no job is running.
                enabled = progress == null,
                error = compareError,
                onDismiss = viewModel::closeCompare,
                onSave = viewModel::saveCompare,
                onDiscard = viewModel::discardCompare,
            )
        }
    }
}

@Composable
private fun FilterContent(
    loading: Boolean,
    filtered: List<StickerEntity>,
    filter: OptimizationFilter,
    imageStore: ImageStore,
    selection: SelectionState,
    columns: Int,
    onColumnsChange: (Int) -> Unit,
    onOpenDetail: (StickerEntity) -> Unit,
    onReset: () -> Unit,
) {
    when {
        loading -> SkeletonGrid(
            columns = columns,
            contentPadding = OPTIMIZATION_GRID_PADDING,
        )

        filtered.isEmpty() -> {
            OptimizationEmptyState(
                icon = if (filter.isDefault) Icons.Outlined.PhotoLibrary else Icons.Outlined.SearchOff,
                title = if (filter.isDefault) "没有可优化的图片" else "没有符合条件的图片",
                body = if (filter.isDefault) {
                    "图库里还没有可以压缩的静态图片或动图；SVG 和没有存储文件的图片不会出现在这里。"
                } else {
                    "换个文件类型，或者放宽大小下限试试。"
                },
                actionLabel = if (filter.isDefault) null else "重置筛选",
                onAction = if (filter.isDefault) null else onReset,
            )
        }

        else -> OptimizationStickerGrid(
            stickers = filtered,
            imageStore = imageStore,
            selection = selection,
            columns = columns,
            onColumnsChange = onColumnsChange,
            onTap = { sticker ->
                if (selection.selecting) selection.toggle(sticker.id) else onOpenDetail(sticker)
            },
            onLongPress = { sticker -> selection.select(sticker.id) },
        )
    }
}

@Composable
private fun PendingContent(
    loading: Boolean,
    pending: List<PendingOptimization>,
    imageStore: ImageStore,
    selection: SelectionState,
    columns: Int,
    onColumnsChange: (Int) -> Unit,
    onOpenCompare: (String) -> Unit,
    onOpenFilter: () -> Unit,
) {
    when {
        loading -> SkeletonGrid(
            columns = columns,
            contentPadding = OPTIMIZATION_GRID_PADDING,
        )

        pending.isEmpty() -> OptimizationEmptyState(
            icon = Icons.Outlined.AutoFixHigh,
            title = "还没有优化结果",
            body = "在「筛选」里点开一张图片，选择优化质量；结果会先出现在这里，" +
                "对比过画质之后再决定保存或放弃，原文件在此之前不会被改动。",
            actionLabel = "去筛选",
            onAction = onOpenFilter,
        )

        else -> OptimizationPendingGrid(
            pending = pending,
            imageStore = imageStore,
            selection = selection,
            columns = columns,
            onColumnsChange = onColumnsChange,
            onTap = { result ->
                if (selection.selecting) selection.toggle(result.id) else onOpenCompare(result.id)
            },
            onLongPress = { result -> selection.select(result.id) },
        )
    }
}

/**
 * The two halves as a bottom tab row, with the pending count as a badge rather than as a word in
 * the label: the number is what tells the user there is something waiting to be decided, and it
 * disappears at zero instead of reading 「优化列表 0」.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OptimizationTabs(
    tab: OptimizationTab,
    pendingCount: Int,
    onSelect: (OptimizationTab) -> Unit,
) {
    PrimaryTabRow(selectedTabIndex = tab.ordinal, modifier = Modifier.fillMaxWidth()) {
        Tab(
            selected = tab == OptimizationTab.FILTER,
            onClick = { onSelect(OptimizationTab.FILTER) },
            text = { Text(OptimizationTab.FILTER.label) },
        )
        Tab(
            selected = tab == OptimizationTab.PENDING,
            onClick = { onSelect(OptimizationTab.PENDING) },
            text = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(OptimizationTab.PENDING.label)
                    if (pendingCount > 0) {
                        Badge { Text(pendingCount.toString()) }
                    }
                }
            },
        )
    }
}

/**
 * The bar that replaces the tab row while a selection is live.
 *
 * Replacing rather than adding is deliberate: the tab row is navigation, and a batch is a mode over
 * one tab's rows. Showing both would let the user switch tabs and carry a selection of pending ids
 * onto the 筛选 grid, where the buttons would mean something else entirely.
 */
@Composable
private fun BatchBar(
    count: Int,
    onClear: () -> Unit,
    onOptimize: (() -> Unit)?,
    onSave: (() -> Unit)?,
    onDiscard: (() -> Unit)?,
    enabled: Boolean,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 3.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        // Two rows rather than one: the count and the two verbs have to survive a 1.3x font scale
        // on a 320dp screen, and a single row clipped the buttons off the edge instead.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IconButton(onClick = onClear) {
                    Icon(Icons.Filled.Close, contentDescription = "退出多选")
                }
                Text(
                    text = "已选 $count 张",
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (onDiscard != null) {
                    OutlinedButton(
                        onClick = onDiscard,
                        enabled = enabled,
                        modifier = Modifier.weight(1f),
                    ) { Text("放弃优化") }
                }
                if (onOptimize != null) {
                    Button(
                        onClick = onOptimize,
                        enabled = enabled,
                        modifier = Modifier.weight(1f),
                    ) { Text("优化") }
                }
                if (onSave != null) {
                    Button(
                        onClick = onSave,
                        enabled = enabled,
                        modifier = Modifier.weight(1f),
                    ) { Text("保存优化") }
                }
            }
        }
    }
}

/** A running job: how far it has got, and which image (or how many) it is on. */
@Composable
private fun OptimizationJobBar(job: OptimizationJob) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        LinearProgressIndicator(
            progress = { job.fraction },
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = "正在优化 ${job.title}（${job.done}/${job.total}）",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * The page's empty and error shape: a quiet glyph, a title, a line that says what to do next, and
 * an optional action.
 *
 * It lives here rather than in `ui/components/EmptyStates.kt` because that file's shared empty
 * states are the library's, and its [com.moemo.app.ui.components.EmptyState] is private. The shape
 * is the same so this page looks like the rest of the app when it has nothing to show.
 */
@Composable
private fun OptimizationEmptyState(
    icon: ImageVector,
    title: String,
    body: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(48.dp),
        )
        Text(text = title, style = MaterialTheme.typography.titleMedium)
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(16.dp))
            Button(onClick = onAction) { Text(actionLabel) }
        }
    }
}

// I have nothing but my burger and I want nothing more
