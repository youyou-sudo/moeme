package com.moemo.app.ui.categories

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import com.moemo.app.ui.components.CategoryEmptyState
import com.moemo.app.ui.components.CornerAction
import com.moemo.app.ui.components.ImportProgressPill
import com.moemo.app.ui.components.ImportSheet
import com.moemo.app.ui.components.LocalMessages
import com.moemo.app.ui.components.LongPressTimeout
import com.moemo.app.ui.components.MoemoTopAppBar
import com.moemo.app.ui.components.PredictiveBackAlertDialog
import com.moemo.app.ui.components.SelectionMoreSheet
import com.moemo.app.ui.components.SkeletonGrid
import com.moemo.app.ui.components.STICKER_GRID_PADDING
import com.moemo.app.ui.components.StickerGrid
import com.moemo.app.ui.components.UNCATEGORIZED_ID
import com.moemo.app.ui.components.cornerActionTransform
import com.moemo.app.ui.components.fadeThroughTransform
import com.moemo.app.ui.components.selection.SelectionHeader
import com.moemo.app.ui.detail.StickerDetailSheet
import com.moemo.app.ui.library.LibraryBody
import com.moemo.app.ui.library.LibraryViewModel
import com.moemo.app.ui.library.libraryBodyState
import com.moemo.app.ui.nav.ChromeSlot
import com.moemo.app.ui.nav.LocalChrome
import com.moemo.app.ui.nav.SelectionActions
import kotlinx.coroutines.launch

/**
 * Chooses the category body from what is actually known, so no wrong shape is ever painted.
 *
 * [stickerCount] is null until the database has answered for this scope, and that null is
 * load-bearing: a category whose rows are still on their way shows the grid's skeleton, never its
 * empty state. Telling those two apart used to take a separate "ready" flag, set by a second
 * query, so a populated category could paint 「这里还是空的」 for a third of a second and then
 * jump into its grid. [libraryBodyState] is where that distinction lives now, so the home tab
 * cannot drift from it.
 *
 * [initiallyEmpty] is the count snapshot carried by the navigation entry — enough to draw the empty
 * state on the very first frame of a category the list page already knew was empty — while actual
 * stickers still win as soon as the database emits them.
 */
internal fun categoryBodyState(
    stickerCount: Int?,
    initiallyEmpty: Boolean,
): LibraryBody =
    if (stickerCount == null && initiallyEmpty) LibraryBody.Empty else libraryBodyState(stickerCount)

@Composable
fun CategoryDetailScreen(
    container: AppContainer,
    categoryId: String,
    initiallyEmpty: Boolean,
    onBack: () -> Unit,
    chromeSlot: ChromeSlot,
) {
    val uncategorized = categoryId == UNCATEGORIZED_ID
    val viewModel: LibraryViewModel = viewModel(
        key = "library:$categoryId",
        // The route id is the scope: 未分类 and a real category id are both scopes of the library.
        factory = viewModelFactory { initializer { LibraryViewModel(container, initialScopeId = categoryId) } },
    )

    val stickers by viewModel.stickers.collectAsStateWithLifecycle()
    // Null means "the database has not answered yet"; every reader below wants the rows.
    val rows = stickers.orEmpty()
    // One id list per emitted page: the header and the retain effect both need it.
    val visibleIds = remember(rows) { rows.map { it.id } }
    val progress by viewModel.importProgress.collectAsStateWithLifecycle()
    val categories by container.categories.observeAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val categoryCounts by viewModel.categoryCounts.collectAsStateWithLifecycle()
    val category by container.categories.observeById(categoryId).collectAsStateWithLifecycle(initialValue = null)
    val grid by container.settings.grid.collectAsStateWithLifecycle(initialValue = GridSettings())

    val messages = LocalMessages.current
    val chrome = LocalChrome.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val selection = viewModel.selection

    // Back leaves selection before it leaves the screen — see HomeScreen for the same rule.
    BackHandler(enabled = selection.selecting) { viewModel.clearSelection() }

    val gridState = rememberLazyGridState()
    var importSheetOpen by remember { mutableStateOf(false) }
    var tagSheetOpen by remember { mutableStateOf(false) }
    var categorySheetOpen by remember { mutableStateOf(false) }
    var moreSheetOpen by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val detailSticker by viewModel.detailSticker.collectAsStateWithLifecycle()
    // The same “动态图转 GIF” question the home screen asks — a category's screen imports too,
    // so it must be able to answer it there as well.

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        viewModel.importUris(uris)
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            // 分类详情页选文件夹批量添加时，整批图直接进这个分类，不按文件夹名新建分类。
            viewModel.importFolder(uri, intoCurrentCategory = true)
        }
    }

    LaunchedEffect(viewModel) { viewModel.messages.collect { messages.show(it) } }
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

    // The add button steps out of the way while the category is being scrolled down, exactly as it
    // does on the home screen — the two grids are the same grid, so they behave the same way.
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

    val bodyTransform = fadeThroughTransform()
    val cornerTransform = cornerActionTransform()

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
                AnimatedContent(
                    targetState = selection.selecting,
                    transitionSpec = { bodyTransform },
                    label = "categoryHeader",
                ) { selecting ->
                    if (selecting) {
                        SelectionHeader(
                            count = selection.count,
                            allSelected = visibleIds.isNotEmpty() &&
                                selection.selectedIds.containsAll(visibleIds),
                            onToggleSelectAll = { viewModel.toggleSelectAll(visibleIds) },
                            onClear = { viewModel.clearSelection() },
                        )
                    } else {
                        MoemoTopAppBar(
                            title = if (uncategorized) "未分类" else category?.name ?: "分类",
                            containerColor = Color.Transparent,
                            navigationIcon = {
                                IconButton(onClick = onBack) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                                }
                            },
                            actions = {
                                // No count until the rows are the database's answer: orEmpty() would
                                // print 「0 张」 over a category that has fourteen.
                                stickers?.let { known ->
                                    Text(
                                        text = "${known.size} 张",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(end = 16.dp),
                                    )
                                }
                            },
                        )
                    }
                }
            }

            Box(Modifier.weight(1f)) {
                AnimatedContent(
                    targetState = categoryBodyState(
                        stickerCount = stickers?.size,
                        initiallyEmpty = initiallyEmpty,
                    ),
                    transitionSpec = { bodyTransform },
                    label = "categoryBody",
                ) { body ->
                    when (body) {
                        // The skeleton wears the grid's own padding, so the swap from plates to
                        // tiles is a fade in place rather than a list that shifts under itself.
                        LibraryBody.Loading -> SkeletonGrid(
                            columns = grid.columns,
                            contentPadding = STICKER_GRID_PADDING,
                        )
                        LibraryBody.Empty -> CategoryEmptyState(onAdd = { importSheetOpen = true })
                        LibraryBody.Content -> LongPressTimeout {
                            StickerGrid(
                                stickers = rows,
                                imageStore = container.images,
                                selection = selection,
                                savedIds = viewModel.savedIds,
                                onTap = viewModel::onTap,
                                onLongPress = viewModel::onLongPress,
                                state = gridState,
                                columns = grid.columns,
                                onColumnsChange = { columns ->
                                    scope.launch { container.settings.setGridColumns(columns) }
                                },
                                contentPadding = STICKER_GRID_PADDING,
                                importing = progress.running,
                                // The detail route is the page on screen whenever it is composed;
                                // only the sticker sheet, which dims but keeps the grid, turns it off.
                                active = detailSticker == null,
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
                label = "categoryCornerAction",
            ) { action ->
                when (action) {
                    CornerAction.Progress ->
                        ImportProgressPill(done = progress.done, total = progress.total)

                    CornerAction.Hidden -> Unit

                    CornerAction.Action -> ExtendedFloatingActionButton(
                        onClick = { importSheetOpen = true },
                        icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                        text = { Text("添加表情") },
                    )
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
            // 分类页里文件夹导入不再按文件夹名新建分类，整批图直接进这个分类。
            folderSupportingText = "直接导入到这里（图片和 WebM），不新建分类",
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
            onPick = { target ->
                viewModel.assignCategory(target)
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
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } },
        )
    }
}
