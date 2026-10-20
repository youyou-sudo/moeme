package com.moemo.app.media.ocr

import android.content.Context
import android.util.Log

/**
 * Hands out one [OcrEngine] and keeps it alive across passes.
 *
 * Loading the model is not cheap — two ONNX sessions, tens of megabytes resident — so the engine is
 * built once and reused. That creates the one case this class exists for: the model is no longer a
 * fixed input, because it arrives (and can be removed) while the app is running. The provider
 * therefore caches both outcomes, including *failure*, and re-reads the disk only after
 * [invalidate].
 *
 * Caching the failures is deliberate. Without it, every call while the model is absent would try to
 * build sessions that cannot exist, and [OcrBackfill] asks for an engine on every batch; with it, a
 * model that has not been downloaded costs one lookup.
 */
class OcrEngineProvider(
    private val context: Context,
    private val models: OcrModelStore,
) {

    private var engine: OcrEngine? = null

    /** Whether the current disk state has already been tried; false means "ask again". */
    private var resolved = false

    /** The engine for the model that is on disk right now, or null when there is none to load. */
    @Synchronized
    fun get(): OcrEngine? {
        if (resolved) return engine
        resolved = true
        engine = PaddleOcr.create(context, models)
        return engine
    }

    /**
     * Closes the sessions and forgets them, so the next [get] loads whatever is on disk now.
     *
     * Called when the model finishes downloading, and before it is deleted — ONNX Runtime maps the
     * graphs it was handed, so removing a file it still holds is a way to turn "free this space" into
     * a crash inside the next inference.
     */
    @Synchronized
    fun invalidate() {
        val closing = engine
        engine = null
        resolved = false
        runCatching { closing?.close() }
            .onFailure { Log.w("OcrEngineProvider", "closing the OCR engine failed", it) }
    }
}
