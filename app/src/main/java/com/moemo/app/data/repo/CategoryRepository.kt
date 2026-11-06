package com.moemo.app.data.repo

import androidx.room.withTransaction
import com.moemo.app.data.db.CategoryEntity
import com.moemo.app.data.db.MoemoDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import java.util.UUID

class CategoryRepository(db: MoemoDatabase, private val settings: SettingsRepository) {

    private val database = db

    private val dao = db.categories()

    fun observeAll(): Flow<List<CategoryEntity>> = dao.observeAll()

    fun observeById(id: String): Flow<CategoryEntity?> = dao.observeById(id)

    suspend fun findByName(name: String): String? = dao.findByName(name.trim())?.id

    /** Returns the new category's id, or null when the name is blank or already taken. */
    suspend fun add(name: String): String? {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || dao.findByName(trimmed) != null) return null
        val id = UUID.randomUUID().toString()
        val maxOrder = dao.all().maxOfOrNull { it.sortOrder } ?: -1
        dao.insert(
            CategoryEntity(
                id = id,
                name = trimmed,
                color = null,
                icon = null,
                sortOrder = maxOrder + 1,
                createdAt = System.currentTimeMillis(),
                updatedAt = null,
            ),
        )
        return id
    }

    suspend fun rename(id: String, name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return false
        val existing = dao.findByName(trimmed)
        if (existing != null && existing.id != id) return false
        dao.rename(id, trimmed, System.currentTimeMillis())
        return true
    }

    /**
     * Writes [ids] as the whole order, in one transaction.
     *
     * One transaction rather than N independent updates because a drag writes once per swap: two
     * overlapping writes would interleave their per-id updates and leave the table in an order no
     * finger ever asked for. Room serialises transactions, so the last completed order wins.
     */
    suspend fun reorder(ids: List<String>) {
        val now = System.currentTimeMillis()
        database.withTransaction {
            ids.forEachIndexed { index, id -> dao.setSortOrder(id, index, now) }
        }
    }

    /**
     * A reorder the user performed by hand: persists [ids] as the whole order and, if 分类动态顺序
     * was on, turns it off. Returns whether it was on, so the caller can show the
     * 「已关闭分类动态顺序」 notice (the UI owns the words and the jump to 设置).
     *
     * The ids are the order that was on screen. When dynamic order was on that screen order came
     * from usage, so persisting it first is what keeps the row under the finger where the user
     * dropped it: the setting then flips to off and the list falls back to this saved order instead
     * of jumping back to the old manual one.
     */
    suspend fun reorderManually(ids: List<String>): Boolean {
        val wasDynamic = settings.categoryDynamicOrder.first()
        reorder(ids)
        if (wasDynamic) settings.setCategoryDynamicOrder(false)
        return wasDynamic
    }

    /** Stickers of a deleted category become uncategorised through the FK's SET NULL. */
    suspend fun delete(id: String) = dao.deleteById(id)
}

// I have nothing but my burger and I want nothing more
