package com.home.candy

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import java.util.Calendar

/**
 * Bedtime: at 21:00 a gentle nudge, at 23:00 a firm one, from 23:40 a quiet countdown in the
 * corner (HomeKeyService), at 00:00 "enough for today" and the TV turns itself off a minute later
 * unless you cancel. Only when the TV is actually on.
 */
object Bedtime {
    /** 21:00, 23:00, midnight, and the start of the countdown. */
    private val TIMES = listOf(21 to 0, 23 to 0, 0 to 0, 23 to 40)
    private const val COUNTDOWN_MS = 20 * 60 * 1000L

    /** Time left to midnight while the countdown runs (the last 20 minutes), otherwise null. */
    fun countdownLeftMs(c: Context? = null): Long? {
        if (c != null && !CandyPrefs(c).bedtime) return null
        val now = System.currentTimeMillis()
        val midnight = Calendar.getInstance().apply {
            add(Calendar.DAY_OF_YEAR, 1)
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val left = midnight - now
        return left.takeIf { it in 1..COUNTDOWN_MS }
    }

    /** (Re)sets all three for their next occurrence. Safe to call often. */
    fun schedule(c: Context) {
        val am = c.getSystemService(AlarmManager::class.java)
        TIMES.forEachIndexed { i, (h, m) ->
            am.cancel(pending(c, i))
            if (!CandyPrefs(c).bedtime) return@forEachIndexed
            val at = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_YEAR, 1)
            }.timeInMillis
            Alarms.at(am, at, pending(c, i))
        }
    }

    private fun pending(c: Context, i: Int) = PendingIntent.getBroadcast(
        c, 100 + i, Intent(c, Receiver::class.java).putExtra("which", i),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    class Receiver : BroadcastReceiver() {
        override fun onReceive(c0: Context, intent: Intent) {
            val c = c0.applicationContext
            schedule(c)   // tomorrow's
            if (!CandyPrefs(c).bedtime || !c.getSystemService(PowerManager::class.java).isInteractive) return
            when (intent.getIntExtra("which", 0)) {
                3 -> CandyService.refreshClock()   // the countdown chip starts
                0 -> Overlay.show(c, Overlay.Kind.BEDTIME, "It's 21:00",
                    "A good time to pick the last episode for tonight", listOf(Overlay.Action("OK") {}), timeoutMs = 30_000)
                1 -> Overlay.show(c, Overlay.Kind.BEDTIME, "It's 23:00: time to stop for today",
                    "Finish what you're watching and get some sleep", listOf(Overlay.Action("OK") {}), timeoutMs = 60_000)
                else -> if (CandyPrefs(c).bedtimeOff) {
                    Overlay.show(c, Overlay.Kind.BEDTIME, "It's midnight: enough for today",
                        "Candy turns the TV off in 1 minute",
                        listOf(Overlay.Action("Turn off now") { CandyService.sleep() }, Overlay.Action("Not tonight") {}),
                        timeoutMs = 60_000, onTimeout = { CandyService.sleep() })
                } else {
                    Overlay.show(c, Overlay.Kind.BEDTIME, "It's midnight: enough for today",
                        "Time to turn the TV off", listOf(Overlay.Action("OK") {}), timeoutMs = 60_000)
                }
            }
        }
    }
}
