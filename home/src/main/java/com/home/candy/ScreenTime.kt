package com.home.candy

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import java.util.Calendar

/**
 * Screen time per app from Android's own usage history (needs usage access, granted over adb).
 * Time counts from when an app's screen comes to the front until it leaves or the TV sleeps.
 */
/** [todayMs] in apps today; [onTodayMs] the TV switched on today (apps + home screen + screensaver). */
class ScreenTime(
    val todayMs: Long, val weekMs: Long, val top: List<Pair<String, Long>>, val onTodayMs: Long,
    /** Today per app, most used first. */
    val todayTop: List<Pair<String, Long>> = emptyList(),
) {
    /** On, but not in an app: home screen, menus, screensaver. */
    val idleTodayMs get() = (onTodayMs - todayMs).coerceAtLeast(0)


    companion object {
        private const val WEEK_MS = 7 * 24 * 60 * 60 * 1000L

        /** Blocking: call off the main thread. [apps] are the packages that count (the TV's real apps). */
        fun load(context: Context, apps: Set<String>): ScreenTime? {
            val usm = context.getSystemService(UsageStatsManager::class.java) ?: return null
            val now = System.currentTimeMillis()
            val midnight = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            val events = runCatching { usm.queryEvents(now - WEEK_MS, now) }.getOrNull() ?: return null

            val open = HashMap<String, Pair<String, Long>>()   // "pkg/class" -> (pkg, resumed at)
            val week = HashMap<String, Long>()
            var today = 0L
            val byApp = HashMap<String, Long>()
            fun close(key: String, end: Long) {
                val (pkg, start) = open.remove(key) ?: return
                if (pkg !in apps || end <= start) return
                week[pkg] = (week[pkg] ?: 0) + (end - start)
                if (end > midnight) {
                    val ms = end - maxOf(start, midnight)
                    today += ms
                    byApp[pkg] = (byApp[pkg] ?: 0) + ms
                }
            }

            var onSince = 0L
            var onToday = 0L
            fun screenOff(at: Long) {
                if (onSince > 0 && at > midnight) onToday += at - maxOf(onSince, midnight)
                onSince = 0
            }
            val e = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(e)
                val key = e.packageName + "/" + e.className
                when (e.eventType) {
                    UsageEvents.Event.ACTIVITY_RESUMED -> open[key] = e.packageName to e.timeStamp
                    UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED -> close(key, e.timeStamp)
                    // TV went to sleep or off: whatever was open stops counting.
                    UsageEvents.Event.SCREEN_NON_INTERACTIVE, UsageEvents.Event.DEVICE_SHUTDOWN -> {
                        open.keys.toList().forEach { close(it, e.timeStamp) }
                        screenOff(e.timeStamp)
                    }
                    UsageEvents.Event.SCREEN_INTERACTIVE -> if (onSince == 0L) onSince = e.timeStamp
                }
            }
            open.keys.toList().forEach { close(it, now) }
            screenOff(now)
            if (week.isEmpty()) return null
            val top = week.entries.sortedByDescending { it.value }.map { it.key to it.value }
            return ScreenTime(today, week.values.sum(), top, maxOf(onToday, today),
                byApp.entries.sortedByDescending { it.value }.map { it.key to it.value })
        }
    }
}
