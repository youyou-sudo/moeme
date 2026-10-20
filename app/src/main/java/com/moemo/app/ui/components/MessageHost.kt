package com.moemo.app.ui.components

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** App-wide snackbar host, the native counterpart of the previous toast layer. */
class MessageHost(
    private val host: SnackbarHostState,
    private val scope: CoroutineScope,
) {
    fun show(message: String) {
        scope.launch { host.showSnackbar(message) }
    }
}

val LocalMessages = staticCompositionLocalOf<MessageHost> {
    error("MessageHost is not available outside AppRoot")
}
