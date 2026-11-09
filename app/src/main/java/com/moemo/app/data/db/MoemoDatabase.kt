package com.moemo.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [StickerEntity::class, CategoryEntity::class, OptimizationEntity::class],
    version = 8,
    exportSchema = false,
)
@TypeConverters(Converters::class)
abstract class MoemoDatabase : RoomDatabase() {

    abstract fun stickers(): StickerDao

    abstract fun categories(): CategoryDao

    abstract fun optimizations(): OptimizationDao

    companion object {
        const val NAME = "moemo.db"

        /** Adds the OCR text column; existing rows keep a null value until the background pass fills them. */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE stickers ADD COLUMN ocr_text TEXT")
            }
        }

        /** Adds the embedding columns; existing rows keep a null embedding until re-embedded. */
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE stickers ADD COLUMN embedding BLOB")
                db.execSQL("ALTER TABLE stickers ADD COLUMN embed_model TEXT")
                db.execSQL("ALTER TABLE stickers ADD COLUMN embed_source TEXT")
            }
        }

        /** Adds the cloud-sync marker ("have we uploaded this image to the server yet"). */
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE stickers ADD COLUMN cloud_synced_at INTEGER")
                db.execSQL("UPDATE stickers SET embedding = NULL, embed_model = NULL, embed_source = NULL")
            }
        }

        /**
         * Drops the per-sticker vector columns.
         *
         * The server no longer builds any search index: it only backs up originals and metadata,
         * and search runs on-device over the title/tags/OCR text. `cloud_synced_at` stays in this
         * version; [MIGRATION_5_6] removes it.
         *
         * SQLite cannot drop columns on the API levels this app supports (`ALTER TABLE … DROP
         * COLUMN` needs 3.35+), so the table is rebuilt: create the new shape, copy every row over
         * dropping the three vector columns, then swap the names and recreate the indexes.
         */
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `stickers_new` (
                        `id` TEXT NOT NULL, `title` TEXT NOT NULL, `original_filename` TEXT NOT NULL,
                        `storage_key` TEXT, `thumbnail_key` TEXT, `animated_key` TEXT,
                        `mime_type` TEXT NOT NULL, `file_ext` TEXT NOT NULL, `file_size` INTEGER,
                        `width` INTEGER, `height` INTEGER, `is_animated` INTEGER NOT NULL,
                        `frame_count` INTEGER, `duration_ms` INTEGER, `sha256` TEXT,
                        `tags` TEXT NOT NULL, `category_id` TEXT, `search_text` TEXT NOT NULL,
                        `ocr_text` TEXT, `cloud_synced_at` INTEGER, `is_favorite` INTEGER NOT NULL,
                        `use_count` INTEGER NOT NULL, `last_used_at` INTEGER, `source` TEXT NOT NULL,
                        `created_at` INTEGER NOT NULL, `updated_at` INTEGER,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`category_id`) REFERENCES `categories`(`id`)
                            ON UPDATE NO ACTION ON DELETE SET NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    INSERT INTO `stickers_new` (
                        `id`, `title`, `original_filename`, `storage_key`, `thumbnail_key`,
                        `animated_key`, `mime_type`, `file_ext`, `file_size`, `width`, `height`,
                        `is_animated`, `frame_count`, `duration_ms`, `sha256`, `tags`, `category_id`,
                        `search_text`, `ocr_text`, `cloud_synced_at`, `is_favorite`, `use_count`,
                        `last_used_at`, `source`, `created_at`, `updated_at`
                    )
                    SELECT
                        `id`, `title`, `original_filename`, `storage_key`, `thumbnail_key`,
                        `animated_key`, `mime_type`, `file_ext`, `file_size`, `width`, `height`,
                        `is_animated`, `frame_count`, `duration_ms`, `sha256`, `tags`, `category_id`,
                        `search_text`, `ocr_text`, `cloud_synced_at`, `is_favorite`, `use_count`,
                        `last_used_at`, `source`, `created_at`, `updated_at`
                    FROM `stickers`
                    """.trimIndent(),
                )
                db.execSQL("DROP TABLE `stickers`")
                db.execSQL("ALTER TABLE `stickers_new` RENAME TO `stickers`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_stickers_sha256` ON `stickers` (`sha256`)")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_stickers_category_id`" +
                        " ON `stickers` (`category_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_stickers_created_at`" +
                        " ON `stickers` (`created_at`)",
                )
            }
        }

        /**
         * Drops the cloud-sync marker, which only existed to drive the upload pass.
         *
         * The same rebuild as [MIGRATION_4_5]: SQLite on the API levels this app supports cannot
         * drop a column in place, so the table is recreated without it and every row copied over.
         */
        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `stickers_new` (
                        `id` TEXT NOT NULL, `title` TEXT NOT NULL, `original_filename` TEXT NOT NULL,
                        `storage_key` TEXT, `thumbnail_key` TEXT, `animated_key` TEXT,
                        `mime_type` TEXT NOT NULL, `file_ext` TEXT NOT NULL, `file_size` INTEGER,
                        `width` INTEGER, `height` INTEGER, `is_animated` INTEGER NOT NULL,
                        `frame_count` INTEGER, `duration_ms` INTEGER, `sha256` TEXT,
                        `tags` TEXT NOT NULL, `category_id` TEXT, `search_text` TEXT NOT NULL,
                        `ocr_text` TEXT, `is_favorite` INTEGER NOT NULL,
                        `use_count` INTEGER NOT NULL, `last_used_at` INTEGER, `source` TEXT NOT NULL,
                        `created_at` INTEGER NOT NULL, `updated_at` INTEGER,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`category_id`) REFERENCES `categories`(`id`)
                            ON UPDATE NO ACTION ON DELETE SET NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    INSERT INTO `stickers_new` (
                        `id`, `title`, `original_filename`, `storage_key`, `thumbnail_key`,
                        `animated_key`, `mime_type`, `file_ext`, `file_size`, `width`, `height`,
                        `is_animated`, `frame_count`, `duration_ms`, `sha256`, `tags`, `category_id`,
                        `search_text`, `ocr_text`, `is_favorite`, `use_count`, `last_used_at`,
                        `source`, `created_at`, `updated_at`
                    )
                    SELECT
                        `id`, `title`, `original_filename`, `storage_key`, `thumbnail_key`,
                        `animated_key`, `mime_type`, `file_ext`, `file_size`, `width`, `height`,
                        `is_animated`, `frame_count`, `duration_ms`, `sha256`, `tags`, `category_id`,
                        `search_text`, `ocr_text`, `is_favorite`, `use_count`, `last_used_at`,
                        `source`, `created_at`, `updated_at`
                    FROM `stickers`
                    """.trimIndent(),
                )
                db.execSQL("DROP TABLE `stickers`")
                db.execSQL("ALTER TABLE `stickers_new` RENAME TO `stickers`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_stickers_sha256` ON `stickers` (`sha256`)")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_stickers_category_id`" +
                        " ON `stickers` (`category_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_stickers_created_at`" +
                        " ON `stickers` (`created_at`)",
                )
            }
        }

        /**
         * Adds the 图片优化 table.
         *
         * An optimisation names a file in `files/optimize` while it is pending, and none at all once
         * applied; the bytes then live at the sticker's own key. The table therefore owns no bytes of
         * its own, but it is what lets the user close the app with results waiting and still find
         * them — and what makes 压缩记录 survive the original file being replaced.
         *
         * The foreign key cascades like the sticker's own category link. It has to be declared in
         * SQL as well as in the entity: Room validates the migrated shape against the entity at
         * open time and would otherwise rebuild the table on every launch.
         */
        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `optimizations` (
                        `id` TEXT NOT NULL,
                        `sticker_id` TEXT NOT NULL,
                        `created_at` INTEGER NOT NULL,
                        `quality` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `optimized_key` TEXT,
                        `mime_type` TEXT NOT NULL,
                        `file_ext` TEXT NOT NULL,
                        `original_bytes` INTEGER NOT NULL,
                        `optimized_bytes` INTEGER NOT NULL,
                        `params` TEXT NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`sticker_id`) REFERENCES `stickers`(`id`)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_optimizations_sticker_id`" +
                        " ON `optimizations` (`sticker_id`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_optimizations_created_at`" +
                        " ON `optimizations` (`created_at`)",
                )
            }
        }

        /**
         * Adds 最近使用's display sort key.
         *
         * `last_used_at` stays the truth and keeps being written on every use; `recent_order_at` is
         * what the tab sorts by, refreshed only when the tab is opened (see
         * [StickerDao.commitRecentOrder]). The backfill hands existing rows the order they already
         * had on screen, so an upgrade does not shuffle the tab.
         */
        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE stickers ADD COLUMN recent_order_at INTEGER")
                db.execSQL(
                    "UPDATE stickers SET recent_order_at = last_used_at" +
                        " WHERE last_used_at IS NOT NULL",
                )
            }
        }

        fun build(context: Context, name: String = NAME): MoemoDatabase =
            Room.databaseBuilder(context, MoemoDatabase::class.java, name)
                .addMigrations(
                    MIGRATION_1_2,
                    MIGRATION_2_3,
                    MIGRATION_3_4,
                    MIGRATION_4_5,
                    MIGRATION_5_6,
                    MIGRATION_6_7,
                    MIGRATION_7_8,
                )
                .build()
    }
}
