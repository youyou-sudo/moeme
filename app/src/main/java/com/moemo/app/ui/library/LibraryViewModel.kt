package com.moemo.app.ui.library

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.moemo.app.AppContainer
import com.moemo.app.data.db.StickerEntity
import com.moemo.app.data.repo.SaveSettings
import com.moemo.app.media.FillFormat
import com.moemo.app.media.MimeTypes
import com.moemo.app.media.PickedFile
import com.moemo.app.media.SaveMode
import com.moemo.app.media.resolvePickedFile
import com.moemo.app.ui.components.ALL_STICKERS_ID
import com.moemo.app.ui.components.Message
import com.moemo.app.ui.components.MessageKind
import com.moemo.app.ui.components.RECENT_ID
import com.moemo.app.ui.components.selection.SelectionState
import com.moemo.app.ui.components.UNCATEGORIZED_ID
import com.moemo.app.ui.components.observeScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Backs both the home grid and a category's grid. Selection lives here so it survives
 * configuration changes and sheet round-trips.
 *
 * One scope at a time: [ALL_STICKERS_ID], [RECENT_ID], [UNCATEGORIZED_ID], or a category. The home
 * screen lets its tab strip switch it; a category screen is created with its own and does not move.
 */
@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class LibraryViewModel(
    private val container: AppContainer,
    initialScopeId: String = ALL_STICKERS_ID,
) : ViewModel() {

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _scopeId = MutableStateFlow(initialScopeId)

    /**
     * The slice of the library the grid shows: [ALL_STICKERS_ID], [RECENT_ID], [UNCATEGORIZED_ID],
     * or a category. Kept here rather than in the screen so the chosen tab comes back when the
     * screen does.
     */
    val scopeId: StateFlow<String> = _scopeId.asStateFlow()

    val selection = SelectionState()

    var savedIds by mutableStateOf<Set<String>>(emptySet())
        private set

    /**
     * The in-flight tab switch. Only a switch that has to take a 最近使用 snapshot is async: the
     * snapshot must land before the grid is handed the new scope, or the first frame would draw the
     * previous order and then re-order itself.
     */
    private var scopeSwitch: Job? = null

    /**
     * Switches the grid to another tab. The search box keeps its text and re-runs inside the new scope.
     *
     * Opening 最近使用 first snapshots the real use times ([com.moemo.app.data.repo.StickerRepository.commitRecentOrder])
     * and only then changes the scope. The tab is ordered by that snapshot, so a sticker used while
     * it is on screen keeps its place instead of re-ordering the grid on every tap.
     */
    fun selectScope(id: String) {
        if (id == _scopeId.value) return
        scopeSwitch?.cancel()
        if (id != RECENT_ID) {
            _scopeId.value = id
            return
        }
        val from = _scopeId.value
        scopeSwitch = viewModelScope.launch {
            container.stickers.commitRecentOrder()
            // A slow snapshot must not override a tab the user has already picked instead.
            if (_scopeId.value == from) _scopeId.value = id
        }
    }

    /**
     * The slice of the library the grid shows, or **null until the database has answered once**.
     *
     * Null is a third state rather than an empty library, because the two want different screens
     * drawn: a scope with nothing in it shows its empty state, while one whose rows are still on
     * their way shows the grid's skeleton. They used to be told apart by a separate "ready" flag
     * that a *second* query set — so it could flip true a frame before this list carried its first
     * value, and a category holding fourteen stickers painted 「这里还是空的」 for a third of a
     * second before the grid replaced it. One flow cannot disagree with itself: the list arriving
     * and the list being loaded are the same event.
     */
    val stickers: StateFlow<List<StickerEntity>?> = combine(
        _query
            // Debounce so each keystroke does not re-run the SQL query; empty clears immediately.
            .debounce { if (it.isBlank()) 0L else QUERY_DEBOUNCE_MS }
            .distinctUntilChanged(),
        _scopeId,
    ) { keyword, scope -> keyword to scope }
        .distinctUntilChanged()
        // The pair is the query: the scope flips at once, the keyword arrives debounced.
        .flatMapLatest { (keyword, scope) -> container.stickers.observeScope(keyword, scope) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val importProgress = container.importEngine.progress

    /** Sticker count per category (null key = uncategorised), kept live by Room. */
    val categoryCounts: StateFlow<Map<String?, Int>> = container.stickers.observeCategoryCounts()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    private val _messages = MutableSharedFlow<Message>(extraBufferCapacity = 16)
    val messages: SharedFlow<Message> = _messages.asSharedFlow()

    private val _storagePermissionRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val storagePermissionRequests: SharedFlow<Unit> = _storagePermissionRequests.asSharedFlow()

    private var pendingSaveIds: Set<String>? = null
    private var pendingSaveMode: SaveMode = SaveMode.LOAD

    fun setQuery(value: String) {
        _query.value = value
    }

    fun onTap(sticker: StickerEntity) {
        if (selection.selecting) {
            selection.toggle(sticker.id)
        } else {
            // A single tap loads the sticker into the Load slot for quick use in other apps.
            save(setOf(sticker.id), SaveMode.LOAD)
        }
    }

    fun onLongPress(sticker: StickerEntity) {
        selection.select(sticker.id)
    }

    /**
     * The single selected sticker, or null when the selection is empty or spans several. The
     * detail sheet is a per-image screen, so the caller uses this to decide whether it can open.
     */
    val singleSelectedId: String? get() = selection.selectedIds.singleOrNull()

    private val _detailId = MutableStateFlow<String?>(null)

    /**
     * The sticker the detail sheet is showing, observed live rather than snapshotted: OCR can fill
     * in while the sheet is open, and tags and the favourite flag are edited from inside it, so a
     * copy taken at open time would drift.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val detailSticker: StateFlow<StickerEntity?> = _detailId
        .flatMapLatest { id -> if (id == null) flowOf(null) else container.stickers.observeById(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun openDetail(id: String) {
        _detailId.value = id
    }

    fun closeDetail() {
        _detailId.value = null
    }

    fun toggleFavorite(id: String) {
        val current = detailSticker.value ?: return
        val next = !current.isFavorite
        viewModelScope.launch {
            container.stickers.setFavorite(id, next)
            _messages.emit(Message(if (next) "已收藏" else "已取消收藏", MessageKind.SUCCESS))
        }
    }

    fun clearSelection() = selection.clear()

    fun toggleSelectAll(visibleIds: Collection<String>) {
        if (selection.selectedIds.containsAll(visibleIds)) {
            selection.clear()
        } else {
            selection.setAll(visibleIds)
        }
    }

    /** Drops selected ids that a search or category change made invisible. */
    fun retainSelection(visibleIds: Collection<String>) {
        selection.retain(visibleIds.toSet())
    }

    // region import

    /**
     * The picker hands back whatever the user chose in the system file browser, which was asked for
     * pictures and WebM ([MimeTypes.IMPORT_SOURCES]). What actually arrives is still the provider's
     * call, so the batch goes through the same header-aware filter as a share ([classifyImage]): a
     * `.webm` reported as `application/octet-stream` still imports, and an unrelated video that
     * slipped through is reported instead of stored as an unreadable sticker.
     */
    fun importUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val (files, rejected) = withContext(Dispatchers.IO) {
                val picked = uris.mapNotNull { resolvePickedFile(container.context, it) }
                val importable = picked.mapNotNull(::classifyImage)
                importable to picked.size - importable.size
            }
            importFiles(files, targetCategoryId = scopeCategoryId(), notImages = rejected)
        }
    }

    /**
     * A folder batch-add. [intoCurrentCategory] is the category detail page's rule: the images land
     * in the category that page is showing (未分类 included), instead of in a category named after the
     * folder. The home grid passes false and keeps its long-standing "file it under the folder's
     * name" rule, whatever tab happens to be selected there.
     */
    fun importFolder(treeUri: Uri, intoCurrentCategory: Boolean) {
        viewModelScope.launch {
            val files = container.folderScanner.scan(treeUri)
            if (files.isEmpty()) {
                _messages.emit(
                    Message("没有找到可导入的图片或 WebM", MessageKind.INFO),
                )
                return@launch
            }
            if (intoCurrentCategory) {
                importFiles(files, targetCategoryId = scopeCategoryId())
                return@launch
            }
            // 首页没有固定的落点分类，整批图归到一个以文件夹命名的分类下。
            val folderName = container.folderScanner.displayName(treeUri)?.trim().orEmpty()
            importFiles(
                files = files,
                targetCategoryId = folderName
                    .takeIf { it.isNotBlank() }
                    ?.let { categoryForFolder(it) }
                    ?: scopeCategoryId(),
                targetCategoryName = folderName.ifBlank { null },
            )
        }
    }

    /**
     * The category a named folder import lands in: the existing category with that name, else a
     * fresh one. `add` can lose a race with another import, hence the second lookup.
     */
    private suspend fun categoryForFolder(name: String): String? =
        container.categories.findByName(name)
            ?: container.categories.add(name)
            ?: container.categories.findByName(name)

    /**
     * The category an import started from this screen lands in: the tab it is showing, or none.
     * The pseudo-tabs mean "no category" — that is what 未分类 is, and what 全部 and 最近使用
     * imports have always been (neither tab is a place a sticker can be filed into).
     */
    private fun scopeCategoryId(): String? =
        _scopeId.value.takeIf { it != ALL_STICKERS_ID && it != RECENT_ID && it != UNCATEGORIZED_ID }

    /**
     * [lead] is how the counts below are reported — 已导入 for a batch the user picked inside the app,
     * 已从分享导入 when the batch came from another app and the snackbar is the only thing that
     * explains why stickers just appeared. [notImages] is what a share carried which was not a
     * picture: it is reported rather than dropped in silence, or a batch of two pictures and one PDF
     * would look like all three went in.
     */
    private suspend fun importFiles(
        files: List<PickedFile>,
        targetCategoryId: String? = scopeCategoryId(),
        targetCategoryName: String? = null,
        lead: String = "已导入",
        notImages: Int = 0,
    ) {
        if (files.isEmpty()) {
            _messages.emit(Message("没有找到可导入的图片", MessageKind.INFO))
            return
        }
        val outcome = container.importEngine.import(files, targetCategoryId)
        _messages.emit(
            Message(
                text = buildString {
                    append("$lead ${outcome.added} 张")
                    if (targetCategoryName != null) append("到「$targetCategoryName」")
                    if (outcome.duplicates > 0) append("，${outcome.duplicates} 个重复已跳过")
                    if (notImages > 0) append("，$notImages 个不是图片或 WebM")
                    if (outcome.failed > 0) append("，${outcome.failed} 个无法读取")
                    if (outcome.errors.isNotEmpty()) append("；" + outcome.errors.first())
                },
                // A batch where some files could not be read is a partial failure and says so in
                // the error tone; one that merely skipped duplicates still succeeded.
                kind = if (outcome.failed > 0 || outcome.errors.isNotEmpty()) {
                    MessageKind.ERROR
                } else {
                    MessageKind.SUCCESS
                },
            ),
        )
        // The GIF conversion belongs to the import: the batch is converted here with the fixed
        // FFmpeg graph, so a later tap on 装填 finds a finished file instead of starting an encode.
        offerGifConversion(outcome.addedIds, container.settings.save.first().fillFormat)
        // Recognise the freshly imported images even if the user navigates away: the pass runs on
        // the application scope and any leftovers are picked up by the startup sweep.
        if (outcome.addedIds.isNotEmpty()) {
            container.applicationScope.launch {
                // Importing the first images is usually what "first use" means for OCR, and this is
                // where the model gets fetched. Awaiting it means the batch below is recognised in
                // this pass rather than waiting for the next sweep.
                container.ensureOcrModels()
                container.ocrBackfill.process(outcome.addedIds)
            }
        }
    }

    /**
     * 接收分享：其他应用点「分享」选 moemo 之后，把图片收进书库。
     *
     * Not [importUris], for two reasons. The user pressed 分享 in another app, so the tab the grid
     * happens to be showing is not where they meant the picture to land — and a grid filtered to some
     * category would hide the result outright, which reads as the share having done nothing. The batch
     * therefore goes to 未分类, the one landing spot that is predictable without the user being in the
     * app to choose one, and the message names it so the new stickers can be found afterwards.
     *
     * The share target accepts every mime type (see the manifest: senders disagree about what they
     * declare, and claiming image-only hid moemo from QQ and the like), so **anything at all** can
     * arrive here. Pictures go to the import engine; everything else is filtered out, because a PDF
     * stored as a "sticker" is a trap for every later decode. When nothing survives the filter the
     * user is told so — [noImageMessage] — rather than being shown a library that quietly ignored the
     * share they just made.
     */
    fun importSharedFiles(uris: List<Uri>) {
        viewModelScope.launch {
            // Resolving a uri and reading a header are both I/O, and this scope runs on Main.
            val (images, shared) = withContext(Dispatchers.IO) {
                val files = uris.mapNotNull { resolvePickedFile(container.context, it) }
                files.mapNotNull(::classifyImage) to files.size
            }
            if (images.isEmpty()) {
                _messages.emit(Message(noImageMessage(shared), MessageKind.INFO))
                return@launch
            }
            importFiles(
                files = images,
                targetCategoryId = null,
                targetCategoryName = "未分类",
                lead = "已从分享导入",
                notImages = shared - images.size,
            )
        }
    }

    /**
     * A shared file the import path can store, or null when it is not one.
     *
     * Pictures and the canonical animated container (WebM) both qualify: a sticker shared from
     * another app can legitimately be a short animation, and refusing it would make the share
     * silently do nothing. The mime type answers this whenever the sender declares something
     * meaningful, and the extension covers the senders that declare `application/octet-stream` but
     * keep the real name. What neither covers is the case that matters most here: an
     * `application/octet-stream` file with a generic name, which is how a chat app can hand over a
     * perfectly good photo with nothing in its metadata to say so. Its bytes still say so
     * ([MimeTypes.sniffMedia]), and the answer is written onto the [PickedFile] so the import stores
     * the file with the extension its content actually has.
     *
     * Blocking on purpose — the caller runs this on [Dispatchers.IO].
     */
    private fun classifyImage(file: PickedFile): PickedFile? {
        if (importable(file.mimeType)) return file
        if (importable(MimeTypes.fromExtension(file.name))) return file
        val sniffed = MimeTypes.sniffMedia(headerOf(file.uri)) ?: return null
        return file.copy(mimeType = sniffed)
    }

    /** The media types the import engine can store: pictures, plus WebM as the animated sticker. */
    private fun importable(mimeType: String?): Boolean = MimeTypes.isStickerSource(mimeType)

    /** The first bytes of a shared file; empty when it cannot be opened (no grant, already gone). */
    private fun headerOf(uri: Uri): ByteArray = runCatching {
        container.context.contentResolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(HEADER_BYTES)
            val read = input.read(buffer)
            if (read <= 0) ByteArray(0) else buffer.copyOf(read)
        }
    }.getOrNull() ?: ByteArray(0)

    // endregion

    // region save

    fun save(ids: Set<String>, mode: SaveMode) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            val target = container.settings.save.first()
            val needsPermission = target.treeUri == null && container.exporter.needsLegacyWritePermission()
            if (needsPermission) {
                pendingSaveIds = ids
                pendingSaveMode = mode
                _storagePermissionRequests.emit(Unit)
                return@launch
            }
            performSave(ids, target, mode)
        }
    }

    /**
     * Converts the animations of a batch that has just landed, ahead of the first fill.
     *
     * Only when the floating window is set to fill as GIF. Every animation used to be converted
     * unconditionally — the reasoning was that the GIF belongs to the import, not to the format the
     * window happens to be set to — but that wrote a 6–10× larger GIF per animation into a cache
     * that had no size limit and no way to reclaim it: 357 MiB on a real library, for a format the
     * user may never have picked. A user who switches to GIF later pays that encode on the tap
     * instead, once, which is the cache's job; see [convertImportedAnimationsToGif].
     *
     * Nothing is asked: the batch is converted with the fixed filter graph ([AnimatedGifConverter])
     * in the background.
     */
    private suspend fun offerGifConversion(addedIds: List<String>, format: FillFormat) {
        if (addedIds.isEmpty()) return
        if (format != FillFormat.GIF) return
        val animations = container.stickers.findAll(addedIds).filter { it.convertsToGif() }
        if (animations.isEmpty()) return
        container.warmGifFills(animations.map { it.id }, format)
    }

    /** True when filling this sticker as GIF re-encodes it. */
    private fun StickerEntity.convertsToGif(): Boolean =
        isAnimated && !mimeType.equals(FillFormat.GIF.mimeType, ignoreCase = true)

    fun onStoragePermissionResult(granted: Boolean) {
        val ids = pendingSaveIds ?: return
        pendingSaveIds = null
        if (!granted) {
            _messages.tryEmit(Message("没有存储权限，无法保存到相册", MessageKind.ERROR))
            return
        }
        val mode = pendingSaveMode
        viewModelScope.launch {
            performSave(ids, container.settings.save.first(), mode)
        }
    }

    fun saveSelection() = save(selection.selectedIds, SaveMode.LOAD)

    fun downloadSelection() = save(selection.selectedIds, SaveMode.DOWNLOAD)

    private suspend fun performSave(ids: Set<String>, target: SaveSettings, mode: SaveMode) {
        val stickers = container.stickers.findAll(ids)
        val outcome = container.saveCoordinator.save(stickers, target, mode)
        container.stickers.recordUse(ids)

        if (outcome.total == 0) {
            _messages.emit(
                Message(outcome.message ?: "保存失败，请检查保存目录", MessageKind.ERROR),
            )
            return
        }

        flashSaved(ids)
        selection.clear()
        _messages.emit(
            Message(
                text = when (mode) {
                    SaveMode.LOAD -> when {
                        outcome.failed > 0 -> "已装填 ${outcome.total} 张，${outcome.failed} 张失败"
                        outcome.current > 0 && outcome.saved == 0 -> "已在装填目录中"
                        else -> "已装填"
                    }

                    SaveMode.DOWNLOAD -> when {
                        outcome.failed > 0 -> "已下载 ${outcome.total} 张，${outcome.failed} 张失败"
                        outcome.current > 0 && outcome.saved == 0 -> "已在相册中"
                        else -> "已下载到相册"
                    }
                },
                kind = if (outcome.failed > 0) MessageKind.ERROR else MessageKind.SUCCESS,
            ),
        )
    }

    private fun flashSaved(ids: Set<String>) {
        savedIds = savedIds + ids
        viewModelScope.launch {
            delay(SAVED_FLASH_MS)
            savedIds = savedIds - ids
        }
    }

    // endregion

    // region edits

    fun deleteSelection() {
        val ids = selection.selectedIds
        if (ids.isEmpty()) return
        viewModelScope.launch {
            container.stickers.delete(ids)
            selection.clear()
            _messages.emit(Message("已删除 ${ids.size} 张", MessageKind.SUCCESS))
        }
    }

    fun assignCategory(categoryId: String?) {
        val ids = selection.selectedIds
        if (ids.isEmpty()) return
        viewModelScope.launch {
            container.stickers.setCategory(ids, categoryId)
            selection.clear()
            _messages.emit(
                Message(
                    text = if (categoryId == null) "已移至未分类" else "已归类",
                    kind = MessageKind.SUCCESS,
                ),
            )
        }
    }

    /**
     * Creates a category named [name] (or reuses the existing one with that name) and files the
     * current selection into it, so the move flow never dead-ends on a missing category.
     */
    fun assignToNewCategory(name: String) {
        val ids = selection.selectedIds
        val trimmed = name.trim()
        if (ids.isEmpty() || trimmed.isEmpty()) return
        viewModelScope.launch {
            val existing = container.categories.findByName(trimmed)
            val targetId = existing ?: container.categories.add(trimmed)
                ?: run {
                    _messages.emit(Message("分类名已存在", MessageKind.ERROR))
                    return@launch
                }
            container.stickers.setCategory(ids, targetId)
            selection.clear()
            _messages.emit(Message("已归类到「$trimmed」", MessageKind.SUCCESS))
        }
    }

    fun addTags(tags: List<String>) {
        val ids = selection.selectedIds
        if (ids.isEmpty() || tags.isEmpty()) return
        viewModelScope.launch {
            container.stickers.addTags(ids, tags)
            selection.clear()
            _messages.emit(Message("已添加标签", MessageKind.SUCCESS))
        }
    }

    // endregion

    private companion object {
        const val SAVED_FLASH_MS = 1200L
        const val QUERY_DEBOUNCE_MS = 150L

        /** Enough for every signature [MimeTypes.sniffMedia] looks at, including the ftyp brand. */
        const val HEADER_BYTES = 32
    }
}

/**
 * What a share that carried no picture at all is told.
 *
 * Three shapes, because the three cases are genuinely different. One file that is not a picture is
 * 该文件不是图片 — the sentence the share target promises the moment it accepts every mime type. A batch
 * of documents has to say how many, since "该文件" would point at one of them. And a share with no
 * attachment at all (a link handed over from a chat app) must not blame a file that is not there.
 *
 * Takes the number of files that were resolved rather than the number the sender listed: an uri that
 * could not even be named is not something to call "not a picture".
 */
internal fun noImageMessage(files: Int): String = when {
    files <= 0 -> "分享的内容里没有图片"
    files == 1 -> "该文件不是图片"
    else -> "分享的 $files 个文件都不是图片"
}

// I have nothing but my burger and I want nothing more

