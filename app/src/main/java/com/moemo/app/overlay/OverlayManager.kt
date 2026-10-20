package com.moemo.app.overlay

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import com.moemo.app.data.repo.SettingsRepository
import com.moemo.app.media.ImageStore
import com.moemo.app.media.MimeTypes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private const val TAG = "OverlayManager"

/** App-side control of the floating ball and window. */
class OverlayManager(
    private val context: Context,
    private val settings: SettingsRepository,
    private val images: ImageStore,
) {

    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(context)

    fun requestPermission() {
        if (!isSupported()) return
        val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    fun showBall() {
        Log.i(TAG, "showBall: canDrawOverlays=${canDrawOverlays()}")
        start(OverlayService.ACTION_SHOW_BALL)
    }

    fun showWindow() {
        start(OverlayService.ACTION_SHOW_WINDOW)
    }

    fun hide() {
        Log.i(TAG, "hide overlay")
        context.stopService(Intent(context, OverlayService::class.java))
    }

    fun isRunning(): Boolean = OverlayService.isRunning

    /** Copies a picked image into the app's own storage and remembers it. */
    suspend fun setBallImage(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        val mimeType = context.contentResolver.getType(uri)
        val ext = MimeTypes.extFrom(uri.lastPathSegment.orEmpty(), mimeType)
        val target = images.overlayBallFile(ext)
        target.parentFile?.mkdirs()
        runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            } ?: return@withContext false
        }.isSuccess.also { ok ->
            if (ok) settings.setBallImagePath(target.absolutePath)
        }
    }

    suspend fun clearBallImage() {
        withContext(Dispatchers.IO) {
            images.overlayBallDir().listFiles()?.forEach { file: File ->
                runCatching { file.delete() }
            }
            settings.setBallImagePath(null)
        }
    }

    private fun start(action: String) {
        val intent = Intent(context, OverlayService::class.java).setAction(action)
        runCatching { ContextCompat.startForegroundService(context, intent) }
            .onFailure { error -> Log.w(TAG, "cannot start overlay service", error) }
            .onSuccess { Log.i(TAG, "overlay service start requested: $action") }
    }
}
