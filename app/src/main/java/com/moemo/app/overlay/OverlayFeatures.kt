package com.moemo.app.overlay

import com.petterp.floatingx.core.feature.FxFeature
import com.petterp.floatingx.core.feature.FxFeatureScope
import com.petterp.floatingx.system.container.FxWindowContainer

/**
 * Makes the system window focusable while a Compose text field inside it is focused.
 *
 * FloatingX keeps system windows `FLAG_NOT_FOCUSABLE` so they never steal input from the app
 * below, and its built-in `keyboard(id)` helper targets an Android `EditText`. This window's
 * search field is Compose UI, so the flag is toggled from the field's focus state instead.
 */
class KeyboardFocusFeature : FxFeature {

    private var container: FxWindowContainer? = null

    override fun onAttach(scope: FxFeatureScope) {
        container = scope.container as? FxWindowContainer
    }

    override fun onDetach() {
        setFocusable(false)
        container = null
    }

    fun setFocusable(active: Boolean) {
        container?.setWindowFocusable(active)
    }
}
