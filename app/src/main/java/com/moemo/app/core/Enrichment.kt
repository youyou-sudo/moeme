package com.moemo.app.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Progress of the background passes that make search complete.
 *
 * Only the on-device OCR pass contributes: it writes the text recognised in each image into
 * `ocr_text`, which local search matches on. There is no AI/embedding pass any more. The pass runs
 * quietly after an import and on launch, so without this the app would look idle while search is
 * still catching up.
 */
data class EnrichmentProgress(
    val ocrPending: Int = 0,
    val running: Boolean = false,
) {
    val pending: Int get() = ocrPending

    /** True while there is still work, so the UI can show what the app is busy with. */
    val active: Boolean get() = running || pending > 0
}

/** Per-pass counter a backfill writes; the container combines the passes into [EnrichmentProgress]. */
class BackfillCounter {

    private val _pending = MutableStateFlow(0)
    val pending: StateFlow<Int> = _pending.asStateFlow()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    fun setPending(value: Int) {
        _pending.value = value.coerceAtLeast(0)
    }

    fun setRunning(value: Boolean) {
        _running.value = value
    }
}
