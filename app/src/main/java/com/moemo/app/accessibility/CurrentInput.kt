package com.moemo.app.accessibility

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.accessibilityservice.AccessibilityServiceInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Latest text the user has typed into an editable field, kept up to date by
 * [InputCaptureService] and read when the floating ball is long-pressed.
 *
 * It is a process-wide holder rather than a service binding: the overlay service and the
 * accessibility service live in the same process, so a singleton is the simplest channel between
 * them. Only the most recent non-secret input is kept; nothing is persisted or uploaded.
 */
object CurrentInput {

    private val _text = MutableStateFlow("")

    /** The focused editable field's text, or the empty string when there is none. */
    val text: StateFlow<String> = _text.asStateFlow()

    fun update(value: String) {
        val trimmed = value.trim()
        if (_text.value != trimmed) _text.value = trimmed
    }

    fun clear() {
        if (_text.value.isNotEmpty()) _text.value = ""
    }
}

/** Whether the user has switched on [InputCaptureService] in system accessibility settings. */
object InputCaptureStatus {

    fun isEnabled(context: Context): Boolean {
        val expected = ComponentName(context, InputCaptureService::class.java)
        val manager = context.getSystemService(AccessibilityManager::class.java) ?: return false
        return manager
            .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { info ->
                val service = info.resolveInfo?.serviceInfo ?: return@any false
                service.packageName == expected.packageName && service.name == expected.className
            }
    }

    /** Opens the system accessibility settings page where the service can be switched on. */
    fun openSettings(context: Context) {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }
}
