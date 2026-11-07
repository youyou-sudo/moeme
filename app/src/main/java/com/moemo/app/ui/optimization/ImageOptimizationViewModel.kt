package com.moemo.app.ui.optimization

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.SingletonImageLoader
import com.moemo.app.AppContainer
import com.moemo.app.data.db.OptimizationEntity
import com.moemo.app.data.db.PendingOptimization
import com.moemo.app.data.db.StickerEntity
import com.moemo.app.data.repo.ImageOptimizationRepository.BatchResult
import com.moemo.app.media.OptimizationQuality
import com.moemo.app.ui.components.Message
import com.moemo.app.ui.components.MessageKind
import com.moemo.app.ui.components.selection.SelectionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The two halves of the page: the filterable library, and the results waiting to be kept. */
enum class OptimizationTab(val label: String) {
    FILTER("筛选"),
    PENDING("优化列表"),
}

/** Which images a quality pick is about to be applied to. */
sealed interface OptimizationQualityRequest {
    data class Single(val stickerId: String) : OptimizationQualityRequest
    data object Selection : OptimizationQualityRequest
}

/**
 * How far a running optimization has got.
 *
 * Progress is a [StateFlow] rather than a notice because a batch is several files of decoding and
 * encoding: without a number on screen the page would look frozen for however long that takes.
 * A null value is "no job running"; it is also the only signal the UI needs to hide the bar.
 */
data class OptimizationJob(val title: String, val done: Int, val total: Int) {
    /** For a determinate [androidx.compose.material3.LinearProgressIndicator]. */
    val fraction: Float get() = if (total <= 0) 0f else done.toFloat() / total
}

/**
 * Everything this page knows, kept here rather than in the screen so a rotation, a sheet round trip
 * or the full-screen comparison does not drop a filter, a selection or a running job's progress.
 *
 * Two flows, two selections: the 筛选 grid selects stickers (which are then optimized) and the
 * 优化列表 grid selects pending results (which are then saved or discarded). They act on different
 * rows with different verbs, so sharing one [SelectionState] would let a selection of pending ids
 * reach the optimizer — or a selection of stickers reach 放弃优化.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ImageOptimizationViewModel(private val container: AppContainer) : ViewModel() {

    // Both lists come from Room. A failure here means the database itself could not be read, which
    // is the one situation the page cannot answer by looking at the rows it already has.
    private val reload = MutableStateFlow(0)
    private val _loadError = MutableStateFlow(false)
    val loadError: StateFlow<Boolean> = _loadError.asStateFlow()

    /** Null until the database has answered once; the screen draws its skeleton until then. */
    val stickers: StateFlow<List<StickerEntity>?> = reload
        .flatMapLatest {
            container.stickers.observe("").catch {
                _loadError.value = true
                emit(emptyList())
            }
        }
        .stateIn<List<StickerEntity>?>(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

    /** Null until the database has answered once, same as [stickers]. */
    val pending: StateFlow<List<PendingOptimization>?> = reload
        .flatMapLatest {
            container.optimizations.observePending().catch {
                _loadError.value = true
                emit(emptyList())
            }
        }
        .stateIn<List<PendingOptimization>?>(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

    private val _filter = MutableStateFlow(OptimizationFilter())
    val filter: StateFlow<OptimizationFilter> = _filter.asStateFlow()

    /** The 筛选 grid's rows: [stickers] narrowed by [filter]. */
    val filtered: StateFlow<List<StickerEntity>> = combine(stickers, _filter) { rows, filter ->
        rows.orEmpty().applyOptimizationFilter(filter)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

    private val _tab = MutableStateFlow(OptimizationTab.FILTER)
    val tab: StateFlow<OptimizationTab> = _tab.asStateFlow()

    val selection = SelectionState()
    val pendingSelection = SelectionState()

    private val _progress = MutableStateFlow<OptimizationJob?>(null)
    val progress: StateFlow<OptimizationJob?> = _progress.asStateFlow()

    private val _qualityRequest = MutableStateFlow<OptimizationQualityRequest?>(null)
    val qualityRequest: StateFlow<OptimizationQualityRequest?> = _qualityRequest.asStateFlow()

    private val _detailId = MutableStateFlow<String?>(null)
    val detailSticker: StateFlow<StickerEntity?> = combine(stickers, _detailId) { rows, id ->
        if (id == null || rows == null) null else rows.firstOrNull { it.id == id }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

    /**
     * The compression history of the open detail sheet.
     *
     * Repo-driven rather than snapshotted when the sheet opens: 优化列表 is showing the same rows,
     * and a result saved from there has to read as 已保存 here without the sheet being reopened.
     */
    val history: StateFlow<List<OptimizationEntity>> = _detailId
        .flatMapLatest { id ->
            if (id == null) {
                flowOf<List<OptimizationEntity>>(emptyList())
            } else {
                container.optimizations.observeForSticker(id).catch { emit(emptyList()) }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

    private val _compareId = MutableStateFlow<String?>(null)
    private val _compareError = MutableStateFlow<String?>(null)

    /** The pending row the comparison dialog is showing, or null once it has been saved or discarded. */
    val comparePending: StateFlow<PendingOptimization?> = combine(pending, _compareId) { rows, id ->
        if (id == null || rows == null) null else rows.firstOrNull { it.id == id }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

    /** Why the last 保存优化 / 放弃优化 in the comparison failed, shown inside the dialog. */
    val compareError: StateFlow<String?> = _compareError.asStateFlow()

    private val _applying = MutableStateFlow(false)
    val applyingOptimizations: StateFlow<Boolean> = _applying.asStateFlow()

    private val _messages = MutableSharedFlow<Message>(extraBufferCapacity = 16)
    val messages: SharedFlow<Message> = _messages.asSharedFlow()

    init {
        // A filter change can take the selected rows out of the grid; ids that are no longer on
        // screen must not stay selected, or 优化 would start work for images the user cannot see.
        viewModelScope.launch {
            filtered.collect { rows -> selection.retain(rows.map { it.id }.toSet()) }
        }
        viewModelScope.launch {
            pending.filterNotNull().collect { rows -> pendingSelection.retain(rows.map { it.id }.toSet()) }
        }
    }

    fun retryLoad() {
        _loadError.value = false
        reload.update { it + 1 }
    }

    fun selectTab(tab: OptimizationTab) {
        if (tab == _tab.value) return
        _tab.value = tab
        // The batch bar replaces the tab row, so this is unreachable with a live selection; clearing
        // anyway keeps a stale selection from reappearing if that guard ever changes.
        selection.clear()
        pendingSelection.clear()
    }

    fun setTypeFilter(type: OptimizationTypeFilter) {
        _filter.update { it.copy(type = type) }
    }

    fun setSizeFilter(size: OptimizationSizeFilter) {
        _filter.update { it.copy(size = size) }
    }

    fun setCustomSize(megabytes: Double) {
        _filter.update {
            it.copy(size = OptimizationSizeFilter.CUSTOM, customMegabytes = megabytes)
        }
    }

    fun resetFilter() {
        _filter.value = OptimizationFilter()
    }

    fun openDetail(sticker: StickerEntity) {
        _detailId.value = sticker.id
    }

    fun closeDetail() {
        _detailId.value = null
    }

    fun requestQualityFor(stickerId: String) {
        // A second job would have to share the optimizer and the progress bar, and neither can
        // describe two files at once; refusing to open the picker is clearer than a sheet whose
        // rows all refuse taps.
        if (_progress.value != null) return
        _qualityRequest.value = OptimizationQualityRequest.Single(stickerId)
    }

    fun requestQualityForSelection() {
        if (_progress.value != null || !selection.selecting) return
        _qualityRequest.value = OptimizationQualityRequest.Selection
    }

    fun dismissQualityRequest() {
        _qualityRequest.value = null
    }

    /**
     * Starts the optimization the open quality picker is for, then closes the picker.
     *
     * The list of targets is read from the latest rows rather than from the request, because a
     * row's stored bytes are what the optimizer opens: a sticker that was deleted between the tap
     * and the pick would otherwise be optimized from metadata whose file is already gone.
     */
    fun confirmQuality(quality: OptimizationQuality) {
        val request = _qualityRequest.value ?: return
        if (_progress.value != null) return
        _qualityRequest.value = null

        val rows = stickers.value.orEmpty()
        val targets = when (request) {
            is OptimizationQualityRequest.Single -> rows.filter { it.id == request.stickerId }
            OptimizationQualityRequest.Selection -> {
                val ids = selection.selectedIds
                rows.filter { it.id in ids }
            }
        }
        if (targets.isEmpty()) {
            _messages.tryEmit(Message("没有可优化的图片", MessageKind.INFO))
            return
        }
        runOptimization(targets, quality)
    }

    private fun runOptimization(targets: List<StickerEntity>, quality: OptimizationQuality) {
        viewModelScope.launch {
            val title = if (targets.size == 1) {
                targets.single().title.ifBlank { "图片" }
            } else {
                "${targets.size} 张图片"
            }
            var finished = 0
            var failed = 0
            _progress.value = OptimizationJob(title, done = 0, total = targets.size)
            for (sticker in targets) {
                try {
                    container.optimizations.optimize(sticker, quality)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    // One unreadable file must not abandon the rest of the batch: the loop keeps
                    // going and the notice says how many failed, which is what "reports failures
                    // without crashing" means for a selection of ten.
                    failed++
                }
                finished++
                _progress.value = OptimizationJob(title, finished, targets.size)
            }
            _progress.value = null
            selection.clear()

            val text = when {
                failed == 0 -> "已优化 $finished 张，可在「优化列表」查看"
                failed == finished -> "优化失败，$failed 张都没能处理"
                else -> "已优化 ${finished - failed} 张，$failed 张失败"
            }
            _messages.emit(
                Message(text = text, kind = if (failed > 0) MessageKind.ERROR else MessageKind.SUCCESS),
            )
        }
    }

    fun saveSelectedPending() {
        applyPending(pendingSelection.selectedIds, save = true)
    }

    fun discardSelectedPending() {
        applyPending(pendingSelection.selectedIds, save = false)
    }

    fun saveCompare() {
        _compareId.value?.let { applyPending(listOf(it), save = true) }
    }

    fun discardCompare() {
        _compareId.value?.let { applyPending(listOf(it), save = false) }
    }

    fun openCompare(pendingId: String) {
        _compareError.value = null
        _compareId.value = pendingId
    }

    fun closeCompare() {
        // Closing mid-write would leave the write running with nothing on screen saying so.
        if (_applying.value) return
        _compareId.value = null
        _compareError.value = null
    }

    fun clearCompareError() {
        _compareError.value = null
    }

    /**
     * Saves or discards pending rows, reporting the outcome once.
     *
     * The two actions are one path because they answer the same question — "is this result kept or
     * not" — and differ only in which repository call runs and which verb the notice uses. Both
     * return counts instead of throwing per-row failures, so a batch with one locked file still
     * reports the rows that did land.
     */
    private fun applyPending(ids: Collection<String>, save: Boolean) {
        if (ids.isEmpty() || _applying.value) return
        viewModelScope.launch {
            _applying.value = true
            // A retry is a new attempt, so the previous attempt's failure text must not sit in the
            // dialog while the new one is running.
            if (_compareId.value != null) _compareError.value = null
            try {
                val result = if (save) {
                    container.optimizations.save(ids)
                } else {
                    container.optimizations.discard(ids)
                }
                reportApplied(result, save)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                val text = "${if (save) "保存" else "放弃"}优化失败：${failure.message ?: "未知错误"}"
                if (_compareId.value != null) _compareError.value = text
                _messages.emit(Message(text = text, kind = MessageKind.ERROR))
            } finally {
                _applying.value = false
            }
        }
    }

    private suspend fun reportApplied(result: BatchResult, save: Boolean) {
        val verb = if (save) "保存" else "放弃"
        val text = when {
            result.failed > 0 && result.succeeded > 0 -> "已$verb ${result.succeeded} 张，${result.failed} 张失败"
            result.failed > 0 -> "${verb}优化失败，${result.failed} 张未能处理"
            else -> "已$verb ${result.succeeded} 张优化"
        }
        if (result.failed > 0 && _compareId.value != null) _compareError.value = text
        // Saved rows are gone from 优化列表; keeping their ids would make the next batch a set of
        // ids the repository cannot find. Failed rows stay on screen, where the notice points.
        pendingSelection.clear()
        // A save can rewrite the original's bytes under the same storage key — a GIF optimized to
        // GIF keeps `stickers/<id>.gif` — and StickerImage's Coil memory key carries no mtime,
        // so a grid that already decoded the old file would keep showing the pre-save artwork.
        // Dropping the decoded bitmaps makes the next request read the replaced file; discard
        // needs nothing here, because pending files have unique paths and no original changed.
        if (save && result.succeeded > 0) {
            SingletonImageLoader.get(container.context).memoryCache?.clear()
        }
        _messages.emit(
            Message(text = text, kind = if (result.failed > 0) MessageKind.ERROR else MessageKind.SUCCESS),
        )
    }

    /** Long enough for a sheet or dialog dismissal to not restart the database observers. */
    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
