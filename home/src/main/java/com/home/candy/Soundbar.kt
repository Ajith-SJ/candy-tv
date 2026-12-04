package com.home.candy

import android.content.Context
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * The soundbar's volume (e.g. a Samsung Q-series with Chromecast built in). The TV sends its
 * sound there over HDMI ARC, so neither the Chromecast nor the TV knows the level: the soundbar
 * does, and answers Google Cast's "status" question on the home network like it does for the
 * Google Home app. Read-only: Candy never changes the volume.
 */
object Soundbar {
    class Volume(val percent: Int, val muted: Boolean)

    private fun prefs(c: Context) = c.getSharedPreferences("soundbar", Context.MODE_PRIVATE)

    /** Blocking. The soundbar's volume, or null (none found, or asleep). */
    fun read(c: Context): Volume? {
        val ip = prefs(c).getString("ip", null) ?: find(c) ?: return null
        return status(ip) ?: run { prefs(c).edit().remove("ip").apply(); null }
    }

    /** A Cast device that calls itself a soundbar or speaker (mDNS), remembered. */
    private fun find(c: Context): String? {
        val words = Regex("soundbar|sound bar|speaker|q-series", RegexOption.IGNORE_CASE)
        val ip = Mdns.scan(c, listenMs = 2500).entries.firstOrNull { (_, i) ->
            words.containsMatchIn(i.model + " " + i.friendly + " " + i.name)
        }?.key ?: return null
        prefs(c).edit().putString("ip", ip).apply()
        return ip
    }

    /** Google Cast: CONNECT, then GET_STATUS; the answer has volume.level (0..1) and muted. */
    private fun status(ip: String): Volume? = runCatching {
        open(ip, 4000).use { s ->
            val inp = DataInputStream(s.inputStream)
            repeat(6) { volumeOf(next(inp))?.let { return@runCatching it } }
            null
        }
    }.getOrNull()

    /** Connected and asked for status (the soundbar answers, then reports every change by itself). */
    private fun open(ip: String, timeoutMs: Int): SSLSocket {
        // Cast devices use their own certificates: no web of trust on a home network.
        val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun getAcceptedIssuers() = arrayOf<X509Certificate>()
        })
        val ssl = SSLContext.getInstance("TLS").apply { init(null, trustAll, null) }
        val raw = Socket().apply { connect(InetSocketAddress(ip, 8009), 3000); soTimeout = timeoutMs }
        val s = ssl.socketFactory.createSocket(raw, ip, 8009, true) as SSLSocket
        val out = DataOutputStream(s.outputStream)
        send(out, "urn:x-cast:com.google.cast.tp.connection", """{"type":"CONNECT"}""")
        send(out, "urn:x-cast:com.google.cast.receiver", """{"type":"GET_STATUS","requestId":1}""")
        return s
    }

    private fun next(inp: DataInputStream): JSONObject? {
        val body = ByteArray(inp.readInt()).also { inp.readFully(it) }
        return payloadOf(body)?.let { runCatching { JSONObject(it) }.getOrNull() }
    }

    private fun volumeOf(p: JSONObject?): Volume? {
        if (p?.optString("type") != "RECEIVER_STATUS") return null
        val v = p.optJSONObject("status")?.optJSONObject("volume") ?: return null
        return Volume(Math.round(v.getDouble("level") * 100).toInt(), v.optBoolean("muted"))
    }

    /** Each watch() gets a number; an older loop sees a newer one and ends. */
    @Volatile private var generation = 0

    /**
     * Stays connected to the soundbar and calls [onChange] (on a background thread) the moment
     * its volume or mute changes, whoever changed it: the remote, the app, the TV. Reconnects
     * when the soundbar sleeps or the network drops. [stopWatching] ends it.
     */
    fun watch(c: Context, onChange: (Volume) -> Unit) {
        val mine = ++generation
        val watching = { generation == mine }
        Thread {
            var last: Volume? = null
            // Soundbar off or asleep: try again after 15 s, then less and less often (up to 2 min).
            var wait = 15_000L
            fun pause(ms: Long) = try { Thread.sleep(ms) } catch (_: InterruptedException) {}
            while (watching()) {
                val ip = prefs(c).getString("ip", null) ?: find(c)
                if (ip == null) { pause(wait); wait = minOf(wait * 2, 120_000L); continue }
                try {
                    open(ip, 4_000).use { s ->
                        val inp = DataInputStream(s.inputStream)
                        val out = DataOutputStream(s.outputStream)
                        var pingAt = System.currentTimeMillis()
                        wait = 15_000L
                        while (watching()) {
                            // Keep-alive: Cast drops senders that stay silent.
                            if (System.currentTimeMillis() - pingAt > 5000) {
                                send(out, "urn:x-cast:com.google.cast.tp.heartbeat", """{"type":"PING"}"""); pingAt = System.currentTimeMillis()
                            }
                            val p = try { next(inp) } catch (_: java.net.SocketTimeoutException) { continue }
                            if (p?.optString("type") == "PING") send(out, "urn:x-cast:com.google.cast.tp.heartbeat", """{"type":"PONG"}""")
                            val v = volumeOf(p) ?: continue
                            val prev = last
                            last = v
                            // The first answer is just where it is; tell only about changes.
                            if (prev != null && (prev.percent != v.percent || prev.muted != v.muted)) onChange(v)
                        }
                    }
                } catch (_: Exception) {
                    // Gone (asleep, or a new address from the router): find it again next time.
                    prefs(c).edit().remove("ip").apply()
                    last = null
                    pause(wait); wait = minOf(wait * 2, 120_000L)
                }
            }
        }.apply { isDaemon = true; name = "soundbar" }.start()
    }

    fun stopWatching() { generation++ }

    /** A CastMessage (protobuf), written by hand: version, source, destination, namespace, string payload. */
    private fun send(out: DataOutputStream, ns: String, json: String) {
        val b = java.io.ByteArrayOutputStream()
        fun varint(n0: Int) { var n = n0; while (true) { val x = n and 0x7f; n = n ushr 7; b.write(if (n != 0) x or 0x80 else x); if (n == 0) break } }
        fun str(field: Int, s: String) { val bytes = s.toByteArray(); b.write((field shl 3) or 2); varint(bytes.size); b.write(bytes) }
        b.write(0x08); b.write(0x00)
        str(2, "sender-0"); str(3, "receiver-0"); str(4, ns)
        b.write(0x28); b.write(0x00)
        str(6, json)
        out.writeInt(b.size()); out.write(b.toByteArray()); out.flush()
    }

    /** Field 6 (payload_utf8) of a CastMessage. */
    private fun payloadOf(body: ByteArray): String? {
        var i = 0
        fun varint(): Int { var v = 0; var sh = 0; while (true) { val x = body[i++].toInt() and 0xff; v = v or ((x and 0x7f) shl sh); sh += 7; if (x and 0x80 == 0) return v } }
        while (i < body.size) {
            val key = varint()
            when (key and 7) {
                0 -> varint()
                2 -> { val n = varint(); if (key ushr 3 == 6) return String(body, i, n); i += n }
                else -> return null
            }
        }
        return null
    }
}
