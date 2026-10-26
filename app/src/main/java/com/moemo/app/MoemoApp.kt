package com.moemo.app

import android.app.Application
import android.content.Context
import com.moemo.app.core.EnrichmentProgress
import com.moemo.app.core.ForegroundTracker
import com.moemo.app.core.InteractionTracker
import com.moemo.app.core.ShareIntake
import com.moemo.app.data.db.MoemoDatabase
import com.moemo.app.data.migration.LegacyImporter
import com.moemo.app.data.repo.CategoryRepository
import com.moemo.app.data.repo.SettingsRepository
import com.moemo.app.data.repo.StickerRepository
import com.moemo.app.media.FolderScanner
import com.moemo.app.media.ImageStore
import com.moemo.app.media.ImportEngine
import com.moemo.app.media.MetadataBackfill
import com.moemo.app.media.SaveCoordinator
import com.moemo.app.media.StickerExporter
import com.moemo.app.media.ThumbnailBackfill
import com.moemo.app.media.TranscodeBackfill
import com.moemo.app.media.ocr.OcrBackfill
import com.moemo.app.media.ocr.OcrEngineProvider
import com.moemo.app.media.ocr.OcrModelStore
import com.moemo.app.overlay.OverlayBallState
import com.moemo.app.overlay.OverlayManager
import com.moemo.app.overlay.OverlayWindowState
import com.moemo.app.overlay.RecommendBubbleState
import com.moemo.app.overlay.StickerPreviewState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MoemoApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.startup()
    }
}

class AppContainer(context: Context) {

    val context: Context = context.applicationContext

    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val foreground = ForegroundTracker()

    val interactions = InteractionTracker()

    /**
     * Images another app shared into moemo, waiting for the library screen to import them.
     *
     * Container-scoped rather than activity-scoped because the share that *starts* the app is read by
     * [MainActivity] before there is any UI to hand it to; see [ShareIntake].
     */
    val shareIntake = ShareIntake()

    val settings = SettingsRepository(context)

    val images = ImageStore(context)

    val database: MoemoDatabase by lazy { MoemoDatabase.build(context) }

    val stickers: StickerRepository by lazy { StickerRepository(database, images) }

    val categories: CategoryRepository by lazy { CategoryRepository(database) }

    val legacyImporter: LegacyImporter by lazy { LegacyImporter(context, database, settings, images) }

    val folderScanner: FolderScanner by lazy { FolderScanner(context) }

    val importEngine: ImportEngine by lazy { ImportEngine(context, images, stickers) }

    val exporter: StickerExporter by lazy { StickerExporter(context, images) }

    val saveCoordinator: SaveCoordinator by lazy { SaveCoordinator(exporter, settings) }

    val metadataBackfill: MetadataBackfill by lazy { MetadataBackfill(images, stickers) }

    val thumbnailBackfill: ThumbnailBackfill by lazy {
        ThumbnailBackfill(images, stickers, interactions)
    }

    val transcodeBackfill: TranscodeBackfill by lazy {
        TranscodeBackfill(images, stickers, foreground, interactions, settings)
    }

    /**
     * The OCR model, downloaded on first use instead of shipped inside the APK.
     *
     * `设置 → 资源` shows whether it is here and how much space it takes.
     */
    val ocrModels: OcrModelStore by lazy { OcrModelStore(context) }

    /** Built lazily, and rebuilt whenever the model itself changes: see [ensureOcrModels]. */
    val ocrEngine: OcrEngineProvider by lazy { OcrEngineProvider(context, ocrModels) }

    val ocrBackfill: OcrBackfill by lazy {
        OcrBackfill(images, stickers, interactions, engine = { ocrEngine.get() })
    }

    /**
     * Progress of the on-device OCR pass. Exposed so the UI can say "still working" instead of
     * looking idle while search is catching up on text.
     */
    val enrichment: StateFlow<EnrichmentProgress> by lazy {
        combine(
            ocrBackfill.progress.pending,
            ocrBackfill.progress.running,
        ) { ocrPending, ocrRunning ->
            EnrichmentProgress(
                ocrPending = ocrPending,
                running = ocrRunning,
            )
        }.stateIn(applicationScope, SharingStarted.Eagerly, EnrichmentProgress())
    }

    val overlay: OverlayManager by lazy { OverlayManager(context, settings, images) }

    /**
     * State of the floating sticker window that must survive the window being closed and reopened
     * (search query, selection, grid scroll). Creating the window fresh every time would drop it.
     */
    val overlayWindow: OverlayWindowState = OverlayWindowState()

    /**
     * Whether the floating ball is docked half off a screen edge. Written by the overlay service,
     * read by the ball's Compose content to fade it while docked.
     */
    val overlayBall: OverlayBallState = OverlayBallState()

    /**
     * The sticker the long-press preview layer is showing. Owned here because the layer is a window
     * of its own, installed by the service and re-pointed from the window's content.
     */
    val stickerPreview: StickerPreviewState = StickerPreviewState()

    /**
     * State of the long-press recommendation bubble: the captured input and the ball's screen rect.
     * Owned here so the bubble window (installed once) can be re-pointed on every long-press.
     */
    val recommendBubble: RecommendBubbleState = RecommendBubbleState()

    fun startup() {
        applicationScope.launch {
            legacyImporter.runIfNeeded()
            // Posters first: they are what the grid shows, and a missing one costs a decode of the
            // full-size original every time its tile scrolls into view.
            thumbnailBackfill.run()
            metadataBackfill.run()
            // Recognise text in whatever has not been scanned yet, fetching the model on the way
            // when this is the first thing that actually needs it.
            startOcrPass()
        }
        applicationScope.launch { transcodeBackfill.run() }
    }

    /**
     * 首次使用：把识别模型拉到本机，然后跑一遍待识别的图。
     *
     * "First use" means there is an image that has never been recognised, not merely that the app
     * started: a fresh install with an empty library would otherwise spend 21 MB on a model with
     * nothing to feed it. So the download is gated on work actually being pending.
     *
     * A failed download is not an error here. It lands in [ocrModels]'s state as 未下载 plus a reason,
     * `设置 → 资源` offers the retry, and OCR stays off — the same state the app was in before this
     * feature existed.
     */
    suspend fun ensureOcrModels() {
        if (ocrModels.isDownloaded()) return

        val pending = runCatching { stickers.countMissingOcr() }.getOrDefault(0)
        if (pending <= 0) return
        if (!ocrModels.download()) return

        // The bytes changed underneath the provider; without this it would go on serving the
        // "no model" answer it cached before the transfer started.
        ocrEngine.invalidate()
    }

    /**
     * 「资源」里的「下载」。
     *
     * On the application scope rather than the caller's, so walking away from 资源 mid-transfer does
     * not throw away what is already down — and so the library can start recognising the moment the
     * last file lands, which is presumably why the user pressed it.
     */
    fun downloadOcrModels() {
        if (ocrModels.state.value.phase == OcrModelStore.Phase.DOWNLOADING) return
        applicationScope.launch {
            if (ocrModels.download()) {
                ocrEngine.invalidate()
                ocrBackfill.run()
            }
        }
    }

    /** 启动时的识别流程：先保证模型在场，再扫一遍全部待识别的图。 */
    private fun startOcrPass() {
        applicationScope.launch {
            ensureOcrModels()
            ocrBackfill.run()
        }
    }

    /**
     * 释放模型占用的空间（`设置 → 资源` 里的「删除」）。
     *
     * The sessions are closed first: ONNX Runtime maps the graphs it was handed, so deleting them
     * under a live engine risks the next inference reading a file that is no longer there.
     */
    fun deleteOcrModels() {
        ocrEngine.invalidate()
        ocrModels.delete()
    }

    /** Brings the floating ball back after a restart when the user left it enabled. */
    fun restoreOverlayIfNeeded() {
        applicationScope.launch {
            val overlaySettings = settings.overlay.first()
            if (overlaySettings.enabled && overlay.canDrawOverlays()) {
                overlay.showBall()
            }
        }
    }

}
