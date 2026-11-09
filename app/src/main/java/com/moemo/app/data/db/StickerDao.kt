package com.moemo.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface StickerDao {

    @Query("SELECT * FROM stickers ORDER BY created_at DESC")
    fun observeAll(): Flow<List<StickerEntity>>

    @Query(
        "SELECT * FROM stickers WHERE search_text LIKE '%' || :query || '%'" +
            " OR LOWER(ocr_text) LIKE '%' || :query || '%' ORDER BY created_at DESC",
    )
    fun observeMatching(query: String): Flow<List<StickerEntity>>

    @Query(
        "SELECT * FROM stickers WHERE search_text LIKE '%' || :term || '%'" +
            " OR LOWER(ocr_text) LIKE '%' || :term || '%'" +
            " ORDER BY is_favorite DESC, use_count DESC, created_at DESC LIMIT :limit",
    )
    fun observeRecommend(term: String, limit: Int): Flow<List<StickerEntity>>

    @Query("SELECT * FROM stickers WHERE category_id = :categoryId ORDER BY created_at DESC")
    fun observeInCategory(categoryId: String): Flow<List<StickerEntity>>

    @Query("SELECT * FROM stickers WHERE category_id IS NULL ORDER BY created_at DESC")
    fun observeUncategorized(): Flow<List<StickerEntity>>

    /** [observeMatching] narrowed to one category: searching inside the tab that is selected. */
    @Query(
        "SELECT * FROM stickers WHERE category_id = :categoryId" +
            " AND (search_text LIKE '%' || :query || '%'" +
            " OR LOWER(ocr_text) LIKE '%' || :query || '%') ORDER BY created_at DESC",
    )
    fun observeMatchingInCategory(categoryId: String, query: String): Flow<List<StickerEntity>>

    /** [observeMatching] narrowed to the uncategorized bucket. */
    @Query(
        "SELECT * FROM stickers WHERE category_id IS NULL" +
            " AND (search_text LIKE '%' || :query || '%'" +
            " OR LOWER(ocr_text) LIKE '%' || :query || '%') ORDER BY created_at DESC",
    )
    fun observeMatchingUncategorized(query: String): Flow<List<StickerEntity>>

    /**
     * The stickers the user has reached for — 最近使用. A sticker joins this list the first time it
     * is 装填 or 下载 ([recordUse]), and every later use moves it back to the front of the order the
     * tab will have the *next* time it is opened.
     *
     * The tab sorts by `recent_order_at`, a snapshot of `last_used_at` taken by [commitRecentOrder]
     * when the tab is opened — not by the live timestamp. Ordering by the live one made every tap
     * re-order the grid under the finger (the tile moves to the front, every tile between shifts one
     * slot, and the grid animates all of them). A use recorded while the tab is on screen therefore
     * leaves its place alone; the next open picks it up. `last_used_at` itself is still written on
     * every use, so the detail sheet keeps showing the real time of the last use.
     *
     * `COALESCE` sorts a sticker whose first use happened while the tab was open to the end, where
     * it disturbs nothing, until the next snapshot. The tie-break is the import order: a batch is
     * recorded with one timestamp for all of its stickers, and ordering those by when they arrived
     * is the only stable answer.
     */
    @Query(
        "SELECT * FROM stickers WHERE last_used_at IS NOT NULL" +
            " ORDER BY COALESCE(recent_order_at, 0) DESC, created_at DESC, rowid DESC",
    )
    fun observeRecentlyUsed(): Flow<List<StickerEntity>>

    /** [observeRecentlyUsed] narrowed by a search term, the same fields [observeMatching] searches. */
    @Query(
        "SELECT * FROM stickers WHERE last_used_at IS NOT NULL" +
            " AND (search_text LIKE '%' || :query || '%'" +
            " OR LOWER(ocr_text) LIKE '%' || :query || '%')" +
            " ORDER BY COALESCE(recent_order_at, 0) DESC, created_at DESC, rowid DESC",
    )
    fun observeRecentlyUsedMatching(query: String): Flow<List<StickerEntity>>

    /**
     * Freezes 最近使用's display order at the current point in time.
     *
     * The tab is ordered by `recent_order_at`, a copy of `last_used_at` taken here rather than on
     * every use, so [recordUse] cannot move a tile that is already on screen. Call it right before
     * the tab is shown, and once when the app goes to the background: the next open then shows the
     * real MRU order — which is what "recent" means — without ever re-ordering under the finger.
     * Only rows whose timestamp actually changed are touched, so committing on every open is cheap.
     */
    @Query(
        "UPDATE stickers SET recent_order_at = last_used_at" +
            " WHERE last_used_at IS NOT NULL" +
            " AND (recent_order_at IS NULL OR recent_order_at != last_used_at)",
    )
    suspend fun commitRecentOrder()

    /**
     * How many stickers have ever been used — the 最近使用 tab exists only while this is above
     * zero. Unlike 未分类, an empty recent bucket is not something the user can add to, so the tab
     * would be a door that never opens.
     */
    @Query("SELECT COUNT(*) FROM stickers WHERE last_used_at IS NOT NULL")
    fun observeUsedCount(): Flow<Int>

    @Query("SELECT category_id AS categoryId, COUNT(*) AS count FROM stickers GROUP BY category_id")
    fun observeCategoryCounts(): Flow<List<CategoryCount>>

    /**
     * The sum of `use_count` per category — a category's usage frequency, which 分类动态顺序 sorts
     * by. `SUM` of an empty set would be 0, but a category with no stickers has no row at all, so
     * the caller treats a missing id as zero.
     */
    @Query("SELECT category_id AS categoryId, SUM(use_count) AS uses FROM stickers GROUP BY category_id")
    fun observeCategoryUses(): Flow<List<CategoryUse>>

    /**
     * One row per category: the sticker whose tile shows first in it. The grid orders by
     * `created_at DESC`, so that is the newest row, with insertion order breaking same-millisecond
     * ties (an import stamps its files `baseTime + index`, so ties are rare but possible).
     *
     * SVG rows are skipped: nothing in the app can decode them, so a category holding only vectors
     * falls back to the plain folder icon instead of an avatar that would never draw.
     */
    @Query(
        """
        SELECT s.id AS stickerId, s.category_id AS categoryId,
               s.thumbnail_key AS thumbnailKey, s.storage_key AS storageKey,
               s.is_animated AS isAnimated, s.mime_type AS mimeType
        FROM stickers s
        WHERE s.category_id IS NOT NULL
          AND s.storage_key IS NOT NULL
          AND s.mime_type != 'image/svg+xml'
          AND s.rowid = (
              SELECT p.rowid FROM stickers p
              WHERE p.category_id = s.category_id
                AND p.storage_key IS NOT NULL
                AND p.mime_type != 'image/svg+xml'
              ORDER BY p.created_at DESC, p.rowid DESC
              LIMIT 1
          )
        """,
    )
    fun observeCategoryPreviews(): Flow<List<CategoryPreview>>

    @Query("SELECT sha256 FROM stickers WHERE sha256 IS NOT NULL")
    suspend fun allHashes(): List<String>

    @Query("SELECT * FROM stickers WHERE id = :id")
    suspend fun findById(id: String): StickerEntity?

    /** Same row as [findById], but observed: the detail sheet stays correct while the row is edited. */
    @Query("SELECT * FROM stickers WHERE id = :id")
    fun observeById(id: String): Flow<StickerEntity?>

    @Query("SELECT * FROM stickers WHERE id IN (:ids)")
    suspend fun findByIds(ids: List<String>): List<StickerEntity>

    @Query("SELECT * FROM stickers WHERE sha256 IS NULL OR width IS NULL ORDER BY created_at DESC")
    suspend fun findMissingMetadata(): List<StickerEntity>

    @Query(
        "SELECT * FROM stickers WHERE thumbnail_key IS NULL AND storage_key IS NOT NULL" +
            " AND mime_type != 'image/svg+xml' ORDER BY created_at DESC",
    )
    suspend fun findMissingThumbnails(): List<StickerEntity>

    @Query(
        "SELECT * FROM stickers WHERE ocr_text IS NULL AND storage_key IS NOT NULL" +
            " AND mime_type != 'image/svg+xml' ORDER BY created_at DESC LIMIT :limit",
    )
    suspend fun findMissingOcr(limit: Int): List<StickerEntity>

    @Query(
        "SELECT COUNT(*) FROM stickers WHERE ocr_text IS NULL AND storage_key IS NOT NULL" +
            " AND mime_type != 'image/svg+xml'",
    )
    suspend fun countMissingOcr(): Int

    /** Rows that still point at a 256px animated copy an earlier build wrote. */
    @Query("SELECT * FROM stickers WHERE animated_key IS NOT NULL")
    suspend fun allWithAnimated(): List<StickerEntity>

    @Query("UPDATE stickers SET animated_key = NULL, updated_at = :now WHERE animated_key IS NOT NULL")
    suspend fun clearAnimatedKey(now: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(stickers: List<StickerEntity>)

    @Update
    suspend fun update(sticker: StickerEntity)

    @Query("UPDATE stickers SET category_id = :categoryId, updated_at = :now WHERE id IN (:ids)")
    suspend fun setCategory(ids: Collection<String>, categoryId: String?, now: Long)

    @Query("UPDATE stickers SET thumbnail_key = :thumbnailKey, updated_at = :now WHERE id = :id")
    suspend fun setThumbnail(id: String, thumbnailKey: String, now: Long)

    @Query("UPDATE stickers SET ocr_text = :text, updated_at = :now WHERE id = :id")
    suspend fun setOcrText(id: String, text: String, now: Long)

    @Query("UPDATE stickers SET is_favorite = :favorite, updated_at = :now WHERE id = :id")
    suspend fun setFavorite(id: String, favorite: Boolean, now: Long)

    @Query("UPDATE stickers SET use_count = use_count + 1, last_used_at = :now WHERE id IN (:ids)")
    suspend fun recordUse(ids: Collection<String>, now: Long)

    @Query("DELETE FROM stickers WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: Collection<String>)
}

// I have nothing but my burger and I want nothing more