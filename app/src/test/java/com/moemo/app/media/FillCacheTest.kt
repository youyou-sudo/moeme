package com.moemo.app.media

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The fill (装填) cache is bounded, ages out the coldest conversion, and can be reclaimed.
 *
 * These are the tests the storage bug is actually proven by. On a device the app's data directory
 * cannot be inspected — the release build has no `run-as` — and the fill cache had grown to 357 MiB
 * of GIFs (6–10× the size of the stickers they were made from) with no limit, no eviction and no
 * clean-up when a sticker was deleted. So the cache root is injected and every rule below is
 * exercised against a throw-away directory:
 *
 * - the directory never grows past [FillCache.limitBytes];
 * - the conversions written longest ago go first, and the file just handed to the user never does;
 * - a conversion still being written (`.part`) is never counted, evicted or swept;
 * - deleting a sticker takes its conversions with it, and a startup sweep drops the ones whose
 *   sticker is gone while keeping the rest.
 */
class FillCacheTest {

    private lateinit var root: File

    @Before
    fun setUp() {
        root = File.createTempFile("fill-cache", "").let { file ->
            file.delete()
            File(file.parentFile, file.name + "-dir")
        }
        root.deleteRecursively()
        root.mkdirs()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    // region bounds and eviction

    @Test
    fun `a conversion that would overflow the limit evicts the oldest ones first`() {
        // The whole point: the directory is capped. Before this, every import wrote another GIF of
        // several megabytes and nothing ever removed one, which is how 357 MiB accumulated.
        val cache = FillCache(root, limitBytes = 300)
        val source = sourceFile(sizeBytes = 10, modifiedAt = FIXED_MTIME)

        writeEntry(cache, "old", source, AGE_OLDEST, size = 100)
        writeEntry(cache, "middle", source, AGE_MIDDLE, size = 100)
        writeEntry(cache, "newest", source, AGE_NEWEST, size = 100)
        assertEquals("fits under the limit, nothing may be dropped", 3, entries().size)

        // 100 + 100 + 100 + 100 = 400 > 300: exactly one entry has to go, and it is the oldest.
        val kept = writeEntry(cache, "fresh", source, AGE_FRESH, size = 100)
        cache.trim(keep = kept)

        assertTrue("the directory must fit in the limit", totalBytes() <= 300)
        assertEquals(setOf("middle", "newest", "fresh"), remainingIds())
    }

    @Test
    fun `the file just written is kept even when it alone is over the limit`() {
        // A fill must never delete the bytes it is about to hand to the gallery. If a single GIF is
        // larger than the whole cache, everything else goes and that one stays.
        val cache = FillCache(root, limitBytes = 50)
        val source = sourceFile(sizeBytes = 10, modifiedAt = FIXED_MTIME)
        writeEntry(cache, "small", source, AGE_OLDEST, size = 40)

        val huge = writeEntry(cache, "huge", source, AGE_NEWEST, size = 200)
        cache.trim(keep = huge)

        assertTrue("the file being handed over must survive", huge.exists())
        assertFalse("everything else has to give way", entries().any { it.name.startsWith("small-") })
    }

    @Test
    fun `a conversion still being written is neither counted nor evicted`() {
        // The import warm-up encodes in the background, so a `.part` can exist while a fill runs.
        // Deleting it would corrupt that write; counting it would evict a finished entry for space
        // that is not actually taken yet.
        val cache = FillCache(root, limitBytes = 150)
        val source = sourceFile(sizeBytes = 10, modifiedAt = FIXED_MTIME)

        val inFlight = File(root, "pending-1-2-gif.part").apply {
            writeBytes(ByteArray(500))
            setLastModified(AGE_OLDEST)
        }
        writeEntry(cache, "done", source, AGE_NEWEST, size = 100)
        cache.trim()

        assertTrue("a write in progress must survive the trim", inFlight.exists())
        assertTrue("it must not have been counted against the limit", isUnderLimit(150))
    }

    @Test
    fun `an entry that already fits costs nothing and survives a trim`() {
        val cache = FillCache(root, limitBytes = 10_000)
        val source = sourceFile(sizeBytes = 10, modifiedAt = FIXED_MTIME)
        val file = writeEntry(cache, "only", source, AGE_OLDEST, size = 100)

        cache.trim(keep = file)

        assertTrue(file.exists())
    }

    // endregion

    // region reuse

    @Test
    fun `a warm conversion of the same sticker and container is reused, not re-encoded`() {
        // The fill path and the import warm-up must land on exactly the same file, or the tap after
        // an import re-encodes a multi-second animation.
        val cache = FillCache(root, limitBytes = 10_000)
        val source = sourceFile(sizeBytes = 64, modifiedAt = FIXED_MTIME)

        val first = cache.entry("sticker-1", source, "gif")
        first.writeBytes(ByteArray(10))

        val second = cache.entry("sticker-1", source, "gif")
        assertEquals(first.absolutePath, second.absolutePath)
        assertTrue(second.exists())
    }

    @Test
    fun `a second container of the same sticker does not evict the first`() {
        // Switching the window to PNG once used to delete the warm GIF, so switching back re-encoded
        // everything. One file per container is still bounded.
        val cache = FillCache(root, limitBytes = 10_000)
        val source = sourceFile(sizeBytes = 64, modifiedAt = FIXED_MTIME)

        val gif = cache.entry("sticker-1", source, "gif")
        gif.writeBytes(ByteArray(10))
        val webm = cache.entry("sticker-1", source, "webm")
        webm.writeBytes(ByteArray(10))

        assertTrue("the warm GIF must survive a WebM fill", gif.exists())
        assertTrue(webm.exists())
    }

    @Test
    fun `a re-import of the same sticker drops the copy made from the old bytes`() {
        // The key carries the source's size and mtime, so new bytes are a new entry. Keeping the old
        // one would leak a file per re-import — exactly how orphans were left behind before.
        val cache = FillCache(root, limitBytes = 10_000)
        val before = sourceFile(sizeBytes = 64, modifiedAt = FIXED_MTIME)
        val stale = cache.entry("sticker-1", before, "gif")
        stale.writeBytes(ByteArray(10))

        val after = sourceFile(sizeBytes = 128, modifiedAt = FIXED_MTIME)
        val fresh = cache.entry("sticker-1", after, "gif")
        fresh.writeBytes(ByteArray(10))

        assertFalse("the conversion of the previous bytes is dead", stale.exists())
        assertEquals("only the conversion of the new bytes is left", 1, entries().size)
        assertTrue(fresh.name.startsWith("sticker-1-128-"))
    }

    // endregion

    // region reclamation

    @Test
    fun `deleting a sticker removes its conversions in every container`() {
        // A deleted animation used to leave its GIF — the largest file the app ever wrote for it —
        // in the cache for good, with no row left to name it.
        val cache = FillCache(root, limitBytes = 10_000)
        val source = sourceFile(sizeBytes = 64, modifiedAt = FIXED_MTIME)
        val gif = writeEntry(cache, "gone", source, AGE_OLDEST, size = 100)
        val webm = cache.entry("gone", source, "webm").apply { writeBytes(ByteArray(100)) }
        val kept = writeEntry(cache, "kept", source, AGE_NEWEST, size = 100)

        cache.deleteAll(listOf("gone"))

        assertFalse(gif.exists())
        assertFalse(webm.exists())
        assertTrue("another sticker's cache is not touched", kept.exists())
    }

    @Test
    fun `deleting a sticker leaves a conversion that is still being written alone`() {
        val cache = FillCache(root, limitBytes = 10_000)
        val inFlight = File(root, "gone-1-2-gif.part").apply { writeBytes(ByteArray(10)) }

        cache.deleteAll(listOf("gone"))

        assertTrue("a write in progress belongs to nobody yet", inFlight.exists())
    }

    @Test
    fun `the startup sweep drops conversions of stickers that no longer exist`() {
        // The reclamation the app never had: entries left behind by a delete in an earlier build,
        // or by a crash between writing the file and the row.
        val cache = FillCache(root, limitBytes = 10_000)
        val source = sourceFile(sizeBytes = 64, modifiedAt = FIXED_MTIME)
        val live = writeEntry(cache, "live", source, AGE_OLDEST, size = 100)
        val orphan = writeEntry(cache, "orphan", source, AGE_NEWEST, size = 100)

        cache.prune(liveIds = listOf("live"))

        assertTrue("a cached conversion of a live sticker is kept", live.exists())
        assertFalse("a cached conversion of a vanished sticker is reclaimed", orphan.exists())
    }

    @Test
    fun `the startup sweep also brings a directory that is already too big back under the limit`() {
        val cache = FillCache(root, limitBytes = 150)
        val source = sourceFile(sizeBytes = 64, modifiedAt = FIXED_MTIME)
        writeEntry(cache, "live-a", source, AGE_OLDEST, size = 100)
        writeEntry(cache, "live-b", source, AGE_NEWEST, size = 100)

        cache.prune(liveIds = listOf("live-a", "live-b"))

        assertTrue("the sweep must not leave the directory over its bound", totalBytes() <= 150)
    }

    @Test
    fun `the startup sweep keeps a partial write and anything it cannot attribute`() {
        // The sweep reclaims what is provably dead, not what it cannot parse. A file whose name is
        // not a cache key might be something else in the directory; guessing at it risks deleting
        // the only copy of a real sticker.
        val cache = FillCache(root, limitBytes = 10_000)
        val inFlight = File(root, "unknown-1-2-gif.part").apply { writeBytes(ByteArray(10)) }
        val unparsable = File(root, "notes.txt").apply { writeBytes(ByteArray(10)) }

        cache.prune(liveIds = emptyList())

        assertTrue(inFlight.exists())
        assertTrue("a name that is not a cache key is left alone", unparsable.exists())
    }

    // endregion

    // region key parsing

    @Test
    fun `a cache file is attributed to its sticker, dashes in the id included`() {
        // Ids are sanitized into the file name, and a sanitized id may contain dashes of its own, so
        // the key has to be read from the right. Matching on a prefix would make `abc` claim
        // `abc-def`'s conversion and delete a live sticker's cache.
        assertEquals("abc", FillCache.stickerIdOf("abc-1024-1700000000000-gif.gif"))
        assertEquals("abc-def", FillCache.stickerIdOf("abc-def-1024-1700000000000-gif.gif"))
        assertEquals("a_b", FillCache.stickerIdOf("a_b-0-0-webm.webm"))
        assertEquals("id", FillCache.stickerIdOf("id-1024-1700000000000-gif.gif.part"))
    }

    @Test
    fun `a file that is not a cache key has no sticker`() {
        assertNull(FillCache.stickerIdOf("notes.txt"))
        assertNull(FillCache.stickerIdOf("fill-tmp"))
        assertNull("the size and mtime parts are what make the key", FillCache.stickerIdOf("abc-gif.gif"))
    }

    @Test
    fun `an id is sanitized the same way whether it is writing or reclaiming`() {
        // The delete path and the write path have to agree on the file name, or a deleted sticker's
        // cache is never found. Ids are UUIDs today, but the sanitizer is the contract.
        val cache = FillCache(root, limitBytes = 10_000)
        val source = sourceFile(sizeBytes = 8, modifiedAt = FIXED_MTIME)
        val file = cache.entry("a:b/c", source, "gif").apply { writeBytes(ByteArray(10)) }

        assertNotNull(FillCache.stickerIdOf(file.name))
        assertEquals("a_b_c", FillCache.stickerIdOf(file.name))

        cache.deleteAll(listOf("a:b/c"))
        assertFalse(file.exists())
    }

    // endregion

    // region fixtures

    private fun entries(): List<File> = root.listFiles().orEmpty().toList()

    private fun totalBytes(): Long = entries().sumOf { it.length() }

    /** Total bytes excluding writes in progress, which are deliberately not counted. */
    private fun isUnderLimit(limit: Long): Boolean =
        entries().filterNot { it.name.endsWith(FillCache.PART_SUFFIX) }.sumOf { it.length() } <= limit

    private fun remainingIds(): Set<String> =
        entries().mapNotNull { FillCache.stickerIdOf(it.name) }.toSet()

    /** The file [entry] resolved to, written with [size] bytes and stamped [modifiedAt]. */
    private fun writeEntry(
        cache: FillCache,
        id: String,
        source: File,
        modifiedAt: Long,
        size: Int,
    ): File {
        val file = cache.entry(id, source, "gif")
        file.writeBytes(ByteArray(size))
        // Written at a known time: the eviction order is "oldest write first", and the assertions
        // below are only meaningful if the order is fixed rather than whatever the test's file
        // system happened to hand out.
        assertTrue("the test could not stamp the entry's write time", file.setLastModified(modifiedAt))
        return file
    }

    /** A source file of [sizeBytes], stamped [modifiedAt]; its size and mtime are the cache key. */
    private fun sourceFile(sizeBytes: Long, modifiedAt: Long): File {
        val file = File(root.parentFile, root.name + "-source.bin")
        file.writeBytes(ByteArray(sizeBytes.toInt()))
        check(file.setLastModified(modifiedAt))
        return file
    }

    // endregion

    private companion object {
        const val FIXED_MTIME = 1_600_000_000_000L

        const val AGE_OLDEST = FIXED_MTIME
        const val AGE_MIDDLE = FIXED_MTIME + 1_000
        const val AGE_NEWEST = FIXED_MTIME + 2_000
        const val AGE_FRESH = FIXED_MTIME + 3_000
    }
}
