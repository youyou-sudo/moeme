package com.moemo.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * Reads and writes for 图片优化's pending and applied results.
 *
 * Kept apart from [StickerDao] on purpose: the two features change independently, and the one query
 * that needs both tables ([observePending]) reads the sticker columns through a join rather than
 * copying them onto the optimisation row, so a sticker renamed later cannot leave a stale title in
 * 优化列表.
 */
@Dao
interface OptimizationDao {

    /**
     * What 优化列表 draws, joined with the sticker each result belongs to, newest first.
     *
     * Only pending rows: an applied row is history with no file left to compare against, and it is
     * read through [observeForSticker] instead.
     */
    @Query(
        """
        SELECT o.id AS id,
               o.sticker_id AS stickerId,
               s.title AS title,
               s.original_filename AS originalFilename,
               o.created_at AS createdAt,
               o.quality AS quality,
               o.optimized_key AS optimizedKey,
               o.mime_type AS mimeType,
               o.file_ext AS fileExt,
               o.original_bytes AS originalBytes,
               o.optimized_bytes AS optimizedBytes,
               o.params AS params,
               s.created_at AS stickerCreatedAt
        FROM optimizations o
        INNER JOIN stickers s ON s.id = o.sticker_id
        WHERE o.status = 'pending' AND o.optimized_key IS NOT NULL
        ORDER BY o.created_at DESC
        """,
    )
    fun observePending(): Flow<List<PendingOptimization>>

    /** Every attempt of one sticker, pending and applied, for the detail sheet's 压缩记录. */
    @Query("SELECT * FROM optimizations WHERE sticker_id = :stickerId ORDER BY created_at DESC")
    fun observeForSticker(stickerId: String): Flow<List<OptimizationEntity>>

    @Query("SELECT * FROM optimizations WHERE id = :id")
    suspend fun findById(id: String): OptimizationEntity?

    /**
     * The pending result of [stickerId], or null when it has none. There is at most one pending row
     * per sticker: a new optimisation replaces the previous one (see ImageOptimizationRepository).
     */
    @Query(
        "SELECT * FROM optimizations WHERE sticker_id = :stickerId AND status = 'pending'" +
            " ORDER BY created_at DESC LIMIT 1",
    )
    suspend fun findPending(stickerId: String): OptimizationEntity?

    /**
     * Pending files of these stickers, collected before the rows cascade away with their sticker.
     *
     * Applied rows are filtered out: they are history and their optimized_key is null anyway.
     */
    @Query(
        "SELECT * FROM optimizations WHERE sticker_id IN (:stickerIds) AND optimized_key IS NOT NULL",
    )
    suspend fun withFilesForStickers(stickerIds: List<String>): List<OptimizationEntity>

    /** Every row, for the startup sweep; a library's worth of optimisations is small. */
    @Query("SELECT * FROM optimizations")
    suspend fun all(): List<OptimizationEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(row: OptimizationEntity)

    /** Moves a row to [status] and sets (or clears) the file it names; used by save and prune. */
    @Query("UPDATE optimizations SET status = :status, optimized_key = :optimizedKey WHERE id = :id")
    suspend fun setStatus(id: String, status: String, optimizedKey: String?)

    @Query("DELETE FROM optimizations WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: Collection<String>)
}
