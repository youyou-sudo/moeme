package com.moemo.app

import android.app.StatusBarManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.moemo.app.core.isShare
import com.moemo.app.core.sharedUris
import com.moemo.app.ui.nav.AppRoot
import com.moemo.app.ui.theme.MoemoTheme

class MainActivity : ComponentActivity() {

    private val container by lazy { (application as MoemoApp).container }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        // 分享启动：intent 必须在第一帧之前读走，因为接下来组合出来的书架屏会开始等待这次分享。
        // A restored instance is the *same* share being re-delivered (singleTask keeps the intent on
        // the activity), so reading only on a fresh create is what keeps a rotation from importing
        // the same picture a second time.
        if (savedInstanceState == null) takeSharedFiles(intent)

        container.restoreOverlayIfNeeded()
        maybeRequestTile()

        setContent {
            MoemoTheme(container) {
                AppRoot(container)
            }
        }
    }

    /**
     * 已经开着的 moemo 又收到一次分享。
     *
     * `singleTask` brings the running task forward and delivers the new share here instead of
     * creating a second instance, so this — not [onCreate] — is where most shares land.
     * [setIntent] keeps [getIntent] honest afterwards: the activity now *is* showing that share.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        takeSharedFiles(intent)
    }

    /**
     * Parks a share for the library to import.
     *
     * Guarded on [isShare] rather than on "did it carry any files", so that a share with nothing
     * attachable in it still reaches the UI and gets answered: with the filter opened up to every mime
     * type, a text-only share from a chat app is one the user can now pick moemo for, and it must not
     * look like the app simply ignored them. The launcher's own intent is what the guard keeps out.
     */
    private fun takeSharedFiles(intent: Intent?) {
        if (!isShare(intent)) return
        container.shareIntake.offer(sharedUris(intent))
    }

    override fun onStart() {
        super.onStart()
        container.foreground.onStart()
    }

    /** Feeds the interaction tracker so background decoding yields while the user is touching. */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        container.interactions.note()
        return super.dispatchTouchEvent(ev)
    }

    override fun onStop() {
        container.foreground.onStop()
        super.onStop()
    }

    /** Offers the Quick Settings tile once, on the first launch after install. */
    private fun maybeRequestTile() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (prefs.getBoolean(KEY_TILE_REQUESTED, false)) return
        val statusBarManager = getSystemService(StatusBarManager::class.java) ?: return
        prefs.edit().putBoolean(KEY_TILE_REQUESTED, true).apply()
        runCatching {
            statusBarManager.requestAddTileService(
                android.content.ComponentName(this, com.moemo.app.tile.MoemoTileService::class.java),
                getString(R.string.app_name),
                android.graphics.drawable.Icon.createWithResource(this, R.mipmap.ic_launcher),
                java.util.concurrent.Executors.newSingleThreadExecutor(),
                { /* result ignored */ },
            )
        }
    }

    private companion object {
        const val PREFS = "moemo_prefs"
        const val KEY_TILE_REQUESTED = "tile_add_requested"
    }
}
