package com.home.candy

/** Logging for builds made for testing (debuggable); release builds stay quiet. */
object Debug {
    @Volatile var enabled = false

    fun log(tag: String, message: String) {
        if (enabled) android.util.Log.i(tag, message)
    }
}
