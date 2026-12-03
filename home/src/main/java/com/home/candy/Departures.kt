package com.home.candy

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant

/**
 * Live departures from stops near home, from NRW's public timetable service (VRR's EFA, the same
 * data as the station boards: S-Bahn, trains, Stadtbahn and buses, with real-time delays).
 * No key or account. Only the TV's rounded location (to find nearby stops) and stop IDs are sent.
 */
object Departures {
    private const val EFA = "https://efa.vrr.de/standard/"

    class Stop(val id: String, val name: String, val metres: Int)

    class Dep(
        val planned: Instant, val expected: Instant?, val cancelled: Boolean,
        val line: String, val product: String, val destination: String, val platform: String,
    ) {
        /** Minutes late, from real-time data; null when the service has no live data for it. */
        val delayMin: Int? get() = expected?.let { ((it.epochSecond - planned.epochSecond) / 60).toInt() }
        val time: Instant get() = expected ?: planned
    }

    /** Walking distance for "stops near home": 350 m, or 500 m if switched on the board. */
    fun radius(c: Context) = c.getSharedPreferences("departures", Context.MODE_PRIVATE).getInt("radius", 350)
    fun setRadius(c: Context, m: Int) {
        c.getSharedPreferences("departures", Context.MODE_PRIVATE).edit().putInt("radius", m).apply()
        Place.bump(c)
    }

    /** Stops within [radius] metres, train stations ("(S)", "Bf") first, then nearest. Blocking. */
    fun nearby(lat: Double, lon: Double, radius: Int): List<Stop> = runCatching {
        // Rounded to ~100 m: enough to find the nearest stops.
        val coord = enc("%.3f:%.3f:WGS84[DD.DDDDD]".format(java.util.Locale.ROOT, lon, lat))
        val o = get("XML_COORD_REQUEST?outputFormat=rapidJSON&coord=$coord&coordOutputFormat=WGS84%5BDD.DDDDD%5D" +
            "&type_1=STOP&radius_1=$radius&inclFilter=1&max=12")
        val a = o.optJSONArray("locations") ?: return@runCatching emptyList()
        (0 until a.length()).map { a.getJSONObject(it) }.map {
            Stop(it.getString("id"), it.optString("name"), it.optJSONObject("properties")?.optInt("distance") ?: 0)
        }.filter { it.metres <= radius }.sortedWith(compareBy({ !isStation(it.name) }, { it.metres }))
    }.getOrDefault(emptyList())

    /** The next departures from [stopId], soonest first. Blocking. */
    fun next(stopId: String, limit: Int = 12): List<Dep>? = runCatching {
        val o = get("XML_DM_REQUEST?outputFormat=rapidJSON&type_dm=stop&name_dm=${enc(stopId)}&mode=direct" +
            "&useRealtime=1&limit=$limit&depType=stopEvents&includeCompleteStopSeq=0")
        val a = o.optJSONArray("stopEvents") ?: return@runCatching emptyList()
        (0 until a.length()).map { a.getJSONObject(it) }.mapNotNull { e ->
            val t = e.optJSONObject("transportation") ?: return@mapNotNull null
            val props = e.optJSONObject("location")?.optJSONObject("properties")
            Dep(
                planned = Instant.parse(e.getString("departureTimePlanned")),
                expected = e.optString("departureTimeEstimated").takeIf { it.isNotEmpty() }?.let { Instant.parse(it) },
                cancelled = e.optBoolean("isCancelled"),
                line = t.optString("number").ifEmpty { t.optString("disassembledName") }.replace("S ", "S"),
                product = t.optJSONObject("product")?.optString("name").orEmpty(),
                destination = t.optJSONObject("destination")?.optString("name").orEmpty(),
                platform = props?.optString("platform")?.ifEmpty { props.optString("plannedPlatformName") }.orEmpty(),
            )
        }.sortedBy { it.time }
    }.getOrNull()

    /** Stop chosen with ◀ ▶ on the full-screen board, remembered. */
    fun chosen(c: Context): String? = c.getSharedPreferences("departures", Context.MODE_PRIVATE).getString("stop", null)
    fun choose(c: Context, id: String) = c.getSharedPreferences("departures", Context.MODE_PRIVATE).edit().putString("stop", id).apply()

    private fun isStation(name: String) = Regex("\\(S\\)|\\bBf\\b|Bahnhof|Hbf").containsMatchIn(name)

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun get(path: String): JSONObject {
        val c = URL(EFA + path).openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 10000
        return JSONObject(c.inputStream.bufferedReader().use { it.readText() })
    }
}
