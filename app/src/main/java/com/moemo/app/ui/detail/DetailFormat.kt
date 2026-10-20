package com.moemo.app.ui.detail

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Shown wherever a field has no value, so "missing" never reads as an empty row. */
internal const val UNSET = "—"

/**
 * Epoch millis as `2026-10-10 15:04` in the device's locale, or [UNSET].
 *
 * `SimpleDateFormat` rather than `java.time`: the app's minSdk is 24 and core library desugaring is
 * not enabled, so the platform time classes are the ones available.
 */
internal fun formatTimestamp(millis: Long?): String {
    if (millis == null || millis <= 0L) return UNSET
    return SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(millis))
}

/** Bytes as `0 B` / `12.3 KB` / `4.5 MB`, or [UNSET] when the size is not known. */
internal fun formatBytes(bytes: Long?): String {
    if (bytes == null || bytes < 0L) return UNSET
    if (bytes < 1024L) return "$bytes B"

    var value = bytes.toDouble() / 1024
    var unit = "KB"
    if (value >= 1024) {
        value /= 1024
        unit = "MB"
    }
    if (value >= 1024) {
        value /= 1024
        unit = "GB"
    }
    return String.format(Locale.getDefault(), "%.1f %s", value, unit)
}