package com.moemo.app.ui.home

import android.Manifest
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.moemo.app.AppContainer
import com.moemo.app.data.repo.GridSettings
import com.moemo.app.media.MimeTypes
import com.moemo.app.ui.components.BulkCategorySheet
import com.moemo.app.ui.components.BulkTagSheet
import com.moemo.app.ui.components.CATEGORY_STRIP_METRICS
import com.moemo.app.ui.components.CategoryStrip
import com.moemo.app.ui.components.ImportProgressPill
import com.moemo.app.ui.components.RECENT_ID
import com.moemo.app.ui.components.UNCATEGORIZED_ID
import com.moemo.app.ui.components.IndexingProgressPill
import com.moemo.app.ui.components.ImportSheet
import com.moemo.app.ui.components.LibraryEmptyState
import com.moemo.app.ui.components.LocalMessages
import com.moemo.app.ui.components.Message
import com.moemo.app.ui.components.MessageKind
import com.moemo.app.ui.components.LongPressTimeout
import com.moemo.app.ui.components.MoemoTopAppBar
import com.moemo.app.ui.components.PredictiveBackAlertDialog
import com.moemo.app.ui.components.SEARCH_FIELD_HEIGHT
import com.moemo.app.ui.components.SelectionMoreSheet
import com.moemo.app.ui.components.SearchField
import com.moemo.app.ui.components.SkeletonGrid
import com.moemo.app.ui.components.StripDivider
import com.moemo.app.ui.components.STICKER_GRID_PADDING
import com.moemo.app.ui.components.StickerGrid
import com.moemo.app.ui.components.categoriesInDisplayOrder
import com.moemo.app.ui.components.categoryTabs
import com.moemo.app.ui.components.CornerAction
import com.moemo.app.ui.components.cornerActionTransform
import com.moemo.app.ui.components.fadeThroughTransform
import com.moemo.app.ui.components.rememberLibraryList
import com.moemo.app.ui.components.selection.SelectionHeader
import com.moemo.app.ui.detail.StickerDetailSheet
import com.moemo.app.ui.library.LibraryBody
import com.moemo.app.ui.library.LibraryViewModel
import com.moemo.app.ui.library.libraryBodyState
import com.moemo.app.ui.nav.ChromeSlot
import com.moemo.app.ui.nav.LocalChrome
import com.moemo.app.ui.nav.SelectionActions
import kotlinx.coroutines.launch

@Composable
fun HomeScreen(
    container: AppContainer,
    chromeSlot: ChromeSlot,
    /** 从「分类动态顺序」的提示跳回设置页。 */
    onOpenSettings: () -> Unit,
    /**
     * 这一页是否当前正在显示（当前 tab 且没有被详情盖住）。三张顶层页始终 composed，所以网格要靠
     * 这个开关在用户切走之后停下动画——见 [com.moemo.app.ui.components.stickerAnimationsAllowed]。
     */
    active: Boolean = true,
) {
    val viewModel: LibraryViewModel = viewModel(
        key = "library:home",
        factory = viewModelFactory { initializer { LibraryViewModel(container) } },
    )

    val stickers by viewModel.stickers.collectAsStateWithLifecycle()
    // Null means "the database has not answered yet"; every reader below wants the rows.
    val rows = stickers.orEmpty()
    // One id list per emitted page: the header and the retain effect both need it.
    val visibleIds = remember(rows) { rows.map { it.id } }
    val query by viewModel.query.collectAsStateWithLifecycle()
    val progress by viewModel.importProgress.collectAsStateWithLifecycle()
    val enrichment by container.enrichment.collectAsStateWithLifecycle()
    val categories by container.categories.observeAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val categoryDynamicOrder by container.settings.categoryDynamicOrder
        .collectAsStateWithLifecycle(initialValue = false)
    val categoryUsage by container.stickers.observeCategoryUsage()
        .collectAsStateWithLifecycle(initialValue = emptyMap())
    val categoryCounts by viewModel.categoryCounts.collectAsStateWithLifecycle()
    // Whether 最近使用 has anything to show; the tab exists only after the first use.
    val usedCount by container.stickers.observeUsedCount().collectAsStateWithLifecycle(initialValue = 0)
    val grid by container.settings.grid.collectAsStateWithLifecycle(initialValue = GridSettings())
    val previews by container.stickers.observeCategoryPreviews()
        .collectAsStateWithLifecycle(initialValue = emptyMap())
    // 最近使用 is the long list's first section, so the screen needs its rows as well as the whole
    // library's. Both are narrowed by the same search text.
    val recent by viewModel.recentStickers.collectAsStateWithLifecycle()
    // 分类动态顺序只改展示顺序：分类页、首页标签条与悬浮窗底栏都从这里取同一份排序。
    val orderedCategories = remember(categories, categoryUsage, categoryDynamicOrder) {
        categoriesInDisplayOrder(categories, categoryUsage, categoryDynamicOrder)
    }
    val tabs = remember(orderedCategories, previews, categoryCounts, usedCount) {
        categoryTabs(orderedCategories, previews, categoryCounts[null] ?: 0, usedCount)
    }

    val messages = LocalMessages.current
    val chrome = LocalChrome.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val selection = viewModel.selection

    // Back leaves selection before it leaves the app. The selection is the topmost state on this
    // screen, and finishing the activity instead would drop both it and the grid's scroll position.
    BackHandler(enabled = selection.selecting) { viewModel.clearSelection() }

    val gridState = rememberLazyGridState()
    // The grid is the whole library as one long scroll, sectioned by the strip's tabs: each tab is a
    // run's title row, and a tap jumps to it. A search is one flat list of hits, so the runs — and
    // the strip that points at them — step out of the way.
    val searching = query.isNotBlank()
    val library = rememberLibraryList(tabs, rows, recent, searching, gridState)
    val section = library.section
    var importSheetOpen by remember { mutableStateOf(false) }
    var tagSheetOpen by remember { mutableStateOf(false) }
    var categorySheetOpen by remember { mutableStateOf(false) }
    var moreSheetOpen by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val detailSticker by viewModel.detailSticker.collectAsStateWithLifecycle()
    // Non-null while a just-imported batch is waiting for the “动态图转 GIF” answer. The dialog is
    // the last thing drawn so it sits over the grid, the selection bar and any sheet that was open.

    val storagePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        viewModel.onStoragePermissionResult(granted)
    }
    // Where a pick from this screen lands: the category whose section is on screen, or 未分类 when
    // the list is showing 最近使用, 未分类 itself, or search results.
    val importCategoryId = section?.id?.takeIf { it != RECENT_ID && it != UNCATEGORIZED_ID }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        viewModel.importUris(uris, targetCategoryId = importCategoryId)
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            // 文件夹导入不看列表当前停在哪一段，仍然「按文件夹名新建/复用同名分类」。
            viewModel.importFolder(uri, intoCurrentCategory = false)
        }
    }

    LaunchedEffect(viewModel) { viewModel.messages.collect { messages.show(it) } }
    // 分享接收：其他应用交给 moemo 的文件不经过这个屏幕上的任何操作，这里只负责把 intake 里排队的
    // 分享交给同一个导入引擎。声明在消息收集之后：导入的第一步是打开文件（磁盘 / ContentProvider），
    // 比订阅慢得多，所以完成时「已从分享导入…」那条提示一定已经有人在听，不会发进空流。
    LaunchedEffect(viewModel) {
        container.shareIntake.shared.collect { viewModel.importSharedFiles(it) }
    }
    LaunchedEffect(viewModel) {
        viewModel.storagePermissionRequests.collect {
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }
    LaunchedEffect(stickers) { viewModel.retainSelection(visibleIds) }

    val selectionActions = remember(selection.selecting) {
        if (selection.selecting) {
            SelectionActions(
                onTags = { tagSheetOpen = true },
                onCategory = { categorySheetOpen = true },
                onLoad = { viewModel.saveSelection() },
                onMore = { moreSheetOpen = true },
            )
        } else {
            null
        }
    }
    LaunchedEffect(selectionActions) { chrome.setSelectionActions(chromeSlot, selectionActions) }
    DisposableEffect(Unit) { onDispose { chrome.setSelectionActions(chromeSlot, null) } }

    // Derived so a pixel of scroll only recomposes the header, not the whole screen.
    val scrolled by remember(gridState) {
        derivedStateOf {
            gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 0
        }
    }

    // The add button steps out of the way while the library is being scrolled down, and comes back
    // the moment the finger turns around or the list reaches its top. Nothing is lost by hiding it
    // mid-scroll — the grid is what the eye is on — and the rows it uncovers are the rows the user is
    // trying to read.
    var cornerExpanded by remember(gridState) { mutableStateOf(true) }
    LaunchedEffect(gridState) {
        var lastIndex = gridState.firstVisibleItemIndex
        var lastOffset = gridState.firstVisibleItemScrollOffset
        snapshotFlow { gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset }
            .collect { (index, offset) ->
                if (index != lastIndex || offset != lastOffset) {
                    val scrolledDown =
                        index > lastIndex || (index == lastIndex && offset > lastOffset)
                    cornerExpanded = (index == 0 && offset == 0) || !scrolledDown
                    lastIndex = index
                    lastOffset = offset
                }
            }
    }

    // Built once per composition and handed to `AnimatedContent`, whose transition lambda is not a
    // composable scope and so cannot read the theme's reduced-motion flag itself.
    val bodyTransform = fadeThroughTransform()
    val cornerTransform = cornerActionTransform()

    // Read the current scheme directly. Animating this colour on top of the app-wide scheme
    // animation would make the home header trail the rest of the page during a theme change.
    val headerColor = if (scrolled) {
        MaterialTheme.colorScheme.surfaceContainer
    } else {
        MaterialTheme.colorScheme.surface
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Surface(
                color = headerColor,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column {
                    // Entering and leaving selection is a mode change, so the two headers fade
                    // through rather than swapping: the title bar is replaced by the selection bar,
                    // and both stand at the platform's title height so nothing below them moves.
                    AnimatedContent(
                        targetState = selection.selecting,
                        transitionSpec = { bodyTransform },
                        label = "homeHeader",
                    ) { selecting ->
                        if (selecting) {
                            SelectionHeader(
                                count = selection.count,
                                allSelected = visibleIds.isNotEmpty() &&
                                    selection.selectedIds.containsAll(visibleIds),
                                onToggleSelectAll = {
                                    viewModel.toggleSelectAll(visibleIds)
                                },
                                onClear = { viewModel.clearSelection() },
                            )
                        } else {
                            // Transparent: the Surface above already carries the tone, so the bar
                            // only supplies the platform's title bar height, padding and title role.
                            MoemoTopAppBar(title = "moemo", containerColor = Color.Transparent)
                        }
                    }
                    // The strip the floating window wears along its bottom edge. Here it is part of the
                    // top bar, where it is the long list's table of contents: each tab is the title row
                    // of one section below, and a tap jumps to it. The plate says which section the list
                    // is currently on, so it moves as the user scrolls. It appears only once there is
                    // more than one place to jump to, and it steps out of the way during a search — the
                    // hits are one flat list, so there is nowhere to jump.
                    if (tabs.size > 1 && !searching) {
                        CategoryStrip(
                            tabs = tabs,
                            selectedId = section?.id ?: "",
                            onSelect = { id ->
                                val target = library.headerItem(id)
                                if (target >= 0) {
                                    // The section's own title row, right to the top: the jump is the
                                    // whole answer, so it lands in one step instead of travelling.
                                    scope.launch { gridState.scrollToItem(target) }
                                }
                            },
                            // 长按拖动分类图标，落地的顺序写回同一张 categories 表：这里与
                            // 分类页、悬浮窗底栏看到的是同一个 sort_order。开启动态顺序时，一次
                            // 手动拖动会先落地用户拖出来的顺序，再顺手关掉动态顺序并给出提示。
                            onReorder = { ids ->
                                scope.launch {
                                    if (container.categories.reorderManually(ids)) {
                                        messages.show(
                                            Message(
                                                text = "已关闭分类动态顺序",
                                                kind = MessageKind.INFO,
                                                actionLabel = "去设置",
                                                onAction = onOpenSettings,
                                            ),
                                        )
                                    }
                                }
                            },
                            imageStore = container.images,
                            metrics = CATEGORY_STRIP_METRICS,
                            divider = StripDivider.BOTTOM,
                            // 胶囊条的头像与网格同一页面门控：首页不在前台或被详情盖住时停动图。
                            active = active && detailSticker == null,
                        )
                    }
                }
            }

            SearchField(
                query = query,
                onQueryChange = viewModel::setQuery,
                height = SEARCH_FIELD_HEIGHT,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )

            Box(Modifier.weight(1f)) {
                // The grid arrives by fading through rather than by appearing: the placeholder, the
                // empty state and the library are three shapes of one area, and M3's top level
                // pattern is the one that swaps an area's content without implying travel.
                AnimatedContent(
                    // Null is "the database has not answered yet" (the skeleton); an empty list is
                    // an answer (the empty state). The category page makes the same call.
                    targetState = libraryBodyState(stickers?.size),
                    transitionSpec = { bodyTransform },
                    label = "homeBody",
                ) { body ->
                    when (body) {
                        LibraryBody.Loading -> SkeletonGrid(
                            columns = grid.columns,
                            contentPadding = STICKER_GRID_PADDING,
                        )
                        LibraryBody.Empty -> LibraryEmptyState(
                            searching = query.isNotBlank(),
                            onAdd = { importSheetOpen = true },
                        )
                        LibraryBody.Content -> LongPressTimeout {
                            StickerGrid(
                                stickers = rows,
                                // Non-null draws the library as one long sectioned list; a search
                                // clears it and leaves the flat list of hits.
                                sections = library.sections,
                                imageStore = container.images,
                                selection = selection,
                                savedIds = viewModel.savedIds,
                                onTap = viewModel::onTap,
                                onLongPress = viewModel::onLongPress,
                                state = gridState,
                                columns = grid.columns,
                                // A pinch is the grid's own control for the same setting the
                                // appearance slider writes; whichever the user reaches for, the
                                // other surface sees it.
                                onColumnsChange = { columns ->
                                    scope.launch { container.settings.setGridColumns(columns) }
                                },
                                contentPadding = STICKER_GRID_PADDING,
                                importing = progress.running,
                                // The sheet dims the grid but leaves it composed; a covered grid
                                // that keeps animating is the same background decode by another
                                // route, so the page-level answer is "on screen and not covered".
                                active = active && detailSticker == null,
                            )
                        }
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp),
        ) {
            AnimatedContent(
                targetState = when {
                    progress.running -> CornerAction.Progress
                    selection.selecting || !cornerExpanded -> CornerAction.Hidden
                    else -> CornerAction.Action
                },
                transitionSpec = { cornerTransform },
                contentAlignment = Alignment.BottomEnd,
                label = "homeCornerAction",
            ) { action ->
                when (action) {
                    CornerAction.Progress ->
                        ImportProgressPill(done = progress.done, total = progress.total)

                    CornerAction.Hidden -> Unit

                    // Keep the add button reachable, so show indexing above it rather than instead
                    // of it.
                    CornerAction.Action -> Column(horizontalAlignment = Alignment.End) {
                        if (enrichment.active) {
                            IndexingProgressPill(pending = enrichment.pending)
                            Spacer(Modifier.height(12.dp))
                        }
                        ExtendedFloatingActionButton(
                            onClick = { importSheetOpen = true },
                            icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                            text = { Text("添加表情") },
                        )
                    }
                }
            }
        }
    }

    if (importSheetOpen) {
        ImportSheet(
            onDismiss = { importSheetOpen = false },
            onPickImages = {
                // A documents pick rather than the photo picker: the photo picker only offers
                // images, and an animated sticker is stored as `video/webm`.
                imagePicker.launch(MimeTypes.IMPORT_SOURCES)
            },
            onPickFolder = { folderPicker.launch(null) },
        )
    }

    if (tagSheetOpen) {
        BulkTagSheet(
            onDismiss = { tagSheetOpen = false },
            onConfirm = { tags ->
                viewModel.addTags(tags)
                tagSheetOpen = false
            },
        )
    }

    if (categorySheetOpen) {
        BulkCategorySheet(
            categories = categories,
            counts = categoryCounts,
            onDismiss = { categorySheetOpen = false },
            onPick = { categoryId ->
                viewModel.assignCategory(categoryId)
                categorySheetOpen = false
            },
            onCreate = { name ->
                viewModel.assignToNewCategory(name)
                categorySheetOpen = false
            },
        )
    }

    if (moreSheetOpen) {
        val single = viewModel.singleSelectedId
        SelectionMoreSheet(
            count = selection.count,
            canShowDetail = single != null,
            onDownload = {
                moreSheetOpen = false
                viewModel.downloadSelection()
            },
            onDelete = {
                moreSheetOpen = false
                confirmDelete = true
            },
            onDetail = {
                moreSheetOpen = false
                single?.let(viewModel::openDetail)
            },
            onDismiss = { moreSheetOpen = false },
        )
    }

    detailSticker?.let { sticker ->
        StickerDetailSheet(
            sticker = sticker,
            imageStore = container.images,
            categoryName = sticker.categoryId?.let { categoryId ->
                categories.firstOrNull { it.id == categoryId }?.name
            },
            onToggleFavorite = { viewModel.toggleFavorite(sticker.id) },
            onDismiss = viewModel::closeDetail,
        )
    }

    if (confirmDelete) {
        PredictiveBackAlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除表情") },
            text = { Text("确定删除所选的 ${selection.count} 张表情？此操作不可撤销。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        viewModel.deleteSelection()
                    },
                ) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("取消") }
            },
        )
    }
}

