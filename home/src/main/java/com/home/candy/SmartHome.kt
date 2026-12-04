package com.home.candy

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.concurrent.Executors

/**
 * The home's smart devices, grouped by room. Reads each one's state locally (no cloud, no
 * account): a quick TCP/HTTP probe per device. Control is added per device once it's set up
 * (Tuya key for the lights, a one-time Allow for the LG TV and the soundbar).
 */
object SmartHome {
    enum class Kind(val icon: Int, val tint: Int) {
        LIGHT(R.drawable.ic_bulb, 0xFFFFE45C.toInt()),
        TV(R.drawable.ic_tv, 0xFF5CC8FF.toInt()),
        SPEAKER(R.drawable.ic_speaker, 0xFF5CC8FF.toInt()),
        HUB(R.drawable.ic_hub, 0xFF5CF2C8.toInt()),
    }

    enum class State { ON, OFF, STANDBY, PLAYING, UNKNOWN }

    /** A device the user placed in a room; identity is its hardware address (IP can change). */
    class Thing(val mac: String, val name: String, val room: String, val kind: Kind, val controllable: Boolean)

    class Status(val thing: Thing, val ip: String?, val state: State)

    private val pool = Executors.newFixedThreadPool(6)

    /**
     * The devices you placed in rooms. Kept on the TV only (never in the app), set once over adb:
     * adb shell am broadcast -n com.home.candy/.DeviceNameReceiver --es things
     *   '[{"mac":"AA:BB:CC:DD:EE:FF","name":"Kitchen light","room":"Kitchen","kind":"LIGHT","ip":"192.168.1.20"}]'
     * kind: LIGHT, TV, SPEAKER or HUB; "ip" is optional, a starting point until the router has
     * been reached once. Names set in the device list win.
     */
    fun things(c: Context): List<Thing> {
        val names = c.getSharedPreferences("device_names", Context.MODE_PRIVATE)
        val raw = c.getSharedPreferences("smart_home", Context.MODE_PRIVATE).getString("things", null) ?: return emptyList()
        val a = runCatching { org.json.JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val mac = o.optString("mac").uppercase().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val kind = runCatching { Kind.valueOf(o.optString("kind", "LIGHT")) }.getOrDefault(Kind.LIGHT)
            Thing(mac, names.getString(mac, null) ?: o.optString("name", mac), o.optString("room", "Home"), kind, false)
        }
    }

    fun setThings(c: Context, json: String) {
        org.json.JSONArray(json)   // only valid lists are kept
        c.getSharedPreferences("smart_home", Context.MODE_PRIVATE).edit().putString("things", json).apply()
    }

    /** Current IP for each known device, from the router's host list (keyed by MAC). Blocking. */
    /**
     * Hardware address -> network address, from the router's device list. Remembered, because
     * the router can't be reached at times (a VPN can block the home network): then the last
     * known address is used, or the "ip" given with the device (see things()).
     */
    private fun ips(c: Context): Map<String, String> {
        val cache = c.getSharedPreferences("smart_home_ips", Context.MODE_PRIVATE)
        val fresh = HomeNetwork.devices().orEmpty().associate { it.mac.uppercase() to it.ip }
        if (fresh.isNotEmpty()) cache.edit().apply { fresh.forEach { (m, ip) -> putString(m, ip) } }.apply()
        val hints = hints(c)
        return things(c).mapNotNull { t ->
            (fresh[t.mac] ?: cache.getString(t.mac, null) ?: hints[t.mac])?.let { t.mac to it }
        }.toMap()
    }

    private fun hints(c: Context): Map<String, String> {
        val raw = c.getSharedPreferences("smart_home", Context.MODE_PRIVATE).getString("things", null) ?: return emptyMap()
        val a = runCatching { org.json.JSONArray(raw) }.getOrNull() ?: return emptyMap()
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            o.optString("ip").takeIf { it.isNotEmpty() }?.let { o.optString("mac").uppercase() to it }
        }.toMap()
    }

    /** Probes every device in parallel and returns their states. Blocking. */
    fun scan(c: Context): List<Status> {
        val ips = ips(c)
        return things(c).map { t ->
            val ip = ips[t.mac.uppercase()]
            pool.submit<Status> { Status(t, ip, if (ip == null) State.OFF else probe(t.kind, ip)) }
        }.map { runCatching { it.get() }.getOrNull() ?: Status(things(c).first(), null, State.UNKNOWN) }
    }

    private fun probe(kind: Kind, ip: String): State = when (kind) {
        Kind.LIGHT -> if (reachable(ip, 6668)) State.ON else State.OFF        // Tuya: powered = light reachable
        Kind.TV -> if (reachable(ip, 3000)) State.ON else State.STANDBY        // LG webOS control port
        Kind.SPEAKER -> samsung(ip)
        Kind.HUB -> if (reachable(ip, 8009)) State.ON else State.OFF           // Google Cast port
    }

    private fun reachable(ip: String, port: Int): Boolean = runCatching {
        Socket().use { it.connect(InetSocketAddress(ip, port), 700); true }
    }.getOrDefault(false)

    /** Samsung Tizen: /api/v2/ reports PowerState (on / standby). */
    private fun samsung(ip: String): State = runCatching {
        val c = URL("http://$ip:8001/api/v2/").openConnection() as HttpURLConnection
        c.connectTimeout = 900; c.readTimeout = 900
        val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        when (o.optJSONObject("device")?.optString("PowerState")) {
            "on" -> State.ON
            "standby" -> State.STANDBY
            else -> State.ON
        }
    }.getOrDefault(State.OFF)
}
