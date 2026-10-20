package com.moemo.app.data.migration

import com.moemo.app.core.buildSearchText
import com.moemo.app.data.db.CategoryEntity
import com.moemo.app.data.db.StickerEntity
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class LegacyStickerJson(
    val id: String,
    val title: String? = null,
    @SerialName("original_filename") val originalFilename: String? = null,
    @SerialName("storage_key") val storageKey: String? = null,
    @SerialName("thumbnail_key") val thumbnailKey: String? = null,
    @SerialName("animated_key") val animatedKey: String? = null,
    @SerialName("mime_type") val mimeType: String? = null,
    @SerialName("file_ext") val fileExt: String? = null,
    @SerialName("file_size") val fileSize: Long? = null,
    val width: Int? = null,
    val height: Int? = null,
    @SerialName("is_animated") val isAnimated: Boolean? = null,
    @SerialName("frame_count") val frameCount: Int? = null,
    @SerialName("duration_ms") val durationMs: Long? = null,
    val sha256: String? = null,
    val tags: List<String>? = null,
    @SerialName("category_id") val categoryId: String? = null,
    @SerialName("search_text") val searchText: String? = null,
    @SerialName("is_favorite") val isFavorite: Boolean? = null,
    @SerialName("use_count") val useCount: Long? = null,
    @SerialName("last_used_at") val lastUsedAt: Long? = null,
    val status: String? = null,
    val source: String? = null,
    @SerialName("created_at") val createdAt: Long? = null,
    @SerialName("updated_at") val updatedAt: Long? = null,
    // Pre-v2 rows used camelCase names.
    @SerialName("name") val nameLegacy: String? = null,
    @SerialName("mimeType") val mimeTypeLegacy: String? = null,
    @SerialName("ext") val extLegacy: String? = null,
    @SerialName("categoryId") val categoryIdLegacy: String? = null,
    @SerialName("createdAt") val createdAtLegacy: Long? = null,
)

@Serializable
data class LegacyCategoryJson(
    val id: String,
    val name: String,
    val color: String? = null,
    val icon: String? = null,
    @SerialName("sort_order") val sortOrder: Int? = null,
    @SerialName("created_at") val createdAt: Long? = null,
    @SerialName("updated_at") val updatedAt: Long? = null,
)

object LegacyMapper {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    fun parseSticker(raw: String): LegacyStickerJson? =
        runCatching { json.decodeFromString<LegacyStickerJson>(raw) }.getOrNull()

    fun parseCategory(raw: String): LegacyCategoryJson? =
        runCatching { json.decodeFromString<LegacyCategoryJson>(raw) }.getOrNull()

    fun toSticker(
        value: LegacyStickerJson,
        knownCategoryIds: Set<String>,
        fallbackCreatedAt: Long,
    ): StickerEntity {
        val title = (value.title ?: value.nameLegacy).orEmpty().ifBlank { "未命名" }
        val mimeType = value.mimeType ?: value.mimeTypeLegacy ?: "image/png"
        val fileExt = (value.fileExt ?: value.extLegacy ?: extFromMime(mimeType)).lowercase().ifBlank { "png" }
        val tags = value.tags.orEmpty()
        val categoryId = (value.categoryId ?: value.categoryIdLegacy)?.takeIf { it in knownCategoryIds }
        return StickerEntity(
            id = value.id,
            title = title,
            originalFilename = value.originalFilename ?: title,
            storageKey = value.storageKey,
            thumbnailKey = value.thumbnailKey,
            animatedKey = value.animatedKey,
            mimeType = mimeType,
            fileExt = fileExt,
            fileSize = value.fileSize,
            width = value.width,
            height = value.height,
            isAnimated = value.isAnimated ?: (mimeType == "image/gif"),
            frameCount = value.frameCount,
            durationMs = value.durationMs,
            sha256 = value.sha256,
            tags = tags,
            categoryId = categoryId,
            searchText = value.searchText?.takeIf { it.isNotBlank() } ?: buildSearchText(title, tags),
            isFavorite = value.isFavorite ?: false,
            useCount = value.useCount ?: 0L,
            lastUsedAt = value.lastUsedAt,
            source = value.source ?: "local",
            createdAt = value.createdAt ?: value.createdAtLegacy ?: fallbackCreatedAt,
            updatedAt = value.updatedAt,
        )
    }

    fun toCategory(value: LegacyCategoryJson, fallbackSortOrder: Int): CategoryEntity = CategoryEntity(
        id = value.id,
        name = value.name,
        color = value.color,
        icon = value.icon,
        sortOrder = value.sortOrder ?: fallbackSortOrder,
        createdAt = value.createdAt ?: System.currentTimeMillis(),
        updatedAt = value.updatedAt,
    )

    private fun extFromMime(mimeType: String): String = when (mimeType.lowercase()) {
        "image/jpeg" -> "jpg"
        "image/png" -> "png"
        "image/gif" -> "gif"
        "image/webp" -> "webp"
        else -> mimeType.substringAfterLast('/', "png").ifBlank { "png" }
    }
}

// These are legacy path *strings* to recognise in the old database, not paths this app reads:
// matching "/sdcard/" is the whole point, so the lint advice to resolve it does not apply.
@Suppress("SdCardPath")
object LegacyPaths {

    private val volumePrefixes = listOf(
        "/storage/emulated/0/",
        "/storage/emulated/legacy/",
        "/sdcard/",
        "/mnt/sdcard/",
    )

    /** Turns a legacy absolute save path into a MediaStore relative path when possible. */
    fun relativeSaveDir(legacyPath: String): String? {
        val cleaned = legacyPath.trim().removePrefix("file://")
        if (cleaned.isEmpty()) return null
        val withoutVolume = volumePrefixes.fold(cleaned) { acc, prefix ->
            if (acc.startsWith(prefix)) acc.removePrefix(prefix) else acc
        }
        if (withoutVolume.startsWith("/")) return null
        return withoutVolume.trim('/').ifBlank { null }
    }
}
