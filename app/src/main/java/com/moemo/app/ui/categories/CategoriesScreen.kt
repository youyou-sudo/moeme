package com.moemo.app.ui.categories

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.moemo.app.AppContainer
import com.moemo.app.data.db.CategoryEntity
import com.moemo.app.data.db.CategoryPreview
import com.moemo.app.media.ImageStore
import com.moemo.app.ui.components.CATEGORY_AVATAR_CORNER
import com.moemo.app.ui.components.CATEGORY_AVATAR_SIZE
import com.moemo.app.ui.components.CategoryAvatar
import com.moemo.app.ui.components.categoryAvatarsAnimate
import com.moemo.app.ui.components.rememberResumed
import com.moemo.app.ui.components.LocalMessages
import com.moemo.app.ui.components.Message
import com.moemo.app.ui.components.MessageKind
import com.moemo.app.ui.components.MoemoTopAppBar
import com.moemo.app.ui.components.PredictiveBackAlertDialog
import com.moemo.app.ui.components.SkeletonGrid
import com.moemo.app.ui.components.UNCATEGORIZED_ID
import com.moemo.app.ui.components.rememberPressFeedback
import com.moemo.app.ui.theme.LocalReduceMotion
import com.moemo.app.ui.theme.effects
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

@Composable
fun CategoriesScreen(
    container: AppContainer,
    onOpenCategory: (categoryId: String, initiallyEmpty: Boolean) -> Unit,
    /** 从「分类动态顺序」的提示跳回设置页。 */
    onOpenSettings: () -> Unit,
    /**
     * 这一页是否当前正在显示（当前 tab 且没有被详情盖住）。三页始终 composed，分类头像要靠它停下
     * 非当前页的动图解码——见 [categoryAvatarsAnimate]。
     */
    active: Boolean = true,
) {
    val viewModel: CategoriesViewModel = viewModel(
        factory = viewModelFactory { initializer { CategoriesViewModel(container) } },
    )

    val ready by viewModel.ready.collectAsStateWithLifecycle()
    val categories by viewModel.categories.collectAsStateWithLifecycle()
    val counts by viewModel.counts.collectAsStateWithLifecycle()
    val countsReady by viewModel.countsReady.collectAsStateWithLifecycle()
    val previews by viewModel.previews.collectAsStateWithLifecycle()
    val uncategorized by viewModel.uncategorizedCount.collectAsStateWithLifecycle()
    val messages = LocalMessages.current

    var editing by remember { mutableStateOf<CategoryEntity?>(null) }
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<CategoryEntity?>(null) }
    var nameInput by remember { mutableStateOf("") }

    LaunchedEffect(viewModel) { viewModel.messages.collect { messages.show(it) } }
    LaunchedEffect(viewModel) {
        viewModel.dynamicOrderDisabled.collect {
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

    // 分类头像的页面级门控：复用网格同一套判定（当前页 + 窗口前台 + 未开 reduceMotion），列表行再把
    // 自己的拖动状态与它求与（见 [categoryAvatarsAnimate]）。
    val windowResumed = rememberResumed()
    val reduceMotion = LocalReduceMotion.current

    val haptics = LocalHapticFeedback.current
    val listState = rememberLazyListState()
    val reorderableState = rememberReorderableLazyListState(listState) { from, to ->
        viewModel.move(from.index - 1, to.index - 1)
        haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            MoemoTopAppBar(title = "分类")

            // Do not expose a row before the counts have arrived. An empty category has no row in
            // the grouped count query, so treating the initial empty map as final would label a
            // populated category as empty before its detail page even opens.
            if (!ready || !countsReady) {
                SkeletonGrid(modifier = Modifier.fillMaxSize())
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    item(key = "uncategorized") {
                        CategoryRow(
                            name = "未分类",
                            count = uncategorized,
                            imageStore = container.images,
                            avatar = null,
                            isDragging = false,
                            pageActive = active,
                            windowResumed = windowResumed,
                            reduceMotion = reduceMotion,
                            draggableHandle = null,
                            onClick = { onOpenCategory(UNCATEGORIZED_ID, uncategorized == 0) },
                            onEdit = null,
                        )
                    }
                    itemsIndexed(categories, key = { _, category -> category.id }) { index, category ->
                        ReorderableItem(reorderableState, key = category.id) { isDragging ->
                            CategoryRow(
                                name = category.name,
                                count = counts[category.id] ?: 0,
                                imageStore = container.images,
                                avatar = previews[category.id],
                                isDragging = isDragging,
                                pageActive = active,
                                windowResumed = windowResumed,
                                reduceMotion = reduceMotion,
                                modifier = Modifier.longPressDraggableHandle(
                                    onDragStarted = {
                                        haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                                    },
                                ),
                                draggableHandle = {
                                    // A pointer-only handle is unreachable with TalkBack or switch
                                    // access: "double tap to activate" fell through an empty onClick.
                                    // The drag stays for pointers; the two actions are the same move
                                    // for everyone who cannot drag.
                                    Box(
                                        modifier = Modifier
                                            .size(48.dp)
                                            .draggableHandle(
                                                onDragStarted = {
                                                    haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                                                },
                                            )
                                            .semantics {
                                                contentDescription = "拖动排序"
                                                customActions = buildList {
                                                    if (index > 0) add(
                                                        CustomAccessibilityAction("上移") {
                                                            viewModel.move(index, index - 1)
                                                            true
                                                        },
                                                    )
                                                    if (index < categories.lastIndex) add(
                                                        CustomAccessibilityAction("下移") {
                                                            viewModel.move(index, index + 1)
                                                            true
                                                        },
                                                    )
                                                }
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(Icons.Filled.DragHandle, contentDescription = null)
                                    }
                                },
                                onClick = {
                                    onOpenCategory(
                                        category.id,
                                        (counts[category.id] ?: 0) == 0,
                                    )
                                },
                                onEdit = {
                                    editing = category
                                    nameInput = category.name
                                },
                            )
                        }
                    }
                }
            }
        }

        ExtendedFloatingActionButton(
            onClick = {
                creating = true
                nameInput = ""
            },
            icon = { Icon(Icons.Filled.Add, contentDescription = null) },
            text = { Text("新建分类") },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp),
        )
    }

    if (creating || editing != null) {
        val target = editing
        CategoryEditorDialog(
            title = if (target == null) "新建分类" else "编辑分类",
            name = nameInput,
            onNameChange = { nameInput = it },
            onDismiss = {
                creating = false
                editing = null
            },
            onDelete = target?.let {
                {
                    deleting = it
                    creating = false
                    editing = null
                }
            },
            onSave = {
                if (target == null) viewModel.add(nameInput) else viewModel.rename(target.id, nameInput)
                creating = false
                editing = null
            },
        )
    }

    deleting?.let { target ->
        PredictiveBackAlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删除分类") },
            text = { Text("删除「${target.name}」后，里面的表情会变成未分类。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.delete(target.id)
                        deleting = null
                    },
                ) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun CategoryEditorDialog(
    title: String,
    name: String,
    onNameChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onDelete: (() -> Unit)?,
    onSave: () -> Unit,
) {
    PredictiveBackAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = onNameChange,
                label = { Text("分类名") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (name.isNotBlank()) onSave() }),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = onSave, enabled = name.isNotBlank()) { Text("保存") }
        },
        dismissButton = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onDelete != null) {
                    TextButton(onClick = onDelete) {
                        Text("删除", color = MaterialTheme.colorScheme.error)
                    }
                }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        },
    )
}

@Composable
private fun CategoryRow(
    name: String,
    count: Int,
    imageStore: ImageStore,
    avatar: CategoryPreview?,
    isDragging: Boolean,
    pageActive: Boolean,
    windowResumed: Boolean,
    reduceMotion: Boolean,
    draggableHandle: (@Composable () -> Unit)?,
    onClick: (() -> Unit)?,
    onEdit: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    // Lifting a row changes its tone, and a tone is a colour — effects motion, so it never overshoots.
    val rowTone by animateColorAsState(
        targetValue = if (isDragging) {
            MaterialTheme.colorScheme.surfaceContainerHighest
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        animationSpec = effects<Color>(),
        label = "categoryRowTone",
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            // Minimum rather than fixed: a row still holds together when the system text size is
            // turned up, instead of clipping the label to its 64dp.
            .heightIn(min = 64.dp)
            // The press feedback wraps everything the row draws, so the whole plate shrinks under
            // the finger rather than the label sliding around inside a stationary background.
            .then(Modifier.rememberPressFeedback(interaction))
            .clip(MaterialTheme.shapes.medium)
            .background(rowTone)
            .then(
                if (onClick != null) {
                    Modifier.clickable(interactionSource = interaction, onClick = onClick)
                } else {
                    Modifier
                },
            )
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (draggableHandle != null) {
            draggableHandle()
        } else {
            Box(Modifier.size(48.dp))
        }
        CategoryAvatar(
            avatar = avatar,
            imageStore = imageStore,
            size = CATEGORY_AVATAR_SIZE,
            corner = CATEGORY_AVATAR_CORNER,
            // 两个理由求与：页面活跃（[categoryAvatarsAnimate]）与「拖动时不播」。被拖动的行在手指下
            // 移动，再叠一层运动是噪音，poster 已经是同一张画。
            animate = categoryAvatarsAnimate(
                pageActive = pageActive,
                windowResumed = windowResumed,
                reduceMotion = reduceMotion,
                dragging = isDragging,
            ),
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 16.dp),
        ) {
            Text(
                text = name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "$count 张",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            }
        if (onEdit != null) {
            IconButton(onClick = onEdit) {
                Icon(Icons.Filled.Edit, contentDescription = "编辑")
            }
        }
        if (onClick != null) {
            // Auto-mirrored so the affordance points the right way in RTL locales too.
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null)
        } else {
            Box(Modifier.size(24.dp))
        }
    }
}

