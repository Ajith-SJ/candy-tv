package com.home.candy

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Where home is. Either the address you set (exact), or Android's own estimate from nearby Wi-Fi
 * (the VPN doesn't move it; needs precise location, as approximate is shifted up to ~2 km).
 */
object Place {
    class Address(val label: String, val lat: Double, val lon: Double)

    fun here(c: Context): Location? = manual(c)?.let {
        Location("home").apply { latitude = it.lat; longitude = it.lon }
    } ?: automatic(c)

    /** The address you chose, or null for automatic. */
    fun manual(c: Context): Address? {
        val p = prefs(c)
        val label = p.getString("label", null) ?: return null
        return Address(label, p.getFloat("lat", 0f).toDouble(), p.getFloat("lon", 0f).toDouble())
    }

    fun set(c: Context, a: Address?) {
        val v = version(c) + 1
        prefs(c).edit().apply {
            if (a == null) remove("label").remove("lat").remove("lon")
            else putString("label", a.label).putFloat("lat", a.lat.toFloat()).putFloat("lon", a.lon.toFloat())
            putInt("version", v)
        }.apply()
    }

    /** Goes up whenever home or the walk distance changes, so screens know to look again. */
    fun version(c: Context) = prefs(c).getInt("version", 0)

    fun bump(c: Context) = prefs(c).edit().putInt("version", version(c) + 1).apply()

    private fun automatic(c: Context): Location? = runCatching {
        if (c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            c.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) return null
        val lm = c.getSystemService(LocationManager::class.java)
        lm.allProviders.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
    }.getOrNull()

    /** Addresses matching what you typed, from NRW's timetable service (it knows every house number). Blocking. */
    fun search(query: String): List<Address> = runCatching {
        val c = URL("https://efa.vrr.de/standard/XML_STOPFINDER_REQUEST?outputFormat=rapidJSON&type_sf=any" +
            "&name_sf=${URLEncoder.encode(query, "UTF-8")}&coordOutputFormat=WGS84%5BDD.DDDDD%5D").openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 10000
        val a = org.json.JSONObject(c.inputStream.bufferedReader().use { it.readText() }).optJSONArray("locations") ?: JSONArray()
        (0 until a.length()).map { a.getJSONObject(it) }
            .filter { it.optString("type") in setOf("singlehouse", "street", "address", "poi") && it.optJSONArray("coord") != null }
            .map { Address(it.optString("name"), it.getJSONArray("coord").getDouble(0), it.getJSONArray("coord").getDouble(1)) }
            .take(6)
    }.getOrDefault(emptyList())

    /** Home's town ("Köln"), from the weather's lookup: stop names drop it ("Köln Worringen" -> "Worringen"). */
    fun town(c: Context): String = prefs(c).getString("town", "").orEmpty()
    fun setTown(c: Context, t: String) = prefs(c).edit().putString("town", t).apply()

    private fun prefs(c: Context) = c.getSharedPreferences("home_place", Context.MODE_PRIVATE)
}
