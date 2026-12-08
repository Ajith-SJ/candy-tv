package com.home.candy

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import org.json.JSONObject
import kotlin.math.ceil

/**
 * The one departure you plan to catch, and when to leave home for it: the live departure time
 * minus the walk (straight-line distance × 1.3 for real streets, at 75 m a minute) and 2 minutes
 * spare. Two reminders pop up over whatever is playing (PlanReceiver): 5 minutes before leaving
 * and at leave time, each re-checking the live times first.
 */
object Plan {
    const val SPARE_MIN = 2
    const val HEADS_UP_MIN = 5

    class Trip(
        val stopId: String, val stopName: String, val metres: Int,
        val line: String, val product: String, val destination: String, val platform: String,
        val planned: Long, var expected: Long?, var cancelled: Boolean,
        /** You pressed "I'm leaving": no more reminders, and it counts as caught. */
        var leaving: Boolean = false,
        /** It left and you were still home. */
        var missed: Boolean = false,
    ) {
        val departs get() = expected ?: planned
        val walkMin get() = walkMin(metres)
        /** "bus", "train" or "tram", for Candy's wording. */
        val noun get() = DepartureRows.mode(product).noun
        val icon get() = DepartureRows.mode(product).icon
        /** Epoch seconds to leave home. */
        val leaveAt get() = departs - (walkMin + SPARE_MIN) * 60L

        fun matches(d: Departures.Dep) = d.line == line && d.planned.epochSecond == planned

        fun toJson(): String = JSONObject().put("stopId", stopId).put("stopName", stopName).put("metres", metres)
            .put("line", line).put("product", product).put("destination", destination).put("platform", platform)
            .put("planned", planned).put("expected", expected ?: -1).put("cancelled", cancelled).put("leaving", leaving).put("missed", missed).toString()
    }

    fun walkMin(metres: Int) = ceil(metres * 1.3 / 75).toInt().coerceAtLeast(1)

    fun from(stop: Departures.Stop, d: Departures.Dep) = Trip(
        stop.id, stop.name, stop.metres, d.line, d.product, d.destination, d.platform,
        d.planned.epochSecond, d.expected?.epochSecond, d.cancelled,
    )

    fun get(c: Context): Trip? {
        val raw = prefs(c).getString("trip", null) ?: return null
        val o = JSONObject(raw)
        val t = Trip(o.getString("stopId"), o.getString("stopName"), o.getInt("metres"), o.getString("line"),
            o.getString("product"), o.getString("destination"), o.getString("platform"), o.getLong("planned"),
            o.getLong("expected").takeIf { it > 0 }, o.getBoolean("cancelled"), o.optBoolean("leaving"), o.optBoolean("missed"))
        // Long gone: forget it.
        if (System.currentTimeMillis() / 1000 > t.departs + 10 * 60) { clear(c); return null }
        return t
    }

    fun set(c: Context, t: Trip) {
        prefs(c).edit().putString("trip", t.toJson()).apply()
        schedule(c, t)
        TripBanner.refresh()
    }

    fun update(c: Context, t: Trip) {
        prefs(c).edit().putString("trip", t.toJson()).apply()
        TripBanner.refresh()
    }

    fun clear(c: Context) {
        prefs(c).edit().remove("trip").apply()
        TripBanner.refresh()
        val am = c.getSystemService(AlarmManager::class.java)
        listOf(STAGE_HEADS_UP, STAGE_LEAVE, STAGE_CHECK).forEach { am.cancel(pending(c, it)) }
    }

    /** (Re)sets both reminders from the trip's current leave time; ones already past are skipped. */
    fun schedule(c: Context, t: Trip) {
        val am = c.getSystemService(AlarmManager::class.java)
        val now = System.currentTimeMillis()
        for ((stage, at) in listOf(
            STAGE_HEADS_UP to (t.leaveAt - HEADS_UP_MIN * 60L) * 1000,
            STAGE_LEAVE to t.leaveAt * 1000,
            STAGE_CHECK to (t.departs + 30L) * 1000,
        )) {
            am.cancel(pending(c, stage))
            if (at > now) Alarms.at(am, at, pending(c, stage))
        }
    }

    const val STAGE_HEADS_UP = 1
    const val STAGE_LEAVE = 2
    /** When it departs: did you go? (your phone left the Wi-Fi, "I'm leaving", or the TV went off) */
    const val STAGE_CHECK = 3

    private fun pending(c: Context, stage: Int) = PendingIntent.getBroadcast(
        c, stage, Intent(c, PlanReceiver::class.java).putExtra("stage", stage),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun prefs(c: Context) = c.getSharedPreferences("plan", Context.MODE_PRIVATE)
}
