package com.moemo.app.ui.categories

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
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
import com.moemo.app.ui.components.SelectionMoreSheet
import com.moemo.app.ui.components.SkeletonGrid
import com.moemo.app.ui.components.StickerGrid
import com.moemo.app.ui.components.UNCATEGORIZED_ID
import com.moemo.app.ui.components.cornerActionTransform
import com.moemo.app.ui.components.fadeThroughTransform
import com.moemo.app.ui.components.selection.SelectionHeader
import com.moemo.app.ui.detail.StickerDetailSheet
import com.moemo.app.ui.library.LibraryViewModel
import com.moemo.app.ui.nav.ChromeSlot
import com.moemo.app.ui.nav.LocalChrome
import com.moemo.app.ui.nav.SelectionActions
import kotlinx.coroutines.launch

/**
 * What this screen's grid area is showing — the same three shapes as the home screen's library.
 */
internal enum class CategoryBody { Loading, Empty, Content }

/**
 * Chooses the category body without making an empty category flash its loading skeleton.
 *
 * [initiallyEmpty] is the count snapshot carried by the navigation entry. It is enough to show the
 * empty state immediately, while actual stickers still win as soon as the database emits them.
 */
internal fun categoryBodyState(
    ready: Boolean,
    stickerCount: Int,
    initiallyEmpty: Boolean,
): CategoryBody = when {
    stickerCount > 0 -> CategoryBody.Content
    ready -> CategoryBody.Empty
    initiallyEmpty -> CategoryBody.Empty
    else -> CategoryBody.Loading
}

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
    val ready by viewModel.ready.collectAsStateWithLifecycle()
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

    val gridState = rememberLazyGridState()
    var importSheetOpen by remember { mutableStateOf(false) }
    var tagSheetOpen by remember { mutableStateOf(false) }
    var categorySheetOpen by remember { mutableStateOf(false) }
    var moreSheetOpen by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val detailSticker by viewModel.detailSticker.collectAsStateWithLifecycle()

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
    LaunchedEffect(stickers) { viewModel.retainSelection(stickers.map { it.id }) }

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
                            allSelected = stickers.isNotEmpty() && stickers.all { it.id in selection.selectedIds },
                            onToggleSelectAll = { viewModel.toggleSelectAll(stickers.map { it.id }) },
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
                                Text(
                                    text = "${stickers.size} 张",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(end = 16.dp),
                                )
                            },
                        )
                    }
                }
            }

            Box(Modifier.weight(1f)) {
                AnimatedContent(
                    targetState = categoryBodyState(
                        ready = ready,
                        stickerCount = stickers.size,
                        initiallyEmpty = initiallyEmpty,
                    ),
                    transitionSpec = { bodyTransform },
                    label = "categoryBody",
                ) { body ->
                    when (body) {
                        CategoryBody.Loading -> SkeletonGrid(columns = grid.columns)
                        CategoryBody.Empty -> CategoryEmptyState(onAdd = { importSheetOpen = true })
                        CategoryBody.Content -> LongPressTimeout {
                            StickerGrid(
                                stickers = stickers,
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
                                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp),
                                importing = progress.running,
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
        AlertDialog(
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
