package com.home.candy

import android.content.Context

/** Candy's own settings (Candy settings screen). */
class CandyPrefs(c: Context) {
    private val p = c.getSharedPreferences("candy_settings", Context.MODE_PRIVATE)

    /** Small clock in the corner over other apps: [CLOCK_REMOTE] (default), [CLOCK_ALWAYS] or [CLOCK_OFF]. */
    var clockMode: Int
        get() = p.getInt("clock_mode", if (p.getBoolean("clock_overlay", true)) CLOCK_REMOTE else CLOCK_OFF)
        set(v) = p.edit().putInt("clock_mode", v).apply()

    /** 0 = faint, 1 = soft, 2 = clear. */
    var clockLevel: Int
        get() = p.getInt("clock_level", 1)
        set(v) = p.edit().putInt("clock_level", v).apply()

    val clockAlpha get() = floatArrayOf(0.35f, 0.6f, 0.9f)[clockLevel.coerceIn(0, 2)]

    /** Reminders at 21:00 (gentle), 23:00 and 00:00. */
    var bedtime: Boolean
        get() = p.getBoolean("bedtime", true)
        set(v) = p.edit().putBoolean("bedtime", v).apply()

    /** At 00:00, turn the TV off after a minute unless cancelled. */
    var bedtimeOff: Boolean
        get() = p.getBoolean("bedtime_off", true)
        set(v) = p.edit().putBoolean("bedtime_off", v).apply()

    companion object {
        val LEVELS = arrayOf("Faint", "Soft", "Clear")
        const val CLOCK_OFF = 0
        const val CLOCK_REMOTE = 1
        const val CLOCK_ALWAYS = 2
        val CLOCK_MODES = arrayOf("Off", "When using the remote", "Always")
    }
}
