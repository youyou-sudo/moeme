package com.moemo.app.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
import kotlinx.serialization.json.Json

@Entity(
    tableName = "categories",
    indices = [Index("sort_order")],
)
data class CategoryEntity(
    @PrimaryKey val id: String,
    val name: String,
    val color: String?,
    val icon: String?,
    @ColumnInfo(name = "sort_order") val sortOrder: Int,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long?,
)

@Entity(
    tableName = "stickers",
    indices = [
        Index("sha256"),
        Index("category_id"),
        Index("created_at"),
    ],
    foreignKeys = [
        ForeignKey(
            entity = CategoryEntity::class,
            parentColumns = ["id"],
            childColumns = ["category_id"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
)
data class StickerEntity(
    @PrimaryKey val id: String,
    val title: String,
    @ColumnInfo(name = "original_filename") val originalFilename: String,
    @ColumnInfo(name = "storage_key") val storageKey: String?,
    @ColumnInfo(name = "thumbnail_key") val thumbnailKey: String?,
    @ColumnInfo(name = "animated_key") val animatedKey: String?,
    @ColumnInfo(name = "mime_type") val mimeType: String,
    @ColumnInfo(name = "file_ext") val fileExt: String,
    @ColumnInfo(name = "file_size") val fileSize: Long?,
    val width: Int?,
    val height: Int?,
    @ColumnInfo(name = "is_animated") val isAnimated: Boolean,
    @ColumnInfo(name = "frame_count") val frameCount: Int?,
    @ColumnInfo(name = "duration_ms") val durationMs: Long?,
    val sha256: String?,
    val tags: List<String>,
    @ColumnInfo(name = "category_id") val categoryId: String?,
    @ColumnInfo(name = "search_text") val searchText: String,
    /** Text recognised in the image by the on-device OCR pass. Null until it has been processed. */
    @ColumnInfo(name = "ocr_text") val ocrText: String? = null,
    @ColumnInfo(name = "is_favorite") val isFavorite: Boolean,
    @ColumnInfo(name = "use_count") val useCount: Long,
    @ColumnInfo(name = "last_used_at") val lastUsedAt: Long?,

    /**
     * 最近使用's display sort key: a snapshot of [lastUsedAt] taken when that tab is opened.
     *
     * `last_used_at` is the truth and keeps being written on every use, but sorting the tab by it
     * made the grid re-order on every tap — the tile under the finger moves to the front and every
     * tile in between shifts one slot, which the grid animates. This column is what the tab sorts
     * by instead, so a use recorded while the tab is on screen leaves the order alone until the tab
     * is opened again (see [com.moemo.app.data.db.StickerDao.commitRecentOrder]). Null until the
     * sticker has been part of a snapshot; the tab sorts those last.
     */
    @ColumnInfo(name = "recent_order_at") val recentOrderAt: Long? = null,
    val source: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long?,
)

/**
 * One 图片优化 attempt of a sticker, and what became of it.
 *
 * A pending row names a file in `files/optimize`; an applied row is history that 优化列表's 压缩记录
 * keeps and names no file at all, because its bytes replaced the sticker's own original. The original
 * size stays on every row even after that file is gone: it is the only thing that can still say
 * "原 4.2 MB ⇒ 1.1 MB" once the comparison is over.
 *
 * The foreign key cascades, so deleting a sticker cannot leave an optimisation row pointing at
 * nothing. Its pending *file* is not covered by SQL, which is why StickerRepository.delete removes
 * those files itself.
 */
@Entity(
    tableName = "optimizations",
    indices = [Index("sticker_id"), Index("created_at")],
    foreignKeys = [
        ForeignKey(
            entity = StickerEntity::class,
            parentColumns = ["id"],
            childColumns = ["sticker_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class OptimizationEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "sticker_id") val stickerId: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    /** [com.moemo.app.media.OptimizationQuality.name]: HIGH/MEDIUM/LOW, so history outlives a rename. */
    val quality: String,
    /** [STATUS_PENDING] or [STATUS_APPLIED]; never a third value. */
    val status: String,
    @ColumnInfo(name = "optimized_key") val optimizedKey: String?,
    @ColumnInfo(name = "mime_type") val mimeType: String,
    @ColumnInfo(name = "file_ext") val fileExt: String,
    @ColumnInfo(name = "original_bytes") val originalBytes: Long,
    @ColumnInfo(name = "optimized_bytes") val optimizedBytes: Long,
    /** Human-readable record of the compression, shown verbatim in 压缩记录. */
    val params: String,
) {
    companion object {
        /** Waiting for the user to save or discard; [optimizedKey] points into files/optimize. */
        const val STATUS_PENDING = "pending"

        /** Saved: the optimised bytes are the sticker's original now, and this row is history. */
        const val STATUS_APPLIED = "applied"
    }
}

/**
 * Row 优化列表 draws: an optimisation plus the sticker facts it shows beside the picture.
 *
 * Projected in SQL rather than assembled in Kotlin so one observation of the table keeps every row
 * in step with its sticker; the title and filename are the sticker's, the sizes are the optimisation's.
 */
data class PendingOptimization(
    val id: String,
    val stickerId: String,
    val title: String,
    val originalFilename: String,
    val createdAt: Long,
    val quality: String,
    val optimizedKey: String,
    val mimeType: String,
    val fileExt: String,
    val originalBytes: Long,
    val optimizedBytes: Long,
    val params: String,
    val stickerCreatedAt: Long,
)

data class CategoryCount(
    val categoryId: String?,
    val count: Int,
)

/**
 * How often one category has been used: the sum of its stickers' `use_count`.
 *
 * This is the number 分类动态顺序 sorts by. It lives beside [CategoryCount] rather than being
 * derived in the UI because it is a grouped aggregate of `stickers`, exactly as the count is.
 */
data class CategoryUse(
    val categoryId: String?,
    val uses: Long,
)

/**
 * The sticker a category is represented by in the category list: its newest one, which is also the
 * first tile the category's own grid shows. Only the fields needed to pick and draw that avatar.
 *
 * The avatar moves when the sticker it is drawn from is an animation, so it carries the same facts a
 * grid tile uses to play one: whether it is animated and which container the original is in, which
 * decides whether the image loader can play it by itself or the mark has to decode a WebM.
 */
data class CategoryPreview(
    val stickerId: String,
    val categoryId: String,
    val thumbnailKey: String?,
    val storageKey: String?,
    val isAnimated: Boolean,
    val mimeType: String?,
)

class Converters {
    @TypeConverter
    fun tagsToJson(tags: List<String>): String = json.encodeToString(tags)

    @TypeConverter
    fun jsonToTags(raw: String): List<String> =
        runCatching { json.decodeFromString<List<String>>(raw) }.getOrDefault(emptyList())

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
    }
}