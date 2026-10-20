package com.moemo.app.media.ocr

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * The OCR models as something that can be *downloaded* rather than shipped.
 *
 * The two ONNX graphs plus the character dictionary are ~21 MB — more than the rest of the app put
 * together — and they are only needed once there is something to recognise. So they live in internal
 * storage instead of the APK: [download] pulls them on first use and [delete] gives the space back.
 * Internal storage rather than a shared directory because nothing outside the app reads a model, and
 * it keeps the bytes out of the user-visible gallery of files they never asked for.
 *
 * Nothing here decides *when* to download: that is the container's call, because "first use" means
 * "an image is waiting to be recognised", which only it knows. What this class owns is the file
 * layout, the transfer, and the [state] the 资源 screen reads.
 *
 * A download is only ever *published* as a whole. Each file lands in a `.part` first and is renamed
 * into place at the end, so an interrupted attempt leaves either the previous complete set or
 * nothing — never a half-written graph that fails to load and is mistaken for "installed but
 * broken".
 */
class OcrModelStore(context: Context) {

    private val appContext = context.applicationContext

    /** Where the model lives: internal storage, outside the APK and outside backup. */
    val root: File = File(appContext.filesDir, "models/ocr")

    /** Every file that makes up the model, in the order it is fetched. */
    val files: List<ModelFile> = listOf(
        ModelFile(
            name = "文字检测",
            fileName = DET_FILE,
            url = "PP-OCRv5_mobile_det_onnx/resolve/main/inference.onnx",
            approxBytes = 4_826_518,
        ),
        ModelFile(
            name = "文字识别",
            fileName = REC_FILE,
            url = "PP-OCRv5_mobile_rec_onnx/resolve/main/inference.onnx",
            approxBytes = 16_534_782,
        ),
        ModelFile(
            name = "字符表",
            fileName = DICTIONARY_FILE,
            url = "PP-OCRv5_mobile_rec_onnx/resolve/main/inference.yml",
            approxBytes = 148_345,
        ),
    )

    /** One model file: what it is called, where it goes, and how big it is upstream today. */
    data class ModelFile(
        val name: String,
        /** Path relative to [root]. */
        val fileName: String,
        /** Path under a Hugging Face repository root, without the host. */
        val url: String,
        /** What the upstream file weighs today; the size shown before anything is fetched. */
        val approxBytes: Long,
    )

    /**
     * What the 资源 row shows.
     *
     * [Phase.READY] is reachable only once *every* file is on disk. That is why this is an explicit
     * phase rather than something re-derived from a file count on each read: the row has to be able
     * to say 已下载 or 未下载 without the two disagreeing mid-download.
     */
    enum class Phase {
        /** Nothing usable on disk. */
        MISSING,

        /** A transfer is running; [ModelState.received] of [ModelState.total] is down so far. */
        DOWNLOADING,

        /** Every file is present. */
        READY,

        /** The last attempt gave up. The leftovers are gone, so this still reads as 未下载. */
        FAILED,
    }

    /**
     * @param bytes size on disk when [Phase.READY] — what the row shows under the model name.
     * @param received how much of this attempt has landed, for the progress line.
     * @param total expected total for the progress line, from the catalogue.
     * @param error why the last attempt stopped, shown under the row instead of retrying silently.
     */
    data class ModelState(
        val phase: Phase,
        val bytes: Long = 0,
        val received: Long = 0,
        val total: Long = 0,
        val error: String? = null,
    ) {
        val downloaded: Boolean get() = phase == Phase.READY

        /** 0..100, or null while the total is still unknown (the server did not send a length). */
        val percent: Int?
            get() = if (total <= 0) null else ((received * 100) / total).toInt().coerceIn(0, 100)
    }

    private val _state = MutableStateFlow(ModelState(Phase.MISSING, total = expectedBytes()))
    val state: StateFlow<ModelState> = _state.asStateFlow()

    /**
     * Serialises transfers, so two callers racing for the same first-use download produce one
     * download instead of two writers into the same `.part` file.
     */
    private val downloadLock = Mutex()

    /** The coroutine currently fetching the model, so 资源 can stop it. Null when nothing is. */
    private var active: Job? = null

    /** 取消正在进行的下载。半截文件会被清掉，等同于从未下载过。 */
    fun cancelDownload() {
        active?.cancel()
    }

    /** The DB detector: finds *where* the text in a picture is. */
    val detectionModel: ModelFile get() = files.first { it.fileName == DET_FILE }

    /** The CRNN recogniser: turns each box of pixels into characters. */
    val recognitionModel: ModelFile get() = files.first { it.fileName == REC_FILE }

    /** The character table the recogniser scores its output against. */
    val characterDictionary: ModelFile get() = files.first { it.fileName == DICTIONARY_FILE }

    /** Resolves where [file] lives, whether or not it is there yet. */
    fun fileFor(file: ModelFile): File = File(root, file.fileName)

    /** True when every file is present — the condition OCR depends on. */
    fun isDownloaded(): Boolean = files.all { fileFor(it).isFile }

    /** Bytes the model occupies, or 0 when it is not installed. */
    fun sizeBytes(): Long = if (!isDownloaded()) 0 else files.sumOf { fileFor(it).length() }

    /** What the model is expected to weigh in total, for the size shown before it is downloaded. */
    fun expectedBytes(): Long = files.sumOf { it.approxBytes }

    /**
     * Fetches the model unless it is already here, and returns whether it ended up installed.
     *
     * Safe to call from anywhere and as often as needed: an installed model returns at once, and
     * concurrent callers queue on [downloadLock]. Failure is reported through [state] and returned
     * as false rather than thrown — a model that will not download has to degrade OCR, never crash
     * whatever happened to be the caller that needed it.
     */
    suspend fun download(): Boolean = downloadLock.withLock {
        // Remember who is downloading, so 资源 can cancel *this* transfer rather than guessing at a
        // job of its own. Set inside the lock on purpose: a caller still queued behind the current
        // transfer must not become the cancellation target for one it is not even running.
        val owner = coroutineContext.job
        active = owner
        try {
            transfer()
        } finally {
            if (active === owner) active = null
        }
    }

    /** The transfer proper, run with [downloadLock] already held. */
    private suspend fun transfer(): Boolean {
        if (isDownloaded()) {
            _state.value = ModelState(Phase.READY, bytes = sizeBytes(), total = expectedBytes())
            return true
        }
        if (!hasNetwork()) {
            _state.value = ModelState(Phase.FAILED, total = expectedBytes(), error = "当前没有网络连接")
            return false
        }

        root.mkdirs()
        _state.value = ModelState(Phase.DOWNLOADING, total = expectedBytes())
        return try {
            var received = 0L
            for (file in files) {
                received += fetchPart(file) { done ->
                    _state.value = ModelState(
                        phase = Phase.DOWNLOADING,
                        received = received + done,
                        total = expectedBytes(),
                    )
                }
            }
            _state.value = ModelState(Phase.READY, bytes = sizeBytes(), total = expectedBytes())
            true
        } catch (cancelled: CancellationException) {
            // Not a failure: the user pressed 取消. Drop the partial files so the state agrees with
            // the disk, then let the cancellation continue on its way.
            discardPartials()
            _state.value = ModelState(Phase.MISSING, total = expectedBytes())
            throw cancelled
        } catch (t: Throwable) {
            // Half a model is worse than none: drop the leftovers so the next attempt starts from
            // the same clean place this one did.
            discardPartials()
            _state.value = ModelState(
                phase = Phase.FAILED,
                total = expectedBytes(),
                error = t.message?.takeIf { it.isNotBlank() } ?: "下载失败",
            )
            false
        }
    }

    /**
     * Removes the model. Space is the only reason to, and the next recognition that needs it
     * downloads it again, so this is a storage action rather than an opt-out.
     */
    fun delete() {
        root.deleteRecursively()
        discardPartials()
        _state.value = ModelState(Phase.MISSING, total = expectedBytes())
    }

    /**
     * One file, one attempt per host.
     *
     * The mirror is not a nicety: huggingface.co is often unreachable from a mainland network, and
     * that is where this app is used. Each host is tried in turn, and a file is only accepted once
     * it is at least as large as the catalogue says — a captive-portal login page served with a 200
     * would otherwise be published as a model and only fail much later, with the UI already
     * claiming 已下载.
     */
    private suspend fun fetchPart(file: ModelFile, onProgress: (Long) -> Unit): Long =
        withContext(Dispatchers.IO) {
            val dest = fileFor(file)
            dest.parentFile?.mkdirs()
            val part = File(dest.parentFile, dest.name + ".part")

            var lastError: Throwable? = null
            for (host in HOSTS) {
                try {
                    download(host + "/" + file.url, part, onProgress)
                    if (part.length() < file.approxBytes) {
                        error("下载不完整（" + part.length() + " / " + file.approxBytes + " 字节）")
                    }
                    if (dest.exists() && !dest.delete()) error("无法覆盖旧文件")
                    if (!part.renameTo(dest)) error("无法写入 " + dest.name)
                    return@withContext part.length()
                } catch (cancelled: CancellationException) {
                    // The user pressed 取消. Falling through to the mirror here would restart a
                    // transfer they just stopped, so this is rethrown rather than treated as "that
                    // host did not work" — the caller clears the leftovers.
                    throw cancelled
                } catch (t: Throwable) {
                    lastError = t
                    part.delete()
                }
            }
            throw lastError ?: IllegalStateException("无法下载" + file.name)
        }

    /** Streams one URL into [target], reporting bytes as they land. */
    private fun download(url: String, target: File, onProgress: (Long) -> Unit) {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            // A generous read timeout rather than none: a 16 MB body over a slow link is idle for
            // long stretches between packets, and a tight one would throw away progress already
            // paid for, while an absent one would hang a dead socket indefinitely.
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Accept", "*/*")
            setRequestProperty("User-Agent", USER_AGENT)
        }
        try {
            val status = connection.responseCode
            if (status !in 200..299) error("HTTP " + status)

            connection.inputStream.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(BUFFER_BYTES)
                    var received = 0L
                    var reported = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        received += read
                        // Report in steps, not per read: a 16 MB body is thousands of reads, and
                        // republishing that often would recompose the screen far more often than a
                        // progress bar can draw.
                        if (received - reported >= PROGRESS_STEP) {
                            reported = received
                            onProgress(received)
                        }
                    }
                    onProgress(received)
                }
            }
        } finally {
            runCatching { connection.disconnect() }
        }
    }

    /** Whether the device can reach the internet right now. */
    private fun hasNetwork(): Boolean {
        val manager = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return true
        val active = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(active) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun discardPartials() {
        files.forEach { partialFor(it).delete() }
    }

    private fun partialFor(file: ModelFile): File {
        val dest = fileFor(file)
        return File(dest.parentFile, dest.name + ".part")
    }

    companion object {
        /** Paths inside the model directory. They mirror what the OCR engine asks for. */
        const val DET_FILE = "det/inference.onnx"
        const val REC_FILE = "rec/inference.onnx"
        const val DICTIONARY_FILE = "rec/inference.yml"

        /**
         * Tried in order: the origin first, then the widely used read-only mirror, which is what
         * makes this work on a network that cannot reach the origin.
         */
        private val HOSTS = listOf(
            "https://huggingface.co/PaddlePaddle",
            "https://hf-mirror.com/PaddlePaddle",
        )

        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 60_000
        private const val BUFFER_BYTES = 64 * 1024
        private const val PROGRESS_STEP = 256L * 1024L
        private const val USER_AGENT = "moemo-android"
    }
}
