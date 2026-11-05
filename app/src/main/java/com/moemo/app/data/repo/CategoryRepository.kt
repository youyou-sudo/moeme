package com.moemo.app.data.repo

import androidx.room.withTransaction
import com.moemo.app.data.db.CategoryEntity
import com.moemo.app.data.db.MoemoDatabase
import kotlinx.coroutines.flow.Flow
import java.util.UUID

class CategoryRepository(db: MoemoDatabase) {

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

    /** Stickers of a deleted category become uncategorised through the FK's SET NULL. */
    suspend fun delete(id: String) = dao.deleteById(id)
}
