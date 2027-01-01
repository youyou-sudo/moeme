package dev.moemo.overlay

import android.graphics.Color
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import com.longbridge.nsh.NshView
import org.json.JSONObject
import java.io.File

/**
 * The panel's content: the NshView, the host functions the overlay calls,
 * and the search-keyboard focus. The window itself belongs to
 * [PanelController]; this file only owns what is inside it.
 */
internal class PanelContent(
    private val service: FloatingService,
    private val windowManager: WindowManager,
    private val frame: PanelFrame,
    private val params: WindowManager.LayoutParams,
    private val onOpenMain: () -> Unit,
    private val onClose: () -> Unit,
) {
    private var nsh: NshView? = null

    fun ensure() {
        if (nsh != null) return
        val themed = ContextThemeWrapper(
            service,
            android.R.style.Theme_DeviceDefault_NoActionBar,
        )
        val view = NshView(themed)
        view.setStorageDirectory(File(service.filesDir, "nsh"))
        view.setErrorListener { Log.e(TAG, "nsh error: $it") }
        view.handle("panel_focus") { data, _ ->
            Log.i(TAG, "panel_focus=$data")
            setSearchFocus(data == true)
        }
        view.handle("panel_close") { _, _ ->
            Log.i(TAG, "panel_close")
            onClose()
        }
        view.handle("open_main") { _, _ ->
            Log.i(TAG, "open_main")
            onOpenMain()
        }
        view.handle("panel_theme") { data, _ ->
            val bg: Int?
            val fg: Int?
            val divider: Int?
            val accent: Int?
            when (data) {
                is Map<*, *> -> {
                    bg = parseColor(data["bg"])
                    fg = parseColor(data["fg"])
                    divider = parseColor(data["divider"])
                    accent = parseColor(data["accent"])
                }
                is JSONObject -> {
                    bg = parseColor(data.opt("bg"))
                    fg = parseColor(data.opt("fg"))
                    divider = parseColor(data.opt("divider"))
                    accent = parseColor(data.opt("accent"))
                }
                is String -> {
                    val obj = runCatching { JSONObject(data) }.getOrNull()
                    bg = parseColor(obj?.opt("bg"))
                    fg = parseColor(obj?.opt("fg"))
                    divider = parseColor(obj?.opt("divider"))
                    accent = parseColor(obj?.opt("accent"))
                }
                else -> {
                    bg = null
                    fg = null
                    divider = null
                    accent = null
                }
            }
            if (bg != null) {
                frame.post { frame.applyTheme(bg, fg, divider, accent) }
            }
        }
        if (!view.setParams(mapOf("surface" to "overlay"))) {
            Log.e(TAG, "setParams(surface=overlay) failed")
        }
        if (!view.loadAssetBundle("nsh")) {
            Log.e(TAG, "loadAssetBundle(nsh) failed")
        }
        nsh = view
        frame.attachNsh(view)
    }

    fun sendVisible(visible: Boolean) {
        nsh?.send("panel_visible", visible)
    }

    fun sendForegroundApp(appJson: String) {
        nsh?.send("foreground_app", appJson)
    }

    fun sendSettingsChanged(key: String, value: String) {
        nsh?.send("settings_changed", mapOf("key" to key, "value" to value))
    }

    fun sendBack() {
        val view = nsh
        if (view != null) {
            view.send("panel_back", true)
        } else {
            onClose()
        }
    }

    fun setSearchFocus(focused: Boolean) {
        val view = nsh ?: return
        Log.i(TAG, "setSearchFocus focused=$focused flags=${params.flags}")
        // Keep the overlay window focusable at all times so system back gestures reach
        // PanelFrame; toggle FLAG_ALT_FOCUSABLE_IM so the soft keyboard only attaches during search.
        val baseFlags = params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        val flags = if (focused) {
            baseFlags and WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM.inv()
        } else {
            baseFlags or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
        }
        if (flags != params.flags) {
            params.flags = flags
            params.softInputMode = if (focused) {
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
            } else {
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING or
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
            }
            if (frame.parent != null) {
                runCatching { windowManager.updateViewLayout(frame, params) }
            }
        }
        val imm = service.getSystemService(InputMethodManager::class.java)
        if (focused) {
            view.postDelayed({
                imm?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
            }, 80)
        } else {
            imm?.hideSoftInputFromWindow(view.windowToken, 0)
        }
    }

    private fun parseColor(raw: Any?): Int? {
        return when (raw) {
            is Number -> raw.toInt()
            is String -> {
                val s = raw.trim()
                if (s.isEmpty() || s == "null") return null
                parseCssHex(s) ?: runCatching { Color.parseColor(s) }.getOrNull() ?: parseRgb(s)
            }
            else -> null
        }
    }

    /**
     * Parses CSS hex colors (`#RGB`, `#RGBA`, `#RRGGBB`, `#RRGGBBAA`).
     * Crucial because `nsh-m3` emits CSS `#RRGGBBAA`, whereas Android's
     * `Color.parseColor` interprets 8-digit hex as `#AARRGGBB`.
     */
    private fun parseCssHex(value: String): Int? {
        if (!value.startsWith("#")) return null
        val hex = value.substring(1)
        return when (hex.length) {
            6 -> {
                val r = hex.substring(0, 2).toIntOrNull(16) ?: return null
                val g = hex.substring(2, 4).toIntOrNull(16) ?: return null
                val b = hex.substring(4, 6).toIntOrNull(16) ?: return null
                Color.rgb(r, g, b)
            }
            8 -> {
                val r = hex.substring(0, 2).toIntOrNull(16) ?: return null
                val g = hex.substring(2, 4).toIntOrNull(16) ?: return null
                val b = hex.substring(4, 6).toIntOrNull(16) ?: return null
                val a = hex.substring(6, 8).toIntOrNull(16) ?: return null
                Color.argb(a, r, g, b)
            }
            3 -> {
                val r = hex[0].digitToIntOrNull(16)?.times(17) ?: return null
                val g = hex[1].digitToIntOrNull(16)?.times(17) ?: return null
                val b = hex[2].digitToIntOrNull(16)?.times(17) ?: return null
                Color.rgb(r, g, b)
            }
            4 -> {
                val r = hex[0].digitToIntOrNull(16)?.times(17) ?: return null
                val g = hex[1].digitToIntOrNull(16)?.times(17) ?: return null
                val b = hex[2].digitToIntOrNull(16)?.times(17) ?: return null
                val a = hex[3].digitToIntOrNull(16)?.times(17) ?: return null
                Color.argb(a, r, g, b)
            }
            else -> null
        }
    }

    private fun parseRgb(value: String): Int? {
        val m = Regex("""^rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)(?:\s*,\s*([0-9.]+))?\s*\)$""")
            .matchEntire(value) ?: return null
        val r = m.groupValues[1].toIntOrNull()?.coerceIn(0, 255) ?: return null
        val g = m.groupValues[2].toIntOrNull()?.coerceIn(0, 255) ?: return null
        val b = m.groupValues[3].toIntOrNull()?.coerceIn(0, 255) ?: return null
        val a = m.groupValues[4].takeIf { it.isNotEmpty() }
            ?.toFloatOrNull()?.coerceIn(0f, 1f)?.let { (it * 255f).toInt() } ?: 255
        return Color.argb(a, r, g, b)
    }

    fun destroy() {
        nsh?.destroy()
        nsh = null
    }

    companion object {
        private const val TAG = "MoemoPanel"
    }
}
