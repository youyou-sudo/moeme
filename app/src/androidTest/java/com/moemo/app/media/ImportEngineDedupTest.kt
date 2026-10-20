package com.moemo.app.media

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.moemo.app.data.db.MoemoDatabase
import com.moemo.app.data.repo.StickerRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

/**
 * Content-hash de-duplication, end to end through the real [ImportEngine].
 *
 * The engine remembers the hashes it has seen so the same bytes are never stored twice. That set has
 * to stay honest: a hash may only count as a duplicate while the sticker that owns it still exists.
 * Once it has been deleted the bytes are free again, and picking the same file a second time must
 * import it. Holding the hashes for the life of the process made the app answer "1 个重复已跳过" to a
 * perfectly valid import for the rest of the session.
 *
 * Runs against a real database and real files, because the bug lived in the interaction between the
 * engine's cached set and the rows behind it — a fake store would not have caught it.
 */
@RunWith(AndroidJUnit4::class)
class ImportEngineDedupTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    /**
     * The engine writes its copies under `filesDir`, so the test owns a throw-away root rather than
     * the app's real one — nothing here may touch the device's actual sticker library. Both the
     * database and this directory are in-memory or deleted afterwards.
     */
    private val sandbox = File(context.cacheDir, "import-engine-dedup-test")

    private lateinit var database: MoemoDatabase
    private lateinit var images: ImageStore
    private lateinit var stickers: StickerRepository
    private lateinit var engine: ImportEngine

    @Before
    fun setUp() {
        sandbox.deleteRecursively()
        check(sandbox.mkdirs() || sandbox.isDirectory) { "cannot create test root $sandbox" }
        // ImageStore keys are relative paths, so anchoring it here keeps every write inside the sandbox.
        images = ImageStore(context, sandbox)
        database = Room.inMemoryDatabaseBuilder(context, MoemoDatabase::class.java).build()
        stickers = StickerRepository(database, images)
        engine = ImportEngine(context, images, stickers)
    }

    @After
    fun tearDown() {
        database.close()
        sandbox.deleteRecursively()
    }

    @Test
    fun reImportingTheSameFileIsADuplicate() = runBlocking {
        val cat = pick("cat")

        assertEquals(1, engine.import(listOf(cat)).added)

        val again = engine.import(listOf(cat))
        assertEquals("the same bytes are already in the library", 0, again.added)
        assertEquals(1, again.duplicates)
    }

    @Test
    fun deletingAStickerFreesItsHashForALaterImport() = runBlocking {
        val cat = pick("cat")

        val first = engine.import(listOf(cat))
        assertEquals(1, first.added)

        stickers.delete(first.addedIds)
        assertEquals(emptySet<String>(), stickers.existingHashes())

        val second = engine.import(listOf(cat))
        assertEquals("deleted bytes must not be treated as a duplicate", 0, second.duplicates)
        assertEquals("the file has to be imported again", 1, second.added)
    }

    @Test
    fun theSameFilePickedTwiceInOneBatchCollapsesToOneSticker() = runBlocking {
        val cat = pick("cat")

        val outcome = engine.import(listOf(cat, cat))
        assertEquals(1, outcome.added)
        assertEquals(1, outcome.duplicates)
    }

    @Test
    fun deletingOneStickerLeavesTheOthersDeduplicated() = runBlocking {
        val cat = pick("cat")
        val dog = pick("dog")

        val first = engine.import(listOf(cat, dog))
        assertEquals(2, first.added)

        val deleted = first.addedIds.mapNotNull { stickers.find(it) }.first { it.originalFilename == "cat.png" }
        stickers.delete(listOf(deleted.id))

        // cat.png is free again; dog.png is still stored and must stay a duplicate.
        val second = engine.import(listOf(cat, dog))
        assertEquals(1, second.added)
        assertEquals(1, second.duplicates)

        val survivor = first.addedIds.mapNotNull { stickers.find(it) }.single()
        assertEquals("dog.png was a duplicate, so it was not re-added", "dog.png", survivor.originalFilename)
        assertEquals(
            "the deleted one is what comes back",
            "cat.png",
            second.addedIds.mapNotNull { stickers.find(it) }.single().originalFilename,
        )
    }

    @Test
    fun aWebmImportIsStoredAsAnAnimatedWebm() = runBlocking {
        // A picked animation declares video/webm, which is not an image mime type: the import has to
        // keep it as the canonical animated sticker rather than treating it as something to refuse.
        assumeTrue(WebmTranscoder.isSupported())
        val sticker = webm("spin")

        val outcome = engine.import(listOf(sticker))

        assertEquals(1, outcome.added)
        val row = stickers.find(outcome.addedIds.single())!!
        assertEquals("video/webm", row.mimeType)
        assertEquals("webm", row.fileExt)
        assertEquals(true, row.isAnimated)
        assertEquals(true, row.fileSize?.let { it > 0L })
        // The bytes are stored untouched: a WebM is already in the canonical container.
        val stored = images.file(checkNotNull(row.storageKey))
        assertTrue("the stored file must exist", stored.exists())
        assertEquals(sourceLength(sticker), stored.length())
        assertEquals("video/webm", MimeTypes.sniffMedia(stored))
    }

    /** The size of the file behind a picked uri. */
    private fun sourceLength(picked: PickedFile): Long = File(checkNotNull(picked.uri.path)).length()

    private fun pick(name: String): PickedFile =
        PickedFile(uri = Uri.fromFile(png(name)), name = "$name.png", mimeType = "image/png")

    /**
     * A real, animated WebM the native encoder wrote, so the import walks the same container path a
     * picked animation would.
     */
    private fun webm(name: String): PickedFile {
        val file = File(sandbox, "$name.webm")
        if (!file.exists()) {
            WebmTranscoder.Encoder(32, 32).use { encoder ->
                check(encoder.addFrame(frame(android.graphics.Color.RED), 100))
                check(encoder.addFrame(frame(android.graphics.Color.BLUE), 100))
                file.writeBytes(checkNotNull(encoder.finish()))
            }
        }
        return PickedFile(uri = Uri.fromFile(file), name = "$name.webm", mimeType = "video/webm")
    }

    /** One RGBA frame: a coloured square on a transparent 32x32 canvas. */
    private fun frame(color: Int): ByteArray {
        val out = ByteArray(32 * 32 * 4)
        for (y in 0 until 32) for (x in 0 until 32) {
            val inside = x in 8 until 24 && y in 8 until 24
            val argb = if (inside) color else android.graphics.Color.TRANSPARENT
            val at = (y * 32 + x) * 4
            out[at] = ((argb shr 16) and 0xFF).toByte()
            out[at + 1] = ((argb shr 8) and 0xFF).toByte()
            out[at + 2] = (argb and 0xFF).toByte()
            out[at + 3] = (argb ushr 24).toByte()
        }
        return out
    }

    /**
     * A real, decodable PNG so the import walks the full path (animation probe, thumbnail) rather
     * than short-circuiting on an unreadable file. The same [name] always yields the same bytes.
     */
    private fun png(name: String): File {
        val file = File(sandbox, "$name.png")
        if (file.exists()) return file
        val color = name.hashCode() or 0xff000000.toInt()
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        try {
            FileOutputStream(file).use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) }
        } finally {
            bitmap.recycle()
        }
        return file
    }
}
