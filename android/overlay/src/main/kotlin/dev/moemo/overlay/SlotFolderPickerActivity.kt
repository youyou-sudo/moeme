package dev.moemo.overlay

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import java.util.concurrent.CompletableFuture

/**
 * Transparent trampoline Activity that launches Android's SAF `ACTION_OPEN_DOCUMENT_TREE`
 * folder picker, persists read/write URI permissions across restarts, and returns the
 * real tree `content://` URI without copying files into app cache.
 */
class SlotFolderPickerActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            // Re-created after process death; nothing is waiting on this instance.
            finish()
            return
        }
        try {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
                )
            }
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_PICK_TREE)
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to launch ACTION_OPEN_DOCUMENT_TREE: ${t.message}")
            completePending("")
            finish()
        }
    }

    @Deprecated("Uses standard Activity.onActivityResult to avoid AndroidX Activity dependency")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PICK_TREE) return
        val treeUri = if (resultCode == RESULT_OK) data?.data else null
        if (treeUri != null) {
            try {
                val flags = (data?.flags ?: 0) and
                    (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                val takeFlags = if (flags != 0) {
                    flags
                } else {
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                }
                contentResolver.takePersistableUriPermission(treeUri, takeFlags)
            } catch (t: Throwable) {
                Log.w(TAG, "takePersistableUriPermission failed: ${t.message}")
            }
            completePending(treeUri.toString())
        } else {
            completePending("")
        }
        finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) {
            completePending("")
        }
    }

    companion object {
        private const val TAG = "SlotFolderPicker"
        private const val REQ_PICK_TREE = 41092

        private val lock = Any()
        private var pending: CompletableFuture<String>? = null

        private fun completePending(value: String) {
            val f = synchronized(lock) {
                val cur = pending
                pending = null
                cur
            }
            f?.complete(value)
        }

        fun pick(context: Context): String {
            val future = CompletableFuture<String>()
            synchronized(lock) {
                pending?.complete("")
                pending = future
            }
            val intent = Intent(context, SlotFolderPickerActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(intent)
            } catch (t: Throwable) {
                Log.w(TAG, "startActivity failed: ${t.message}")
                completePending("")
                return ""
            }
            return try {
                future.get()
            } catch (_: Throwable) {
                ""
            }
        }
    }
}
