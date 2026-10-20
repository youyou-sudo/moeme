package com.moemo.app.tile

import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.moemo.app.R
import com.moemo.app.overlay.OverlayService

/**
 * Quick Settings tile for the floating sticker window.
 *
 * A tap toggles the overlay: off goes straight to the window (not just the ball), on takes every
 * surface away. The tile owns the state it paints instead of reading the service back after the
 * tap — see [render].
 */
class MoemoTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        render(OverlayService.isRunning)
    }

    override fun onClick() {
        super.onClick()
        if (!Settings.canDrawOverlays(this)) {
            val permissionIntent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startActivityAndCollapse(
                    android.app.PendingIntent.getActivity(
                        this,
                        0,
                        permissionIntent,
                        android.app.PendingIntent.FLAG_IMMUTABLE,
                    ),
                )
            } else {
                @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
                startActivityAndCollapse(permissionIntent)
            }
            Toast.makeText(this, getString(R.string.overlay_permission_required), Toast.LENGTH_SHORT).show()
            render(false)
            return
        }

        val toggle = overlayTileToggle(OverlayService.isRunning)
        val started = runCatching {
            ContextCompat.startForegroundService(
                this,
                Intent(this, OverlayService::class.java).setAction(toggle.action),
            )
        }.isSuccess
        // Starting and stopping the service are both asynchronous, so OverlayService.isRunning still
        // holds the state this tap came from. Reading it back here painted the tile with the state
        // the user had just left, so the tile looked like it had not accepted the tap at all.
        render(if (started) toggle.activeAfter else OverlayService.isRunning)
    }

    /** Paints the tile; [active] is what the user should see, not a re-read of the service. */
    private fun render(active: Boolean) {
        qsTile?.let { tile ->
            tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            tile.label = getString(R.string.app_name)
            tile.icon = Icon.createWithResource(this, R.mipmap.ic_launcher)
            tile.updateTile()
        }
    }
}
