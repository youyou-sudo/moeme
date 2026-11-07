package com.moemo.app.data.repo

import android.util.Log
import com.moemo.app.data.db.MoemoDatabase
import com.moemo.app.data.db.OptimizationEntity
import com.moemo.app.data.db.PendingOptimization
import com.moemo.app.data.db.StickerEntity
import com.moemo.app.media.FillCache
import com.moemo.app.media.ImageOptimizer
import com.moemo.app.media.ImageStore
import com.moemo.app.media.OptimizationQuality
import com.moemo.app.media.recoverInterruptedSaves
import com.moemo.app.media.sha256Hex
import java.io.File
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/**
 * The lifecycle of a 图片优化 result: optimise into `files/optimize`, then either save it over the
 * sticker's own original or discard it.
 *
 * Nothing here ever touches an original until the replacement is complete and on disk. Optimising
 * writes a brand-new file; discarding deletes that file and its row; saving copies it to the
 * sticker's key and only then removes the old bytes. A failure at any step therefore leaves the
 * library exactly as it was, with the pending result still readable so the user can retry.
 *
 * A *process* death cannot be rolled back that way. A same-key save keeps the original in a
 * `.bak` while it swaps the bytes, so [prune] runs [com.moemo.app.media.recoverInterruptedSaves] at
 * startup to put such an original back before any screen reads the library.
 *
 * [stickers] is the repository rather than the DAO because saving has to update a sticker row the
 * same way the rest of the app does (a full row write through [StickerRepository.save]), and because
 * a deleted sticker must take its pending files with it — see [StickerRepository.delete].
 * [fills] is optional in the same spirit as on [StickerRepository]: a save makes the cached
 * 装填 conversions of that sticker stale, and a test with no cache directory can pass null.
 */
class ImageOptimizationRepository(
    db: MoemoDatabase,
    private val images: ImageStore,
    private val optimizer: ImageOptimizer,
    private val stickers: StickerRepository,
    private val fills: FillCache? = null,
) {
    private val dao = db.optimizations()

    /** How many results one batch call actually changed, for the message the UI shows. */
    data class BatchResult(val succeeded: Int, val failed: Int)

    fun observePending(): Flow<List<PendingOptimization>> = dao.observePending()

    /** Every attempt of one sticker, newest first, for the detail sheet's 压缩记录. */
    fun observeForSticker(stickerId: String): Flow<List<OptimizationEntity>> =
        dao.observeForSticker(stickerId)

    suspend fun findPending(stickerId: String): OptimizationEntity? = dao.findPending(stickerId)

    /**
     * Optimises one sticker and records the result as pending.
     *
     * The new file is written before the row, and the previous pending result is replaced only once
     * the new row exists: if encoding fails, the user keeps the result they were comparing; if the
     * old file cannot be deleted, the startup [prune] reclaims it.
     */
    suspend fun optimize(sticker: StickerEntity, quality: OptimizationQuality): PendingOptimization =
        withContext(Dispatchers.IO) {
            if (!optimizer.supports(sticker)) error("这张图片不支持优化")
            val source = sticker.storageKey?.let { images.file(it) }
            if (source == null || !source.isFile || source.length() == 0L) {
                error("原图文件不存在，无法优化")
            }
            val previous = dao.findPending(sticker.id)
            val id = UUID.randomUUID().toString()
            val destinationKey = images.optimizationKey(
                stickerId = sticker.id,
                token = id,
                ext = quality.outputExtension(ImageOptimizer.isAnimated(sticker)),
            )
            val result = optimizer.optimize(sticker, quality, destinationKey)
            val row = OptimizationEntity(
                id = id,
                stickerId = sticker.id,
                createdAt = System.currentTimeMillis(),
                quality = quality.name,
                status = OptimizationEntity.STATUS_PENDING,
                optimizedKey = destinationKey,
                mimeType = result.mimeType,
                fileExt = result.fileExt,
                originalBytes = source.length(),
                optimizedBytes = result.bytes,
                params = result.params,
            )
            try {
                dao.insert(row)
            } catch (error: Throwable) {
                // Without a row the bytes are unreachable, so they are removed with the failed call.
                images.deleteFile(listOf(destinationKey))
                throw error
            }
            if (previous != null) {
                dao.deleteByIds(listOf(previous.id))
                images.deleteFile(listOf(previous.optimizedKey))
            }
            PendingOptimization(
                id = row.id,
                stickerId = sticker.id,
                title = sticker.title,
                originalFilename = sticker.originalFilename,
                createdAt = row.createdAt,
                quality = row.quality,
                optimizedKey = destinationKey,
                mimeType = row.mimeType,
                fileExt = row.fileExt,
                originalBytes = row.originalBytes,
                optimizedBytes = row.optimizedBytes,
                params = row.params,
                stickerCreatedAt = sticker.createdAt,
            )
        }

    /**
     * Replaces the originals of these stickers with their pending optimised files.
     *
     * Each row is handled independently: one sticker whose file vanished must not stop the rest of
     * a batch, which is why the failure count exists.
     */
    suspend fun save(ids: Collection<String>): BatchResult = withContext(Dispatchers.IO) {
        batch(ids) { id -> saveOne(id) }
    }

    /**
     * Deletes pending files and their rows. Applied history is never deleted: it has no file left,
     * and it is what 压缩记录 shows after the original was replaced.
     */
    suspend fun discard(ids: Collection<String>): BatchResult = withContext(Dispatchers.IO) {
        batch(ids) { id -> discardOne(id) }
    }

    /**
     * Startup sweep: repairs a same-key save a process death interrupted, then reclaims what else a
     * crash left in `files/optimize`.
     *
     * It runs at launch, in the window before a person can navigate to this page. The sweep is
     * query-sized and holds no lock against a writer that somehow starts in the same instant, so the
     * worst case of that race is one conversion failing cleanly and the user retrying it. A pending
     * row whose file is gone is junk (there is nothing left to save), and so is a file no row names
     * (a write that died before its row, or an applied row's copy). A row that is still pending with
     * its file intact is kept: that is a result waiting for the user.
     */
    suspend fun prune() = withContext(Dispatchers.IO) {
        // A same-key save keeps the original in a .bak while it swaps the base file. An exception
        // rolls that back in-process; a process that was killed instead leaves the sticker without
        // its file, and this is the only point at which it can be put back.
        recoverInterruptedSaves(images.file(ImageStore.STICKER_DIR))
        val referenced = HashMap<String, File>()
        dao.all().forEach { row ->
            val key = row.optimizedKey
            if (row.status == OptimizationEntity.STATUS_PENDING) {
                val file = key?.let(images::file)
                if (file == null || !file.isFile || file.length() == 0L) {
                    // The 优化列表 would draw an empty tile for this row and a save could only fail.
                    dao.deleteByIds(listOf(row.id))
                } else {
                    referenced[file.absolutePath] = file
                }
            } else if (key != null) {
                // Applied rows are history and name no file. A key left here is a crash between
                // "row applied" and "pending copy deleted"; the file cannot be the original.
                images.deleteFile(listOf(key))
                dao.setStatus(row.id, row.status, null)
            }
        }
        images.file(ImageStore.OPTIMIZE_DIR).listFiles()?.forEach { file ->
            if (!file.isFile) return@forEach
            if (file.name.endsWith(ImageOptimizer.PART_SUFFIX)) {
                // A conversion still being written cannot exist this early; this is a dead write.
                runCatching { file.delete() }
            } else if (file.absolutePath !in referenced) {
                runCatching { file.delete() }
            }
        }
    }

    /**
     * Saves one pending result over its sticker's original.
     *
     * The order is what makes a failure harmless: the optimised bytes are staged beside the
     * destination under a `.part` name; only a complete file is moved into place; the sticker row is
     * updated next; the old original is deleted last, and only after the row points at the new one.
     * When the destination is the original's own key, a copy of the old bytes is kept in a `.bak`
     * through that move, so the original stays readable the whole time and is put back if the row
     * update fails.
     */
    private suspend fun saveOne(id: String) {
        val row = dao.findById(id) ?: error("优化记录不存在")
        if (row.status != OptimizationEntity.STATUS_PENDING) error("这条优化结果已经保存")
        val optimizedKey = row.optimizedKey ?: error("优化文件已不存在")
        val optimized = images.file(optimizedKey)
        if (!optimized.isFile || optimized.length() == 0L) error("优化文件已不存在")
        val sticker = stickers.find(row.stickerId) ?: error("原图记录不存在")

        val destinationKey = images.stickerKey(sticker.id, row.fileExt)
        val destination = images.file(destinationKey)
        destination.parentFile?.mkdirs()
        val staged = File(destination.parentFile, destination.name + ImageOptimizer.PART_SUFFIX)
        runCatching { staged.delete() }

        // Saving over the sticker's own key means the destination *is* the original. A copy of its
        // bytes is kept beside it so an exception can put them back; a different extension needs no
        // backup because the original is only deleted once the new row is written.
        val backup = if (sticker.storageKey == destinationKey && destination.isFile) {
            File(destination.parentFile, destination.name + ImageStore.BACKUP_SUFFIX)
        } else {
            null
        }
        var originalCopied = false
        // Set once the sticker row points at the new file. From then on a failure must not roll the
        // file back: the row and the destination already agree, and the pending row simply stays
        // retryable.
        var committed = false
        try {
            optimized.copyTo(staged, overwrite = true)
            if (!staged.isFile || staged.length() == 0L) error("无法写入优化文件")
            if (backup != null) {
                // Copied, not moved: the original stays readable at the destination until the
                // finished optimisation is renamed over it, so no reader ever finds the sticker
                // without a file. An existing backup is kept — it can only be the original a
                // process death left behind, which startup recovery restores; if one is here,
                // treating it as that original is the safe reading and only a successful save
                // deletes it.
                if (!backup.isFile) {
                    destination.copyTo(backup, overwrite = true)
                    if (!backup.isFile || backup.length() != destination.length()) {
                        runCatching { backup.delete() }
                        error("无法准备替换原图")
                    }
                }
                originalCopied = true
            }
            moveIntoPlace(staged, destination)
            if (!destination.isFile || destination.length() == 0L) error("无法替换原图")

            stickers.save(
                sticker.copy(
                    storageKey = destinationKey,
                    mimeType = row.mimeType,
                    fileExt = row.fileExt,
                    fileSize = destination.length(),
                    sha256 = sha256Hex(destination),
                    updatedAt = System.currentTimeMillis(),
                ),
            )
            committed = true
            // The fill cache is keyed by the source's size and mtime, so every conversion it holds
            // for this sticker now describes the old picture. The next fill regenerates them.
            fills?.deleteAll(listOf(sticker.id))
            if (sticker.storageKey != null && sticker.storageKey != destinationKey) {
                images.deleteFile(listOf(sticker.storageKey))
            }
            dao.setStatus(id, OptimizationEntity.STATUS_APPLIED, null)
            images.deleteFile(listOf(optimizedKey))
            if (backup != null) runCatching { backup.delete() }
        } catch (cancelled: CancellationException) {
            rollBack(committed, backup, originalCopied, destination)
            runCatching { staged.delete() }
            throw cancelled
        } catch (error: Throwable) {
            rollBack(committed, backup, originalCopied, destination)
            runCatching { staged.delete() }
            throw error
        }
    }

    /**
     * Undoes the file half of a save that failed before the sticker row was written.
     *
     * A same-key save kept a copy of the original; it goes back over the destination. A different-key
     * save never touched the original, and the destination it created is removed because no row will
     * ever name it. After the row write ([committed]) nothing is touched: the user's retry finds the
     * save in a state it can finish, not a sticker whose file was swapped back under a row that says
     * otherwise.
     */
    private fun rollBack(committed: Boolean, backup: File?, copied: Boolean, destination: File) {
        if (committed) return
        if (backup != null) {
            if (copied && backup.isFile) {
                runCatching { moveIntoPlace(backup, destination) }
                    .onFailure {
                        Log.w(TAG, "could not restore the original over " + destination.name, it)
                    }
            } else {
                // Nothing was copied, so the destination still holds the original — leave it alone
                // and drop only the backup, which at this point can only be a partial copy.
                runCatching { backup.delete() }
            }
            return
        }
        // No backup means the destination was not the original: nothing names it now.
        runCatching { destination.delete() }
    }

    /**
     * Deletes one pending result. The row goes first so the list updates immediately; a file that
     * outlives its row is picked up by the next [prune].
     */
    private suspend fun discardOne(id: String) {
        val row = dao.findById(id) ?: error("优化记录不存在")
        if (row.status != OptimizationEntity.STATUS_PENDING) error("已经保存的优化结果不能放弃")
        dao.deleteByIds(listOf(id))
        images.deleteFile(listOf(row.optimizedKey))
    }

    /** Runs [action] per id, counting the ones that threw; a cancelled batch stays cancelled. */
    private suspend fun batch(ids: Collection<String>, action: suspend (String) -> Unit): BatchResult {
        var succeeded = 0
        var failed = 0
        for (id in ids) {
            try {
                action(id)
                succeeded++
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                failed++
                Log.w(TAG, "optimization result " + id + " failed: " + error.message, error)
            }
        }
        return BatchResult(succeeded, failed)
    }

    /**
     * Puts [source] at [destination], replacing it, then removes [source].
     *
     * `renameTo` is atomic where the filesystem allows it, which is what makes the finished bytes
     * appear all at once — a reader never sees half a file. Some filesystems refuse to rename over
     * an existing target, so the copy fallback keeps the operation correct there.
     */
    private fun moveIntoPlace(source: File, destination: File) {
        if (source.renameTo(destination)) return
        source.copyTo(destination, overwrite = true)
        source.delete()
    }

    private companion object {
        const val TAG = "MoemoOptimize"
    }
}

// I have nothing but my burger and I want nothing more
