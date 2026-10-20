package com.moemo.app.media.ocr

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.content.res.AssetManager
import android.util.Log
import java.io.InputStream

/**
 * Builds an [OcrEngine] from the PaddleOCR models, and only once they are actually here.
 *
 * The model is downloaded on first use and lives in internal storage ([OcrModelStore]), so this is
 * the seam between "the bytes have arrived" and "inference can run". It is deliberately quiet when
 * they have not: a model that has never been downloaded is the normal state of a fresh install, not
 * a failure, so OCR stays off and the app carries on.
 *
 * ONNX Runtime is handed *paths* rather than bytes. Reading the 16 MB recogniser into a `ByteArray`
 * first — all that `assets.open(...).readBytes()` can do — means holding a second copy of every
 * graph in memory during a pass on a phone with a few hundred MB to spare; from a file it maps what
 * it needs and reads the rest lazily.
 */
object PaddleOcr {

    /**
     * Assets layout, used only by a build that deliberately bundled the models. See
     * [createFromAssets] for why that path is still supported.
     */
    const val DET_ASSET = "models/ocr/" + OcrModelStore.DET_FILE
    const val REC_ASSET = "models/ocr/" + OcrModelStore.REC_FILE
    const val DICT_ASSET = "models/ocr/" + OcrModelStore.DICTIONARY_FILE

    /**
     * Loads the engine from the downloaded model, or returns null when it is not installed.
     *
     * Null covers three situations — never downloaded, a download that failed, and a model that is
     * present but will not load — and callers treat all three alike, which is why the specific
     * reason is logged here instead of returned.
     */
    fun create(context: Context, models: OcrModelStore): OcrEngine? {
        if (models.isDownloaded()) return fromFiles(models)

        Log.i(TAG, "OCR model not downloaded yet; OCR stays off")
        // A build that bundled the graphs still recognises text offline — see [createFromAssets].
        return createFromAssets(context)
    }

    /**
     * The same engine, from a model bundled into the APK instead of downloaded.
     *
     * This exists only for offline development. Dropping the graphs into
     * `app/src/debug/assets/models/ocr` before building (`scripts/download_ocr_models.sh`) still
     * works, so a machine that cannot reach the model host can exercise recognition without a
     * 21 MB detour first. Only debug builds see that source set; a release build returns null here
     * and [create] is the whole story.
     */
    fun createFromAssets(context: Context): OcrEngine? {
        val assets = context.assets
        if (!bundledInAssets(assets)) {
            Log.i(TAG, "OCR model not bundled in assets; OCR stays off")
            return null
        }

        var options: OrtSession.SessionOptions? = null
        var detSession: OrtSession? = null
        var recSession: OrtSession? = null
        try {
            val characters = RecDictionary.parse(assets.open(DICT_ASSET).bufferedReader().use { it.readText() })
            val environment = OrtEnvironment.getEnvironment()
            options = sessionOptions()
            detSession = assets.open(DET_ASSET).use { environment.createSession(it.readBytes(), options) }
            recSession = assets.open(REC_ASSET).use { environment.createSession(it.readBytes(), options) }
            Log.i(TAG, "OCR engine ready from assets (${characters.size} characters)")
            return PaddleOcrEngine.create(environment, detSession, recSession, characters)
        } catch (t: Throwable) {
            runCatching { detSession?.close() }
            runCatching { recSession?.close() }
            Log.w(TAG, "OCR engine init failed", t)
            return null
        } finally {
            runCatching { options?.close() }
        }
    }

    private fun fromFiles(models: OcrModelStore): OcrEngine? {
        var options: OrtSession.SessionOptions? = null
        var detSession: OrtSession? = null
        var recSession: OrtSession? = null
        try {
            val dictionary = models.fileFor(models.characterDictionary).readText()
            val characters = RecDictionary.parse(dictionary)
            val environment = OrtEnvironment.getEnvironment()
            options = sessionOptions()
            detSession = environment.createSession(models.fileFor(models.detectionModel).path, options)
            recSession = environment.createSession(models.fileFor(models.recognitionModel).path, options)
            Log.i(TAG, "OCR engine ready (${characters.size} characters)")
            return PaddleOcrEngine.create(environment, detSession, recSession, characters)
        } catch (t: Throwable) {
            runCatching { detSession?.close() }
            runCatching { recSession?.close() }
            Log.w(TAG, "OCR engine init failed", t)
            return null
        } finally {
            runCatching { options?.close() }
        }
    }

    private fun sessionOptions(): OrtSession.SessionOptions = OrtSession.SessionOptions().apply {
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
    }

    private fun bundledInAssets(assets: AssetManager): Boolean =
        opens(assets, DET_ASSET) && opens(assets, REC_ASSET) && opens(assets, DICT_ASSET)

    private fun opens(assets: AssetManager, path: String): Boolean =
        runCatching { assets.open(path).use(InputStream::close) }.isSuccess

    private const val TAG = "PaddleOcr"
}
