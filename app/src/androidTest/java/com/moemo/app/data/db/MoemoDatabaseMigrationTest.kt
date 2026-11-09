package com.moemo.app.data.db

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Upgrading an existing install must not lose the library.
 *
 * The oldest schema still in the wild is version 2 (before the vector columns existed), so the test
 * starts there and lets the app's own builder run the whole chain to the current version. That also
 * exercises both table rebuilds: version 5 drops the per-sticker vector columns, version 6 drops
 * the cloud-sync marker, and version 8 adds 最近使用's display sort key, which has to be backfilled
 * from `last_used_at` so the upgrade does not shuffle the tab.
 */
@RunWith(AndroidJUnit4::class)
class MoemoDatabaseMigrationTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "migration-test.db"

    /** The `stickers` schema exactly as version 2 created it. */
    private val v2Stickers = """
        CREATE TABLE IF NOT EXISTS `stickers` (
            `id` TEXT NOT NULL, `title` TEXT NOT NULL, `original_filename` TEXT NOT NULL,
            `storage_key` TEXT, `thumbnail_key` TEXT, `animated_key` TEXT, `mime_type` TEXT NOT NULL,
            `file_ext` TEXT NOT NULL, `file_size` INTEGER, `width` INTEGER, `height` INTEGER,
            `is_animated` INTEGER NOT NULL, `frame_count` INTEGER, `duration_ms` INTEGER,
            `sha256` TEXT, `tags` TEXT NOT NULL, `category_id` TEXT, `search_text` TEXT NOT NULL,
            `ocr_text` TEXT, `is_favorite` INTEGER NOT NULL, `use_count` INTEGER NOT NULL,
            `last_used_at` INTEGER, `source` TEXT NOT NULL, `created_at` INTEGER NOT NULL,
            `updated_at` INTEGER, PRIMARY KEY(`id`),
            FOREIGN KEY(`category_id`) REFERENCES `categories`(`id`)
                ON UPDATE NO ACTION ON DELETE SET NULL
        )
    """.trimIndent()

    private val v2Categories = """
        CREATE TABLE IF NOT EXISTS `categories` (
            `id` TEXT NOT NULL, `name` TEXT NOT NULL, `color` TEXT, `icon` TEXT,
            `sort_order` INTEGER NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER,
            PRIMARY KEY(`id`)
        )
    """.trimIndent()

    @After
    fun tearDown() {
        context.deleteDatabase(name)
    }

    /** Writes a version-2 database with one sticker row, at user_version = 2. */
    private fun seedV2Database() {
        context.deleteDatabase(name)
        val configuration = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(name)
            .callback(object : SupportSQLiteOpenHelper.Callback(2) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(v2Categories)
                    db.execSQL(v2Stickers)
                    // CategoryEntity declares this index on sort_order.
                    db.execSQL(
                        "CREATE INDEX IF NOT EXISTS `index_categories_sort_order`" +
                            " ON `categories` (`sort_order`)",
                    )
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

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()

        FrameworkSQLiteOpenHelperFactory().create(configuration).writableDatabase.use { db ->
            db.execSQL(
                "INSERT INTO stickers (id, title, original_filename, mime_type, file_ext," +
                    " is_animated, tags, search_text, ocr_text, is_favorite, use_count, last_used_at," +
                    " source, created_at) VALUES ('s1', '哭泣的猫', 'cat.png', 'image/png', 'png', 0," +
                    " '[\"猫\"]', '哭泣的猫 猫', '恭喜发财', 0, 3, 5000, 'local', 1000)",
            )
        }
    }

    private fun columns(db: SupportSQLiteDatabase, table: String): Set<String> {
        val names = mutableSetOf<String>()
        db.query("PRAGMA table_info(`$table`)").use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) names += cursor.getString(nameIndex)
        }
        return names
    }

    @Test
    fun upgradingKeepsRowsAndDropsRemovedColumns() {
        seedV2Database()

        // The shipped builder runs every migration up to the current version, exactly as a real
        // upgrade would.
        val database = MoemoDatabase.build(context, name)
        try {
            val db = database.openHelper.writableDatabase
            val columns = columns(db, "stickers")
            assertFalse("embedding column should be gone", columns.contains("embedding"))
            assertFalse(columns.contains("embed_model"))
            assertFalse(columns.contains("embed_source"))
            assertFalse("the sync marker should be gone", columns.contains("cloud_synced_at"))
            assertTrue(
                "the recent tab's sort key should be there",
                columns.contains("recent_order_at"),
            )

            runBlocking {
                val sticker = database.stickers().findById("s1")
                assertTrue("row should survive the upgrade", sticker != null)
                assertEquals("哭泣的猫", sticker!!.title)
                assertEquals(listOf("猫"), sticker.tags)
                assertEquals("恭喜发财", sticker.ocrText)
                assertEquals(3L, sticker.useCount)
                // The version 8 backfill hands the tab the order it already had on screen.
                assertEquals(5000L, sticker.lastUsedAt)
                assertEquals(5000L, requireNotNull(sticker.recentOrderAt))
            }
        } finally {
            database.close()
        }
    }

    @Test
    fun anUpgradedRowStillRoundTrips() {
        seedV2Database()

        val database = MoemoDatabase.build(context, name)
        try {
            runBlocking {
                val dao = database.stickers()
                val sticker = requireNotNull(dao.findById("s1"))
                dao.update(sticker.copy(title = "新标题", updatedAt = 42L))

                val updated = requireNotNull(dao.findById("s1"))
                assertEquals("新标题", updated.title)
                assertEquals(42L, updated.updatedAt)
            }
        } finally {
            database.close()
        }
    }
}
