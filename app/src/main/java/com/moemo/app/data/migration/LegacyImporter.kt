package com.moemo.app.data.migration

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import com.moemo.app.data.db.MoemoDatabase
import com.moemo.app.data.repo.OverlaySettings
import com.moemo.app.data.repo.SettingsRepository
import com.moemo.app.data.repo.WindowBounds
import com.moemo.app.media.ImageStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File

data class ImportReport(
    val stickers: Int = 0,
    val categories: Int = 0,
    val skippedDeleted: Int = 0,
    val error: String? = null,
)

/**
 * One-shot import of the previous implementation's data.
 *
 * The old app stored every row as a JSON document inside a TanStack DB table in `moemoSQLite.db`.
 * Sticker ids are preserved so the existing `files/stickers/...` layout keeps working.
 */
class LegacyImporter(
    private val context: Context,
    private val database: MoemoDatabase,
    private val settings: SettingsRepository,
    private val images: ImageStore,
) {

    suspend fun runIfNeeded(): ImportReport? = withContext(Dispatchers.IO) {
        if (settings.legacyMigrated.first()) return@withContext null

        val dbFile = context.getDatabasePath(LEGACY_DB_NAME)
        if (!dbFile.exists()) {
            settings.setLegacyMigrated()
            return@withContext null
        }

        val report = runCatching { importFrom(dbFile) }
            .getOrElse { error -> ImportReport(error = error.message ?: error::class.java.simpleName) }

        if (report.error == null) {
            migratePreferences()
            archiveLegacyDatabase(dbFile)
            settings.setLegacyMigrated()
        }
        Log.i(TAG, "legacy import finished: $report")
        report
    }

    private suspend fun importFrom(dbFile: File): ImportReport {
        var stickers = 0
        var categories = 0
        var skippedDeleted = 0

        val source = SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READWRITE)
        source.use { db ->
            val categoryTable = db.collectionTable(CATEGORIES_COLLECTION)
            val stickerTable = db.collectionTable(STICKERS_COLLECTION) ?: return ImportReport()

            val parsedCategories = categoryTable
                ?.let { db.readValues(it) }
                ?.mapNotNull { LegacyMapper.parseCategory(it) }
                .orEmpty()

            parsedCategories.forEachIndexed { index, raw ->
                database.categories().insert(LegacyMapper.toCategory(raw, fallbackSortOrder = index))
            }
            categories = parsedCategories.size

            val knownCategoryIds = parsedCategories.map { it.id }.toSet()
            val now = System.currentTimeMillis()
            val converted = mutableListOf<com.moemo.app.data.db.StickerEntity>()
            val orphanedFiles = mutableListOf<String?>()

            db.readValues(stickerTable).forEach { raw ->
                val parsed = LegacyMapper.parseSticker(raw) ?: return@forEach
                if (parsed.status == DELETED_STATUS) {
                    skippedDeleted++
                    orphanedFiles += parsed.storageKey
                    orphanedFiles += parsed.thumbnailKey
                    orphanedFiles += parsed.animatedKey
                    return@forEach
                }
                converted += LegacyMapper.toSticker(parsed, knownCategoryIds, fallbackCreatedAt = now)
            }

            converted.chunked(200).forEach { database.stickers().insertAll(it) }
            stickers = converted.size
            images.deleteFile(orphanedFiles)
        }

        return ImportReport(stickers = stickers, categories = categories, skippedDeleted = skippedDeleted)
    }

    private suspend fun migratePreferences() {
        runCatching {
            val capacitor = context.getSharedPreferences(CAPACITOR_STORAGE, Context.MODE_PRIVATE)
            capacitor.getString(SAVE_DIR_KEY, null)?.let { legacyPath ->
                LegacyPaths.relativeSaveDir(legacyPath)?.let { settings.setSaveDir(it) }
            }

            val defaults = OverlaySettings()
            val overlay = context.getSharedPreferences(OVERLAY_CONFIG, Context.MODE_PRIVATE)
            if (overlay.contains(OVERLAY_KEY_ENABLED)) {
                settings.setOverlayEnabled(overlay.getBoolean(OVERLAY_KEY_ENABLED, defaults.enabled))
            }
            settings.setHideBallOnWindowOpen(
                overlay.getBoolean(OVERLAY_KEY_HIDE_BALL, defaults.hideBallOnWindowOpen),
            )
            val legacyBallSize = OverlaySettings.clampBallSize(
                overlay.getInt(OVERLAY_KEY_BALL_SIZE, OverlaySettings.DEFAULT_BALL_SIZE_DP),
            )
            settings.setBallSizeDp(legacyBallSize)
            // 旧应用存的圆角是 dp，只有配上它当时的球大小才知道那有多圆，所以现场折成比例。
            settings.setBallCornerPercent(
                OverlaySettings.cornerPercentOf(
                    cornerDp = overlay.getInt(OVERLAY_KEY_BALL_CORNER, 0),
                    ballSizeDp = legacyBallSize,
                ),
            )
            overlay.getString(OVERLAY_KEY_BALL_IMAGE, null)?.let { path ->
                if (File(path).exists()) settings.setBallImagePath(path)
            }

            val size = context.getSharedPreferences(OVERLAY_SIZE, Context.MODE_PRIVATE)
            val width = size.getInt(OVERLAY_KEY_WINDOW_W, 0)
            val height = size.getInt(OVERLAY_KEY_WINDOW_H, 0)
            if (width > 0 && height > 0) {
                settings.setWindowBounds(WindowBounds(x = 0, y = 0, width = width, height = height))
            }
        }.onFailure { Log.w(TAG, "preference migration failed", it) }
    }

    private fun archiveLegacyDatabase(dbFile: File) {
        runCatching {
            dbFile.renameTo(File(dbFile.parentFile, "$LEGACY_DB_NAME.migrated"))
            File(dbFile.parentFile, "$LEGACY_DB_NAME-wal").takeIf { it.exists() }?.delete()
            File(dbFile.parentFile, "$LEGACY_DB_NAME-shm").takeIf { it.exists() }?.delete()
        }.onFailure { Log.w(TAG, "archiving legacy db failed", it) }
    }

    private fun SQLiteDatabase.collectionTable(collectionId: String): String? =
        rawQuery(
            "SELECT table_name FROM collection_registry WHERE collection_id = ?",
            arrayOf(collectionId),
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }

    private fun SQLiteDatabase.readValues(table: String): List<String> {
        val values = mutableListOf<String>()
        rawQuery("SELECT value FROM \"$table\"", null).use { cursor ->
            while (cursor.moveToNext()) {
                cursor.getString(0)?.let(values::add)
            }
        }
        return values
    }

    companion object {
        private const val TAG = "LegacyImporter"
        private const val LEGACY_DB_NAME = "moemoSQLite.db"
        private const val STICKERS_COLLECTION = "stickers"
        private const val CATEGORIES_COLLECTION = "categories"
        private const val DELETED_STATUS = "deleted"

        private const val CAPACITOR_STORAGE = "CapacitorStorage"
        private const val SAVE_DIR_KEY = "moemo.saveDir"

        private const val OVERLAY_CONFIG = "moemo_overlay_config"
        private const val OVERLAY_KEY_ENABLED = "enabled"
        private const val OVERLAY_KEY_HIDE_BALL = "hide_ball_on_window_open"
        private const val OVERLAY_KEY_BALL_SIZE = "ball_size_dp"
        private const val OVERLAY_KEY_BALL_CORNER = "ball_corner_radius_dp"
        private const val OVERLAY_KEY_BALL_IMAGE = "ball_image_path"

        private const val OVERLAY_SIZE = "moemo_overlay_size_v3"
        private const val OVERLAY_KEY_WINDOW_W = "window_w"
        private const val OVERLAY_KEY_WINDOW_H = "window_h"
    }
}
