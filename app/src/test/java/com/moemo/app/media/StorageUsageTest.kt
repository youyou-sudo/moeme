package com.moemo.app.media

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 存储使用量 is only worth showing if its parts are honest, so the arithmetic is pinned here on a
 * throw-away layout with the same shape as the real data directory:
 *
 * - every named part lands in exactly one directory, and
 * - the parts plus 其他 add up to the whole directory the system would report.
 *
 * The second is the one that is easy to break: counting `stickers/` recursively would put posters
 * and display copies in 表情原图 *and* in their own rows, inflating the breakdown past the total,
 * while leaving bytes nobody named would make the app look smaller than it is.
 *
 * The optimization scratch directory is itemised like any other part: a pending 图片优化 result is
 * real usage the user can still discard, and hiding it inside 其他 would let the page claim the
 * feature never costs anything until it is saved.
 */
class StorageUsageTest {

    @Test
    fun `each part is counted once and the unknown bytes land in 其他`() {
        val data = tempDir("moemo-storage")
        try {
            val files = dir(data, "files")
            val cache = dir(data, "cache")
            val databases = dir(data, "databases")
            val models = dir(files, "models/ocr")

            write(File(files, "stickers/kitty.webp"), 100)
            write(File(files, "stickers/thumb/kitty.webp"), 10)
            write(File(files, "stickers/display/kitty.webp"), 5)
            // What an earlier build left behind, and the poster / settings files that have no row
            // of their own: all of it is real usage, and all of it belongs in 其他.
            write(File(files, "stickers/anim/old.webp"), 7)
            write(File(files, "optimize/kitty-1.webp"), 20)
            write(File(files, "overlay/ball.png"), 3)
            write(File(files, "datastore/moemo_settings.preferences_pb"), 2)
            write(File(models, "rec/inference.onnx"), 1000)
            write(File(cache, "fill/kitty.gif"), 500)
            write(File(databases, "moemo.db"), 50)

            val usage = measureStorage(
                dataRoot = data,
                filesRoot = files,
                cacheRoot = cache,
                databasesRoot = databases,
                ocrModelsRoot = models,
            )

            assertEquals(100L, usage.bytesOf("表情原图"))
            assertEquals(10L, usage.bytesOf("缩略图"))
            assertEquals(5L, usage.bytesOf("动图小副本"))
            assertEquals(20L, usage.bytesOf("图片优化暂存"))
            assertEquals(500L, usage.bytesOf("缓存"))
            assertEquals(1000L, usage.bytesOf("文字识别模型"))
            assertEquals(50L, usage.bytesOf("数据库"))
            assertEquals(12L, usage.bytesOf("其他"))
            assertEquals(1697L, usage.total)
            assertEquals(usage.total, usage.parts.sumOf { it.bytes })
        } finally {
            data.deleteRecursively()
        }
    }

    @Test
    fun `a directory that is not there counts as zero`() {
        val data = tempDir("moemo-storage-empty")
        try {
            val usage = measureStorage(
                dataRoot = data,
                filesRoot = File(data, "files"),
                cacheRoot = File(data, "cache"),
                databasesRoot = File(data, "databases"),
                ocrModelsRoot = File(data, "files/models/ocr"),
            )

            assertEquals(0L, usage.total)
            assertEquals(0L, usage.parts.sumOf { it.bytes })
            assertEquals(0L, usage.bytesOf("其他"))
        } finally {
            data.deleteRecursively()
        }
    }

    private fun StorageUsage.bytesOf(label: String): Long =
        parts.first { it.label == label }.bytes

    private fun tempDir(prefix: String): File = Files.createTempDirectory(prefix).toFile()

    private fun dir(parent: File, path: String): File =
        File(parent, path).apply { mkdirs() }

    /** The content does not matter, only its length: the measurement only ever asks for that. */
    private fun write(file: File, bytes: Int) {
        file.parentFile?.mkdirs()
        file.writeBytes(ByteArray(bytes))
    }
}
