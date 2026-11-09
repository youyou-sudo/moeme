package com.moemo.app

import android.app.ActivityManager
import android.app.StatusBarManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import com.moemo.app.core.isShare
import com.moemo.app.core.sharedUris
import com.moemo.app.ui.nav.AppRoot
import com.moemo.app.ui.theme.MoemoTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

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
        followRecentsPrivacy()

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
        // 最近使用 is ordered by a snapshot of `last_used_at`; settle it as the app goes away too, so
        // the order is already current even if the process is reclaimed before the tab is opened
        // again. This is a flush, not the source of truth: opening the tab takes the same snapshot,
        // so a missed run cannot lose the usage order.
        container.applicationScope.launch { container.stickers.commitRecentOrder() }
        super.onStop()
    }

    /**
     * 设置 → 隐私的「隐藏后台」：把 moemo 的任务从最近任务列表里摘掉。
     *
     * The flag lives on the *task*, not on the app or the activity, so it is stamped again on every
     * launch — a task outlives the process the system reclaimed, and its flag is not part of the
     * setting it came from. It is collected rather than read once because the switch is flipped while
     * this activity is still on screen, and it has to be in place before the user leaves it.
     *
     * The task is taken as the app's only one rather than looked up by id: `singleTask` brings the
     * running task forward instead of starting a second, and 分享 reaches this same activity through
     * an alias, so [ActivityManager.getAppTasks] has nothing else in it.
     */
    private fun followRecentsPrivacy() {
        lifecycleScope.launch {
            container.settings.hideFromRecents
                .distinctUntilChanged()
                .collect { hidden ->
                    val task = runCatching {
                        getSystemService(ActivityManager::class.java)?.appTasks?.firstOrNull()
                    }.getOrNull() ?: return@collect
                    runCatching { task.setExcludeFromRecents(hidden) }
                }
        }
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

// I have nothing but my burger and I want nothing more
