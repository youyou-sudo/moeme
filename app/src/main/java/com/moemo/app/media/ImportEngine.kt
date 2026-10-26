package com.moemo.app.media

import android.content.Context
import com.moemo.app.core.buildSearchText
import com.moemo.app.data.db.StickerEntity
import com.moemo.app.data.repo.StickerRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.UUID

data class ImportProgress(val done: Int, val total: Int, val running: Boolean)

data class ImportOutcome(
    val added: Int,
    val duplicates: Int,
    val failed: Int,
    /** Ids of the stickers that were newly inserted, so follow-up passes can target just them. */
    val addedIds: List<String> = emptyList(),
    /** Per-file failure reasons, in import order, for diagnostics and user-facing detail. */
    val errors: List<String> = emptyList(),
)

/**
 * Turns picked files into stickers: copy once, hash while copying, canonicalise the container,
 * make a poster thumbnail, de-duplicate against what is already stored, then insert in batches.
 *
 * Canonicalising means an animated sticker is stored as WebM and a still one as WebP (see
 * [MediaConverter]). A file already in the right container is stored untouched, and one that cannot
 * be converted safely keeps its own bytes — the import still succeeds either way.
 */
class ImportEngine(
    private val context: Context,
    private val images: ImageStore,
    private val stickers: StickerRepository,
) {

    private val _progress = MutableStateFlow(ImportProgress(0, 0, running = false))
    val progress: StateFlow<ImportProgress> = _progress.asStateFlow()

    /**
     * Hashes of everything already in the library, so a second import of the same bytes is skipped.
     *
     * The set is only a cache of a cheap query; it is re-read at the start of every import rather
     * than kept for the life of the process (see [import]).
     */
    private val knownHashes = mutableSetOf<String>()
    private val hashMutex = Mutex()

    /** One import at a time: a refresh must not wipe the hashes a running import has already claimed. */
    private val importMutex = Mutex()

    suspend fun import(files: List<PickedFile>, categoryId: String? = null): ImportOutcome =
        importMutex.withLock { importLocked(files, categoryId) }

    private suspend fun importLocked(
        files: List<PickedFile>,
        categoryId: String?,
    ): ImportOutcome = withContext(Dispatchers.IO) {
        if (files.isEmpty()) return@withContext ImportOutcome(0, 0, 0)

        // Re-read instead of trusting what the last import left behind: once a sticker is deleted its
        // row and files are gone, so its hash must stop counting as a duplicate — otherwise picking
        // the same file again right after deleting it is refused with "1 个重复已跳过" for the rest of
        // the session. A failed read leaves the old set in place, so dedup degrades to its previous
        // behaviour instead of switching off. Hashes are claimed in [importOne] as the run proceeds,
        // which is what collapses the same file picked twice in one batch into a single sticker.
        runCatching { stickers.existingHashes() }.getOrNull()?.let { stored ->
            hashMutex.withLock {
                knownHashes.clear()
                knownHashes += stored
            }
        }

        _progress.value = ImportProgress(0, files.size, running = true)
        val baseTime = System.currentTimeMillis()
        val counters = Counters()
        val addedIds = mutableListOf<String>()
        val errors = mutableListOf<String>()
        val batch = mutableListOf<StickerEntity>()
        val batchMutex = Mutex()
        val semaphore = Semaphore(CONCURRENCY)

        coroutineScope {
            files.mapIndexed { index, file ->
                async {
                    semaphore.withPermit {
                        val result = runCatching { importOne(file, baseTime + index, categoryId) }
                            .getOrElse { OneResult.Failed(it.message ?: "无法读取文件") }
                        batchMutex.withLock {
                            when (result) {
                                is OneResult.Imported -> {
                                    counters.added++
                                    addedIds += result.entity.id
                                    batch += result.entity
                                    if (batch.size >= StickerRepository.INSERT_BATCH) {
                                        val chunk = batch.toList()
                                        batch.clear()
                                        stickers.addAll(chunk)
                                    }
                                }

                                OneResult.Duplicate -> counters.duplicates++
                                is OneResult.Failed -> {
                                    counters.failed++
                                    errors += result.reason
                                }
                            }
                            _progress.value = ImportProgress(counters.done.inc(), files.size, running = true)
                        }
                    }
                }
            }.awaitAll()
            batchMutex.withLock {
                if (batch.isNotEmpty()) {
                    stickers.addAll(batch.toList())
                    batch.clear()
                }
            }
        }

        _progress.value = ImportProgress(files.size, files.size, running = false)
        ImportOutcome(
            added = counters.added,
            duplicates = counters.duplicates,
            failed = counters.failed,
            addedIds = addedIds,
            errors = errors,
        )
    }

    private suspend fun importOne(file: PickedFile, createdAt: Long, categoryId: String?): OneResult {
        val id = UUID.randomUUID().toString()
        // One throw-away copy per file, in the cache rather than the library: it is what dedup hashes
        // and what the row is described from, so nothing lands under files/ until the bytes are known
        // to be new. Every exit path below deletes it.
        val temp = File(context.cacheDir, "import-$id")

        val copy = runCatching { copyAndHash(file, temp) }.getOrElse {
            temp.delete()
            return OneResult.Failed("无法复制文件")
        }

        val hash = copy.sha256
        if (hash != null) {
            val fresh = hashMutex.withLock { knownHashes.add(hash) }
            if (!fresh) {
                temp.delete()
                return OneResult.Duplicate
            }
        }

        try {
            val declared = file.mimeType ?: MimeTypes.fromExtension(file.name)
            // Nothing is converted: the file keeps its own container, so the extension the row stores
            // is decided from the bytes and the name, and the copy below is the last move this file
            // makes before it is in the library.
            val stored = MediaConverter.convert(temp, declared, file.name)
            val storageKey = images.stickerKey(id, stored.extension)
            val destination = images.file(storageKey)
            runCatching { stored.writeTo(destination) }.getOrElse {
                destination.delete()
                return OneResult.Failed("无法写入文件")
            }

            val title = file.name.substringBeforeLast('.').ifBlank { "未命名" }
            val entity = StickerEntity(
                id = id,
                title = title,
                originalFilename = file.name,
                storageKey = storageKey,
                thumbnailKey = createThumbnail(stored, id, destination),
                animatedKey = null,
                mimeType = stored.mimeType,
                fileExt = stored.extension,
                fileSize = destination.length(),
                width = stored.width,
                height = stored.height,
                isAnimated = stored.animated,
                frameCount = stored.frameCount,
                durationMs = stored.durationMs,
                sha256 = hash,
                tags = emptyList(),
                categoryId = categoryId,
                searchText = buildSearchText(title, emptyList()),
                isFavorite = false,
                useCount = 0,
                lastUsedAt = null,
                source = "local",
                createdAt = createdAt,
                updatedAt = null,
            )
            return OneResult.Imported(entity)
        } finally {
            temp.delete()
        }
    }

    /**
     * The poster the grid shows while an animation is paused.
     *
     * This is the only pixel work an import still does, and it is deliberately the cheap kind: one
     * subsampled decode and one small WebP. A GIF's first frame comes out of `BitmapFactory` as a
     * still, a WebM's does not (the platform has no still VP9 reader) so that one goes through the
     * native decoder — the same rule [ThumbnailBackfill] applies to the sweep.
     */
    private fun createThumbnail(stored: ImportMedia, id: String, source: File): String? {
        // BitmapFactory cannot decode SVG, so those keep their original until something renders it.
        if (MimeTypes.isSvg(stored.mimeType)) return null
        val key = images.thumbnailKey(id)
        val target = images.file(key)
        val created = if (MimeTypes.isWebm(stored.mimeType)) {
            decodeFirstFrame(source, stored.mimeType)?.let {
                Thumbnailer.createFromRgba(it.rgba, it.width, it.height, target) != null
            } ?: false
        } else {
            Thumbnailer.create(source, target) != null
        }
        return if (created) key else null
    }

    private fun copyAndHash(file: PickedFile, destination: File): CopyResult {
        val digest = MessageDigest.getInstance("SHA-256")
        val resolver = context.contentResolver
        val input = resolver.openInputStream(file.uri) ?: error("cannot open ${file.uri}")
        var size = 0L
        input.use { source ->
            destination.outputStream().use { sink ->
                val buffer = ByteArray(DEFAULT_BUFFER)
                while (true) {
                    val read = source.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                    sink.write(buffer, 0, read)
                    size += read
                }
            }
        }
        return CopyResult(size = size, sha256 = digest.hex())
    }

    private sealed interface OneResult {
        data class Imported(val entity: StickerEntity) : OneResult
        data object Duplicate : OneResult
        data class Failed(val reason: String) : OneResult
    }

    private data class CopyResult(val size: Long, val sha256: String?)

    private class Counters {
        var done = 0
        var added = 0
        var duplicates = 0
        var failed = 0
    }

    companion object {
        // I have nothing but my burger and I want nothing more

        /**
         * Files converted at the same time.
         *
         * Concurrency is where an import gets its parallelism, not the encoder: one sticker's VP9
         * streams are single-threaded on purpose (see the native init_encoder), because these frames
         * are too small to fill a frame's worth of worker threads. Measured on a OnePlus 8 Pro for a
         * batch of ten 512px 50-frame GIFs: 1 file at a time 7.1s, 4 at a time 3.0s, 6 at a time
         * 2.6s, 8 at a time 2.8s. Six is the knee on an 8-core phone; eight starts losing to memory
         * and scheduler contention.
         */
        const val CONCURRENCY = 6
    }
}