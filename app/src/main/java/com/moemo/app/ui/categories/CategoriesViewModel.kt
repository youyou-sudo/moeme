package com.moemo.app.ui.categories

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.moemo.app.AppContainer
import com.moemo.app.data.db.CategoryEntity
import com.moemo.app.data.db.CategoryPreview
import com.moemo.app.ui.components.Message
import com.moemo.app.ui.components.MessageKind
import com.moemo.app.ui.components.categoriesInDisplayOrder
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class CategoriesViewModel(private val container: AppContainer) : ViewModel() {

    private val _categories = MutableStateFlow<List<CategoryEntity>>(emptyList())
    val categories: StateFlow<List<CategoryEntity>> = _categories.asStateFlow()

    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    val counts: StateFlow<Map<String?, Int>> = container.stickers.observeCategoryCounts()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /**
     * Whether [counts] has received its first database snapshot.
     *
     * A category with no stickers has no row in the grouped count query, so an empty map means
     * either "there are no stickers" or "the query has not answered yet". The distinction matters
     * before opening a category: treating the latter as empty would skip the real query and show
     * the wrong state for a category that does contain stickers.
     */
    val countsReady: StateFlow<Boolean> = counts
        .map { true }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Category id → the sticker drawn as that category's avatar. Missing = no image to show. */
    val previews: StateFlow<Map<String, CategoryPreview>> = container.stickers.observeCategoryPreviews()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    val uncategorizedCount: StateFlow<Int> = counts.map { it[null] ?: 0 }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    private val _messages = MutableSharedFlow<Message>(extraBufferCapacity = 8)
    val messages: SharedFlow<Message> = _messages.asSharedFlow()

    /** Emits when a manual reorder turned 分类动态顺序 off; the screen shows the notice + 去设置. */
    private val _dynamicOrderDisabled = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val dynamicOrderDisabled: SharedFlow<Unit> = _dynamicOrderDisabled.asSharedFlow()

    private var writeInFlight = false

    init {
        viewModelScope.launch {
            combine(
                container.categories.observeAll(),
                container.stickers.observeCategoryUsage(),
                container.settings.categoryDynamicOrder,
            ) { list, usage, dynamicOrder ->
                categoriesInDisplayOrder(list, usage, dynamicOrder)
            }.collect { list ->
                if (!writeInFlight) _categories.value = list
                if (!_ready.value) _ready.value = true
            }
        }
    }

    fun add(name: String) {
        viewModelScope.launch {
            if (container.categories.add(name) == null) {
                _messages.emit(Message("分类名已存在", MessageKind.ERROR))
            }
        }
    }

    fun rename(id: String, name: String) {
        viewModelScope.launch {
            if (!container.categories.rename(id, name)) {
                _messages.emit(Message("分类名已存在", MessageKind.ERROR))
            }
        }
    }

    fun delete(id: String) {
        viewModelScope.launch {
            container.categories.delete(id)
            _messages.emit(Message("已删除分类，表情已移至未分类", MessageKind.SUCCESS))
        }
    }

    /** Applies a drag result immediately, then persists the new order. */
    fun move(from: Int, to: Int) {
        val list = _categories.value.toMutableList()
        if (from !in list.indices || to !in list.indices || from == to) return
        list.add(to, list.removeAt(from))
        _categories.value = list
        writeInFlight = true
        viewModelScope.launch {
            // The list it moved in is the one on screen — with 分类动态顺序 on that is usage-ordered.
            // Saving these ids first and then turning the setting off keeps the user's drop exactly:
            // the list falls back to the saved order rather than snapping to the old manual one.
            val turnedOff = container.categories.reorderManually(list.map { it.id })
            writeInFlight = false
            _categories.value = container.categories.observeAll().first()
            if (turnedOff) _dynamicOrderDisabled.emit(Unit)
        }
    }
}
