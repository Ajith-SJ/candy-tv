package com.home.candy

import android.content.Context
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Turns the FRITZ!Box's running totals (counted since it last connected) into data used per day.
 * Each reading adds the growth since the previous one to the day it was taken; when the router
 * reconnects its counters restart, and the new count is taken as the growth. Readings come every
 * 30 s while Candy is open and about hourly otherwise (NetJob), so a day's figure is close, not exact.
 */
object NetLog {
    private const val DAYS_KEPT = 35
    /** v1 counted one bad reading as a whole week: start again. */
    private const val STORE = "netlog2"
    /** Faster than any home line (about 1.3 Gbit/s): growth beyond this is a bad reading. */
    private const val MAX_BYTES_PER_SEC = 160_000_000L
    private const val K_PREV = "prev"
    private const val K_DAYS = "days"
    private const val K_START = "start"

    class Day(val date: String, val down: Long, val up: Long)

    @Synchronized
    fun record(c: Context, t: NetInfo) {
        val prefs = c.getSharedPreferences(STORE, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val prev = prefs.getString(K_PREV, null)?.let { JSONObject(it) }
        val days = prefs.getString(K_DAYS, null)?.let { JSONObject(it) } ?: JSONObject()
        if (prev != null) {
            val restarted = t.uptimeSec < prev.getLong("uptime") || t.totalDown < prev.getLong("down")
            val dDown = if (restarted) minOf(t.totalDown, t.uptimeSec * MAX_BYTES_PER_SEC) else t.totalDown - prev.getLong("down")
            val dUp = if (restarted) minOf(t.totalUp, t.uptimeSec * MAX_BYTES_PER_SEC) else t.totalUp - prev.getLong("up")
            // More than the line could carry in the time since the last reading: a bad reading, skip it.
            val elapsed = ((now - prev.optLong("at", now)) / 1000).coerceAtLeast(60)
            if (dDown + dUp > elapsed * MAX_BYTES_PER_SEC) {
                prefs.edit().putString(K_PREV, prevJson(t, now)).apply()
                return
            }
            val key = day(now)
            val d = days.optJSONArray(key)
            days.put(key, org.json.JSONArray().put((d?.getLong(0) ?: 0) + dDown).put((d?.getLong(1) ?: 0) + dUp))
            val keys = days.keys().asSequence().sorted().toList()
            keys.take((keys.size - DAYS_KEPT).coerceAtLeast(0)).forEach { days.remove(it) }
        }
        prefs.edit()
            .putString(K_PREV, prevJson(t, now))
            .putString(K_DAYS, days.toString())
            .apply { if (!prefs.contains(K_START)) putLong(K_START, now) }
            .apply()
    }

    private fun prevJson(t: NetInfo, now: Long) =
        JSONObject().put("down", t.totalDown).put("up", t.totalUp).put("uptime", t.uptimeSec).put("at", now).toString()

    /** Newest last. */
    fun days(c: Context): List<Day> {
        val days = c.getSharedPreferences(STORE, Context.MODE_PRIVATE).getString(K_DAYS, null)?.let { JSONObject(it) }
            ?: return emptyList()
        return days.keys().asSequence().sorted().map { k ->
            val a = days.getJSONArray(k); Day(k, a.getLong(0), a.getLong(1))
        }.toList()
    }

    fun today(c: Context): Day? = days(c).lastOrNull { it.date == day(System.currentTimeMillis()) }

    /** When counting began, if that was today (so "today" is only part of the day). */
    fun startedToday(c: Context): Long? {
        val start = c.getSharedPreferences(STORE, Context.MODE_PRIVATE).getLong(K_START, 0)
        return start.takeIf { it > 0 && day(it) == day(System.currentTimeMillis()) }
    }

    fun day(t: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date(t))
}
