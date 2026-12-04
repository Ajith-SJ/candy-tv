package com.home.candy

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper

/**
 * Two timers from the home screen's shortcuts. A kitchen timer rings over whatever is playing.
 * A sleep timer warns a minute before, then pauses playback and turns the TV off unless you
 * keep it on. Both survive Candy closing (Android's alarms) and are put back on every Home.
 */
object Timers {
    const val TIMER = 0
    const val SLEEP = 1
    /** The sleep timer's one-minute warning. */
    private const val WARN = 2

    private fun prefs(c: Context) = c.getSharedPreferences("timers", Context.MODE_PRIVATE)

    /** When it ends (epoch ms), or null when it isn't running. */
    fun endsAt(c: Context, kind: Int): Long? =
        prefs(c).getLong("at$kind", 0).takeIf { it > System.currentTimeMillis() }

    fun minutes(c: Context, kind: Int) = prefs(c).getInt("min$kind", 0)

    fun start(c: Context, kind: Int, minutes: Int) {
        val at = System.currentTimeMillis() + minutes * 60_000L
        prefs(c).edit().putLong("at$kind", at).putInt("min$kind", minutes).apply()
        schedule(c, kind, at)
        CandyService.refreshClock()
    }

    /** Adds time to a running timer (or starts one that just ended). */
    fun extend(c: Context, kind: Int, minutes: Int) {
        val at = (endsAt(c, kind) ?: System.currentTimeMillis()) + minutes * 60_000L
        prefs(c).edit().putLong("at$kind", at).putInt("min$kind", minutes(c, kind) + minutes).apply()
        schedule(c, kind, at)
        CandyService.refreshClock()
    }

    fun cancel(c: Context, kind: Int) {
        prefs(c).edit().remove("at$kind").apply()
        val am = c.getSystemService(AlarmManager::class.java)
        am.cancel(pending(c, kind))
        if (kind == SLEEP) am.cancel(pending(c, WARN))
        CandyService.refreshClock()
    }

    /** Android drops alarms when the TV restarts: put back running ones. */
    fun restore(c: Context) = listOf(TIMER, SLEEP).forEach { k -> endsAt(c, k)?.let { schedule(c, k, it) } }

    private fun schedule(c: Context, kind: Int, at: Long) {
        val am = c.getSystemService(AlarmManager::class.java)
        Alarms.at(am, at, pending(c, kind))
        if (kind == SLEEP) {
            am.cancel(pending(c, WARN))
            if (at - System.currentTimeMillis() > 90_000) Alarms.at(am, at - 60_000, pending(c, WARN))
        }
    }

    private fun pending(c: Context, which: Int) = PendingIntent.getBroadcast(
        c, 200 + which, Intent(c, Receiver::class.java).putExtra("which", which),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /** "12 min left", "under a minute". */
    fun left(c: Context, kind: Int): String? {
        val ms = (endsAt(c, kind) ?: return null) - System.currentTimeMillis()
        val m = Math.ceil(ms / 60_000.0).toInt()
        return when {
            ms < 60_000 -> "under a minute"
            m < 60 -> "$m min left"
            else -> "${m / 60} h ${m % 60} min left"
        }
    }

    private fun ring() {
        val tone = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 90) }.getOrNull() ?: return
        val main = Handler(Looper.getMainLooper())
        repeat(3) { i -> main.postDelayed({ tone.startTone(ToneGenerator.TONE_PROP_BEEP2, 300) }, i * 600L) }
        main.postDelayed({ tone.release() }, 2500)
    }

    class Receiver : BroadcastReceiver() {
        override fun onReceive(c0: Context, intent: Intent) {
            val c = c0.applicationContext
            when (intent.getIntExtra("which", TIMER)) {
                TIMER -> {
                    val min = minutes(c, TIMER)
                    prefs(c).edit().remove("at$TIMER").apply()
                    CandyService.refreshClock()
                    ring()
                    Overlay.show(c, Overlay.Kind.TIMER, "Time's up", if (min > 0) "Your $min-minute timer has finished" else "Your timer has finished",
                        listOf(Overlay.Action("OK") {}, Overlay.Action("5 more minutes") { start(c, TIMER, 5) }),
                        timeoutMs = 120_000)
                }
                WARN -> if (endsAt(c, SLEEP) != null) {
                    Overlay.show(c, Overlay.Kind.SLEEP, "Sleep timer: 1 minute left",
                        "Then Candy pauses playback and turns the TV off",
                        listOf(Overlay.Action("15 more minutes") { extend(c, SLEEP, 15) }, Overlay.Action("Cancel timer") { cancel(c, SLEEP) }),
                        timeoutMs = 50_000)
                }
                SLEEP -> {
                    prefs(c).edit().remove("at$SLEEP").apply()
                    CandyService.refreshClock()
                    NowPlaying.pauseAll(c)
                    Overlay.show(c, Overlay.Kind.SLEEP, "Good night", "Paused. The TV turns off in 30 seconds",
                        listOf(Overlay.Action("Turn off now") { CandyService.sleep() }, Overlay.Action("Keep the TV on") {}),
                        timeoutMs = 30_000, onTimeout = { CandyService.sleep() })
                }
            }
        }
    }
}
