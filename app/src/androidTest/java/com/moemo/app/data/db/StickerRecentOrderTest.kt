package com.moemo.app.data.db

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 最近使用 must stop re-ordering itself while it is on screen.
 *
 * The tab sorts by `recent_order_at`, a snapshot of `last_used_at` taken when it is opened, so a
 * use recorded while it is visible (recordUse writes last_used_at immediately) leaves every tile
 * where it is; the next open shows the real MRU order. These cases pin that intent down without a
 * screen: the snapshot is a database operation, and the two timestamps have to stay independent.
 */
@RunWith(AndroidJUnit4::class)
class StickerRecentOrderTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var database: MoemoDatabase
    private lateinit var dao: StickerDao

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, MoemoDatabase::class.java).build()
        dao = database.stickers()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun sticker(
        id: String,
        lastUsedAt: Long?,
        createdAt: Long = 1_000L,
    ) = StickerEntity(
        id = id,
        title = id,
        originalFilename = id + ".png",
        storageKey = null,
        thumbnailKey = null,
        animatedKey = null,
        mimeType = "image/png",
        fileExt = "png",
        fileSize = null,
        width = null,
        height = null,
        isAnimated = false,
        frameCount = null,
        durationMs = null,
        sha256 = null,
        tags = emptyList(),
        categoryId = null,
        searchText = id,
        isFavorite = false,
        useCount = 0,
        lastUsedAt = lastUsedAt,
        source = "test",
        createdAt = createdAt,
        updatedAt = null,
    )

    private suspend fun recentIds(): List<String> =
        dao.observeRecentlyUsed().first().map { it.id }

    @Test
    fun committingFreezesTheOrderAndAUseBeforeTheNextCommitDoesNotMoveATile() = runBlocking {
        // created_at would order these by import, last_used_at by use: after a commit the tab must
        // answer with the use order, which is what "recent" means.
        dao.insertAll(
            listOf(
                sticker("old", lastUsedAt = 100L, createdAt = 3_000L),
                sticker("mid", lastUsedAt = 200L, createdAt = 2_000L),
                sticker("new", lastUsedAt = 300L, createdAt = 1_000L),
            ),
        )
        assertEquals(listOf("old", "mid", "new"), recentIds())

        dao.commitRecentOrder()
        assertEquals(listOf("new", "mid", "old"), recentIds())

        // A use while the tab is on screen: the truth moves, the snapshot does not.
        dao.recordUse(listOf("old"), 400L)
        assertEquals(listOf("new", "mid", "old"), recentIds())
        assertEquals(400L, requireNotNull(dao.findById("old")).lastUsedAt)

        // The next open is when the new order shows up.
        dao.commitRecentOrder()
        assertEquals(listOf("old", "new", "mid"), recentIds())
    }

    @Test
    fun aFirstUseWhileTheTabIsOpenWaitsAtTheEndForTheNextSnapshot() = runBlocking {
        dao.insertAll(listOf(sticker("a", lastUsedAt = 100L), sticker("b", lastUsedAt = 200L)))
        dao.commitRecentOrder()
        assertEquals(listOf("b", "a"), recentIds())

        // COALESCE(..., 0) keeps the new row out of the way instead of inserting it above a tile
        // that is already under the finger.
        dao.insertAll(listOf(sticker("c", lastUsedAt = 900L, createdAt = 5_000L)))
        assertEquals(listOf("b", "a", "c"), recentIds())

        dao.commitRecentOrder()
        assertEquals(listOf("c", "b", "a"), recentIds())
    }

    @Test
    fun unusedStickersNeverEnterTheRecentTab() = runBlocking {
        dao.insertAll(listOf(sticker("never", lastUsedAt = null)))
        assertEquals(emptyList<String>(), recentIds())
        dao.commitRecentOrder()
        assertEquals(emptyList<String>(), recentIds())
    }
}
