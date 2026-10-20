package com.moemo.app.core

import java.util.concurrent.atomic.AtomicLong

/** Last time the user touched anything; background work stays out of the way while it is recent. */
class InteractionTracker {

    private val last = AtomicLong(0)

    fun note() {
        last.set(System.currentTimeMillis())
    }

    fun idleMs(): Long {
        val value = last.get()
        if (value == 0L) return Long.MAX_VALUE
        return System.currentTimeMillis() - value
    }
}

/** Whether any activity is currently in the foreground. */
class ForegroundTracker {

    @Volatile
    var isForeground: Boolean = false
        private set

    fun onStart() {
        isForeground = true
    }

    fun onStop() {
        isForeground = false
    }
}
