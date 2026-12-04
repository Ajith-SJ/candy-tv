package com.home.candy

import android.accessibilityservice.AccessibilityService

/** What other parts of Candy ask of the always-running helper (HomeKeyService). */
object CandyService {
    /** Puts the TV to sleep, like the remote's power button (the TV follows over HDMI-CEC). */
    fun sleep() {
        HomeKeyService.instance?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
    }

    /** Candy's own screens call this from onResume (true) and onPause (false). */
    /** A Candy screen is up: remembered for the helper when it (re)starts later, e.g. after an update. */
    @Volatile var screenOpen = false
        private set

    fun ownScreen(open: Boolean) {
        screenOpen = open
        HomeKeyService.instance?.let { s -> android.os.Handler(android.os.Looper.getMainLooper()).post { s.ownClock = open; s.refreshClock() } }
    }

    fun refreshClock() {
        HomeKeyService.instance?.let { s -> android.os.Handler(android.os.Looper.getMainLooper()).post { s.refreshClock() } }
    }
}
