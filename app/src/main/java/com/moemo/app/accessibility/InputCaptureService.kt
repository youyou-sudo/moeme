package com.moemo.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.text.InputType
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Watches the focused editable field of whatever app is in front and mirrors its text into
 * [CurrentInput]. The floating ball reads that text on long-press to recommend stickers.
 *
 * It is deliberately narrow: it only ever reads the *text* of a focused `EditText`, and never
 * clicks, scrolls or types anywhere. Password fields, the app's own UI and anything the system
 * marks as sensitive are ignored, and the text is kept in memory only — never written to disk or
 * sent anywhere.
 */
class InputCaptureService : AccessibilityService() {

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        when (event?.eventType) {
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_FOCUSED,
            AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            -> capture()

            AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED -> CurrentInput.clear()

            // Everything else (clicks, scrolls, announcements, ...) cannot change the focused text.
            else -> Unit
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        CurrentInput.clear()
        super.onDestroy()
    }

    /**
     * Reads the currently focused editable field, or clears the holder when there is none. Routing
     * through the active window (rather than `event.source`) keeps the value correct across apps and
     * survives events whose source node has already been recycled.
     */
    private fun capture() {
        val root = rootInActiveWindow
        if (root == null) {
            CurrentInput.clear()
            return
        }
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val text = focused?.let { readableText(it) }
        CurrentInput.update(text.orEmpty())
    }

    /** The field's text when it is a safe, editable, non-password field; null otherwise. */
    private fun readableText(node: AccessibilityNodeInfo): String? {
        if (node.isPassword) return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && node.isAccessibilityDataSensitive) {
            return null
        }
        if (!node.isEditable) return null
        if (node.packageName == packageName) return null
        if (!isFreeText(node.inputType)) return null
        return node.text?.toString()
    }

    /** Rejects numeric/phone/date fields, accepting only free-text input. */
    private fun isFreeText(inputType: Int): Boolean {
        if (inputType == InputType.TYPE_NULL) return false
        return inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT
    }
}
