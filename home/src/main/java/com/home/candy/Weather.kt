package com.home.candy

import android.content.SharedPreferences
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.roundToInt

/**
 * Current weather from Open-Meteo (free, no key), cached for 30 minutes, for where the TV is:
 * the address you set, or Android's own estimate from nearby Wi-Fi (a VPN doesn't move it). Only the
 * rounded coordinates go to Open-Meteo.
 */
class Weather(private val context: android.content.Context, private val prefs: SharedPreferences) {

    /** "4°   ↑6° ↓1°   Köln", or null before the first fetch. */
    val text: String? get() = prefs.getString(K_TEXT, null)

    /** Line icon for the current conditions. */
    val icon: Int get() = icon(prefs.getInt(K_CODE, -1))

    fun invalidate() = prefs.edit().putLong(K_AT, 0).apply()

    val isStale get() = System.currentTimeMillis() - prefs.getLong(K_AT, 0) > REFRESH_MS

    /** Blocking: call off the main thread. */
    fun fetch() {
        // No location yet (location off, or first start): no weather rather than a guess.
        val (lat, lon, city) = place() ?: return
        val url = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
            "&current=temperature_2m,weather_code&daily=temperature_2m_max,temperature_2m_min&timezone=auto&forecast_days=1"
        runCatching {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 8000; c.readTimeout = 8000
            val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            val cur = o.getJSONObject("current")
            val daily = o.getJSONObject("daily")
            val t = cur.getDouble("temperature_2m").roundToInt()
            val hi = daily.getJSONArray("temperature_2m_max").getDouble(0).roundToInt()
            val lo = daily.getJSONArray("temperature_2m_min").getDouble(0).roundToInt()
            cur.getInt("weather_code") to "$t°   ↑$hi° ↓$lo°   $city".trimEnd()
        }.onSuccess { (code, text) ->
            prefs.edit().putString(K_TEXT, text).putInt(K_CODE, code).putLong(K_AT, System.currentTimeMillis()).apply()
        }
    }

    /** Home, rounded to about 1 km, and its town (also remembered for tidy stop names). */
    private fun place(): Triple<String, String, String>? {
        val loc = Place.here(context) ?: return null
        val city = runCatching {
            @Suppress("DEPRECATION")
            android.location.Geocoder(context, java.util.Locale.ENGLISH).getFromLocation(loc.latitude, loc.longitude, 1)
                ?.firstOrNull()?.let { it.locality ?: it.subAdminArea ?: it.adminArea }
        }.getOrNull().orEmpty()
        if (city.isNotEmpty()) Place.setTown(context, city)
        return Triple(String.format(java.util.Locale.ROOT, "%.2f", loc.latitude), String.format(java.util.Locale.ROOT, "%.2f", loc.longitude), city)
    }

    private fun icon(code: Int) = when (code) {
        0, 1 -> R.drawable.ic_sun
        2, 3 -> R.drawable.ic_cloud
        45, 48 -> R.drawable.ic_fog
        in 51..57 -> R.drawable.ic_drizzle
        in 61..67, in 80..82 -> R.drawable.ic_rain
        in 71..77, 85, 86 -> R.drawable.ic_snow
        in 95..99 -> R.drawable.ic_storm
        else -> R.drawable.ic_thermo
    }

    companion object {
        private const val REFRESH_MS = 30 * 60 * 1000L
        private const val K_TEXT = "weather_text3"
        private const val K_CODE = "weather_code"
        private const val K_AT = "weather_at3"
    }
}
