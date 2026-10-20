package com.moemo.app.data.repo

import com.moemo.app.core.buildSearchText
import com.moemo.app.core.recommendationTerms
import com.moemo.app.data.db.CategoryPreview
import com.moemo.app.data.db.MoemoDatabase
import com.moemo.app.data.db.StickerEntity
import com.moemo.app.media.ImageStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * All sticker reads and writes.
 *
 * Search is literal and local: the query is matched against the title / tags / on-device OCR text
 * (`search_text` + `ocr_text`). There is no remote index and no embedding, so a search never
 * depends on the network.
 */
class StickerRepository(
    db: MoemoDatabase,
    private val images: ImageStore,
) {
    private val dao = db.stickers()

    fun observe(query: String): Flow<List<StickerEntity>> {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return dao.observeAll()
        return dao.observeMatching(trimmed.lowercase())
    }

    /** [observe] narrowed to one category, so a search run inside a category stays inside it. */
    fun observeInCategory(categoryId: String, query: String = ""): Flow<List<StickerEntity>> {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return dao.observeInCategory(categoryId)
        return dao.observeMatchingInCategory(categoryId, trimmed.lowercase())
    }

    /** [observe] narrowed to the stickers that belong to no category. */
    fun observeUncategorized(query: String = ""): Flow<List<StickerEntity>> {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return dao.observeUncategorized()
        return dao.observeMatchingUncategorized(trimmed.lowercase())
    }

    fun observeCategoryCounts(): Flow<Map<String?, Int>> =
        dao.observeCategoryCounts().map { counts -> counts.associate { it.categoryId to it.count } }

    /**
     * The sticker standing in for each category in the category list, keyed by category id. A
     * category with no renderable image is simply absent, and the UI falls back to its default icon.
     */
    fun observeCategoryPreviews(): Flow<Map<String, CategoryPreview>> =
        dao.observeCategoryPreviews().map { rows -> rows.associateBy { it.categoryId } }

    suspend fun find(id: String): StickerEntity? = dao.findById(id)

    /** Live single sticker, for the detail sheet. Emits null once the sticker is deleted. */
    fun observeById(id: String): Flow<StickerEntity?> = dao.observeById(id)

    suspend fun findAll(ids: Collection<String>): List<StickerEntity> = dao.findByIds(ids.toList())

    suspend fun findMissingMetadata(): List<StickerEntity> = dao.findMissingMetadata()

    suspend fun findMissingThumbnails(): List<StickerEntity> = dao.findMissingThumbnails()

    suspend fun findNeedingTranscode(limit: Int): List<StickerEntity> = dao.findNeedingTranscode(limit)

    suspend fun findMissingOcr(limit: Int): List<StickerEntity> = dao.findMissingOcr(limit)

    /** How many stickers still need OCR, for the progress indicator. */
    suspend fun countMissingOcr(): Int = dao.countMissingOcr()

    /**
     * Stickers worth offering for the text the user is typing. Each term from [recommendationTerms]
     * is looked up in order (most specific first) and the hits are merged, keeping the first-seen
     * order and dropping duplicates, then trimmed to [limit]. Live, so the bubble fills in if the
     * library changes while it is open.
     */
    fun observeRecommendations(input: String, limit: Int = RECOMMEND_LIMIT): Flow<List<StickerEntity>> {
        val trimmed = input.trim()
        val terms = recommendationTerms(trimmed)
        if (terms.isEmpty()) return flowOf(emptyList())
        return combine(terms.map { dao.observeRecommend(it, limit) }) { lists ->
            val picked = LinkedHashMap<String, StickerEntity>()
            for (list in lists) {
                for (sticker in list) {
                    if (picked.size >= limit) break
                    picked.putIfAbsent(sticker.id, sticker)
                }
            }
            picked.values.toList()
        }
    }

    /**
     * Drops every generated animated copy, files and keys, so the transcoder rebuilds them. Used
     * when the encoder's output changes and the copies on disk can only be regenerated, not patched.
     */
    suspend fun invalidateTranscoded() {
        val stale = dao.allWithAnimated()
        if (stale.isEmpty()) return
        stale.forEach { images.deleteFile(listOf(it.animatedKey)) }
        dao.clearAnimatedKey(now())
    }

    suspend fun existingHashes(): Set<String> = dao.allHashes().toHashSet()

    suspend fun addAll(stickers: List<StickerEntity>) {
        stickers.chunked(INSERT_BATCH).forEach { dao.insertAll(it) }
    }

    suspend fun save(sticker: StickerEntity) {
        dao.update(sticker)
    }

    suspend fun setThumbnail(id: String, thumbnailKey: String) = dao.setThumbnail(id, thumbnailKey, now())

    suspend fun setOcrText(id: String, text: String) = dao.setOcrText(id, text, now())

    suspend fun setCategory(ids: Collection<String>, categoryId: String?) {
        if (ids.isEmpty()) return
        dao.setCategory(ids, categoryId, now())
    }

    suspend fun addTags(ids: Collection<String>, newTags: List<String>) {
        val cleaned = newTags.map { it.trim() }.filter { it.isNotEmpty() }
        if (ids.isEmpty() || cleaned.isEmpty()) return
        val now = now()
        ids.forEach { id ->
            val sticker = dao.findById(id) ?: return@forEach
            val merged = (sticker.tags + cleaned).distinct()
            if (merged.size == sticker.tags.size) return@forEach
            dao.update(
                sticker.copy(
                    tags = merged,
                    searchText = buildSearchText(sticker.title, merged),
                    updatedAt = now,
                ),
            )
        }
    }

    suspend fun setFavorite(id: String, favorite: Boolean) = dao.setFavorite(id, favorite, now())

    suspend fun recordUse(ids: Collection<String>) {
        if (ids.isEmpty()) return
        dao.recordUse(ids, now())
    }

    /** Hard delete: rows and their files. Deleted stickers no longer block re-imports. */
    suspend fun delete(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val stickers = dao.findByIds(ids.toList())
        dao.deleteByIds(ids)
        stickers.forEach { images.deleteStickerFiles(it.storageKey, it.thumbnailKey, it.animatedKey) }
    }

    private fun now() = System.currentTimeMillis()

    companion object {
        const val INSERT_BATCH = 48

        /** Most recommended stickers offered by the floating ball's long-press popup. */
        const val RECOMMEND_LIMIT = 12
    }
}
