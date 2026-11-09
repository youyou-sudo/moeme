package com.moemo.app.data.repo

import com.moemo.app.core.buildSearchText
import com.moemo.app.core.recommendationTerms
import com.moemo.app.data.db.CategoryPreview
import com.moemo.app.data.db.MoemoDatabase
import com.moemo.app.data.db.StickerEntity
import com.moemo.app.media.FillCache
import com.moemo.app.media.ImageStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * All sticker reads and writes.
 *
 * Search is literal and local: the query is matched against the title / tags / on-device OCR text
 * (`search_text` + `ocr_text`). There is no remote index and no embedding, so a search never
 * depends on the network.
 */
/**
 * [fills] is the bounded fill cache the converter writes to, so a deleted sticker can take its
 * pre-computed GIF with it. It is null in tests that only care about rows and the library files:
 * those have no cache directory to keep, and a fill cache pointed at a throw-away directory is
 * exactly what [com.moemo.app.media.FillCache]'s own tests use instead.
 */
class StickerRepository(
    db: MoemoDatabase,
    private val images: ImageStore,
    private val fills: FillCache? = null,
) {
    private val dao = db.stickers()

    /**
     * Only for the hard delete: an optimisation row cascades away with its sticker, but the pending
     * file it pointed at is not reachable through SQL and has to be collected before the cascade.
     */
    private val optimizations = db.optimizations()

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

    /**
     * [observe] narrowed to the stickers that have been used — the 最近使用 tab. Ordered by when
     * they were last reached for rather than when they were imported, because that is the question
     * the tab answers — but by a snapshot of that order, not the live timestamps: see
     * [commitRecentOrder]. Read this flow only after the snapshot for the open that shows it.
     */
    fun observeRecentlyUsed(query: String = ""): Flow<List<StickerEntity>> {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return dao.observeRecentlyUsed()
        return dao.observeRecentlyUsedMatching(trimmed.lowercase())
    }

    /** How many stickers have ever been used; 最近使用 earns a tab only while this is non-zero. */
    fun observeUsedCount(): Flow<Int> = dao.observeUsedCount()

    fun observeCategoryCounts(): Flow<Map<String?, Int>> =
        dao.observeCategoryCounts().map { counts -> counts.associate { it.categoryId to it.count } }

    /**
     * Category id → summed `use_count` of its stickers, for 分类动态顺序. Uncategorized usage is
     * dropped: the 未分类 bucket is pinned and never takes part in the sort.
     */
    fun observeCategoryUsage(): Flow<Map<String, Long>> =
        dao.observeCategoryUses().map { rows ->
            rows.mapNotNull { row -> row.categoryId?.let { id -> id to row.uses } }.toMap()
        }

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
     * Deletes the 256px animated WebP copies earlier builds kept beside every animation, and clears
     * the keys that pointed at them.
     *
     * The grid plays the stored file itself now (see [com.moemo.app.ui.components.WebmSticker]), so
     * nothing reads a copy any more; without this the files would sit in the library forever, one
     * per animation. Cheap after the first sweep: no row carries a key and the directory is gone.
     */
    suspend fun dropAnimatedCopies() {
        val stale = dao.allWithAnimated()
        if (stale.isNotEmpty()) {
            stale.forEach { images.deleteFile(listOf(it.animatedKey)) }
            dao.clearAnimatedKey(now())
        }
        // Deleting a library's worth of files is I/O, not work for the Default pool the caller is on.
        withContext(Dispatchers.IO) {
            images.file(ImageStore.ANIMATED_DIR).deleteRecursively()
        }
    }

    /**
     * Deletes the cached 装填 conversions no row points at any more, then brings the cache under its
     * size bound.
     *
     * Run at startup because a library's worth of GIFs was written by earlier builds that never
     * reclaimed any: a sticker deleted back then left a file 6–10× the size of the sticker it came
     * from, and nothing has touched it since. The sweep reads the live ids once and lets
     * [FillCache.prune] do the rest, so it costs one query and one directory listing per launch.
     *
     * The ids come from [StickerDao.observeAll] rather than a new id-only query: the DAO is shared
     * with every other feature of the library, and one extra column of text per launch is not worth
     * a second nearly identical query in it.
     */
    suspend fun pruneFillCache() {
        val fills = fills ?: return
        val live = runCatching { dao.observeAll().first().map { it.id } }.getOrNull() ?: return
        withContext(Dispatchers.IO) { fills.prune(live) }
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

    /**
     * Freezes 最近使用's display order at the real last-use times of this moment.
     *
     * [recordUse] writes the truth on every use; the tab sorts by a snapshot of it instead, so a
     * tap cannot re-order tiles that are already on screen. Take the snapshot right before the tab
     * is shown (the view model and the floating window do) and once when the app goes to the
     * background: the next open then shows the true MRU order without ever shuffling under the
     * finger. See [com.moemo.app.data.db.StickerDao.commitRecentOrder].
     */
    suspend fun commitRecentOrder() = dao.commitRecentOrder()

    /**
     * Hard delete: rows and their files. Deleted stickers no longer block re-imports.
     *
     * The fill cache goes with them. It used to be left behind, which on a real library meant the
     * biggest file of every deleted animation — a GIF several megabytes larger than the sticker —
     * stayed in `cacheDir/fill` for good, with no row left to name it.
     *
     * Pending 图片优化 results go too. Their rows cascade with the sticker (the entity's foreign key),
     * but the files they name live in `files/optimize` and no constraint could ever point at them, so
     * they are read first and deleted with the rest. Without this a deleted sticker would leave a
     * full-size encoded copy behind that no screen can even name.
     */
    suspend fun delete(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val stickers = dao.findByIds(ids.toList())
        val pendingOptimizations = optimizations.withFilesForStickers(ids.toList())
        dao.deleteByIds(ids)
        stickers.forEach { images.deleteStickerFiles(it.storageKey, it.thumbnailKey, it.animatedKey) }
        pendingOptimizations.forEach { images.deleteFile(listOf(it.optimizedKey)) }
        fills?.deleteAll(stickers.map { it.id })
    }

    private fun now() = System.currentTimeMillis()

    companion object {
        const val INSERT_BATCH = 48

        /** Most recommended stickers offered by the floating ball's long-press popup. */
        const val RECOMMEND_LIMIT = 12
    }
}
