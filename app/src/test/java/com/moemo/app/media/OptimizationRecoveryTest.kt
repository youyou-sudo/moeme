package com.moemo.app.media

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 图片优化 replaces a sticker's original under its own key, so a process death between "original
 * copied aside" and "row updated" must not leave that sticker unreadable.
 *
 * An exception is rolled back by ImageOptimizationRepository itself; the sweep under test is what
 * repairs the case no code was left running to handle. It has to make exactly three decisions, and
 * each is pinned here: restore when the base is gone, drop a backup the replacement already
 * superseded, and leave every file that is not its own `.bak` alone — another writer's `.part` is a
 * conversion in flight, and deleting it would corrupt that write.
 */
class OptimizationRecoveryTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `a base missing after a crash is restored from its backup`() {
        val stickers = temp.newFolder("stickers")
        val bytes = byteArrayOf(1, 2, 3, 4)
        val backup = write(File(stickers, "kitty.webp" + ImageStore.BACKUP_SUFFIX), bytes)

        recoverInterruptedSaves(stickers)

        // The backup is the only copy of the original left; it has to become the sticker's file or
        // the row would keep pointing at nothing.
        val base = File(stickers, "kitty.webp")
        assertTrue("the recovered original must exist", base.isFile)
        assertTrue("the original bytes must be intact", base.readBytes().contentEquals(bytes))
        assertFalse("the recovered backup must not linger", backup.exists())
    }

    @Test
    fun `a committed replacement keeps the base and drops the backup`() {
        val stickers = temp.newFolder("stickers")
        val base = write(File(stickers, "kitty.webp"), ByteArray(10) { 2.toByte() })
        val backup = write(
            File(stickers, "kitty.webp" + ImageStore.BACKUP_SUFFIX),
            ByteArray(3) { 1.toByte() },
        )

        recoverInterruptedSaves(stickers)

        // The base holds the replacement the save committed before the process died; restoring the
        // backup over it would throw that work away, so only the duplicate copy goes.
        assertEquals(10L, base.length())
        assertFalse("the superseded backup must be dropped", backup.exists())
    }

    @Test
    fun `part files and unrelated files are left alone`() {
        val stickers = temp.newFolder("stickers")
        val part = write(File(stickers, "kitty.webp.part"), ByteArray(5) { 3.toByte() })
        val unrelated = write(File(stickers, "other.webp"), ByteArray(7) { 4.toByte() })
        val notes = File(stickers, "notes.txt").apply { writeText("keep me") }
        val nested = File(stickers, "nested").apply { mkdirs() }

        recoverInterruptedSaves(stickers)

        // A .part under stickers/ may belong to a writer that is still running (a fill or an
        // import); the sweep must not guess about it, and must not touch files it does not own.
        assertEquals(5L, part.length())
        assertEquals(7L, unrelated.length())
        assertTrue(notes.isFile)
        assertTrue(nested.isDirectory)
    }

    private fun write(file: File, bytes: ByteArray): File {
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
        return file
    }
}
