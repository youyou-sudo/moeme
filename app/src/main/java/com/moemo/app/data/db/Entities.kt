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
    val source: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long?,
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