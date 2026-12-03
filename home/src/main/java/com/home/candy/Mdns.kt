package com.home.candy

import android.content.Context
import android.net.wifi.WifiManager
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.MulticastSocket
import java.net.SocketTimeoutException

/**
 * Asks the home network who's there over mDNS (Bonjour / Google Cast), the way phones find
 * speakers and TVs. Devices that are awake answer with their own name and model, e.g. a Nest
 * Hub says md=Google Nest Hub, fn=Bedroom. Returns what each IP said about itself.
 */
object Mdns {
    class Info(var friendly: String = "", var model: String = "", var maker: String = "") {
        /** The name the owner gave the device, from its AirPlay / Apple service announcements. */
        var name = ""
        internal var modelRank = 0
        internal var nameRank = 0
    }

    private val TYPES = listOf(
        "_googlecast._tcp", "_device-info._tcp", "_airplay._tcp", "_companion-link._tcp", "_raop._tcp",
        "_spotify-connect._tcp", "_hap._tcp", "_ipp._tcp", "_androidtvremote2._tcp", "_hue._tcp",
    )

    /** Blocking, about [listenMs]. [ips] are also asked directly: some devices only answer that way. */
    fun scan(c: Context, ips: List<String> = emptyList(), listenMs: Long = 3500): Map<String, Info> {
        val out = HashMap<String, Info>()
        val wifi = c.applicationContext.getSystemService(WifiManager::class.java)
        val lock = wifi?.createMulticastLock("candy-mdns")?.apply { setReferenceCounted(false); acquire() }
        try {
            MulticastSocket().use { s ->
                s.soTimeout = 400
                val q = query()
                s.send(DatagramPacket(q, q.size, InetAddress.getByName("224.0.0.251"), 5353))
                for (ip in ips) runCatching { s.send(DatagramPacket(q, q.size, InetAddress.getByName(ip), 5353)) }
                val end = System.currentTimeMillis() + listenMs
                val buf = ByteArray(9000)
                while (System.currentTimeMillis() < end) {
                    val p = DatagramPacket(buf, buf.size)
                    try { s.receive(p) } catch (_: SocketTimeoutException) { continue }
                    val ip = p.address.hostAddress ?: continue
                    runCatching { parse(buf, p.length, out.getOrPut(ip) { Info() }) }
                }
            }
        } catch (_: Exception) {
        } finally {
            lock?.release()
        }
        return out
    }

    /** Services whose instance name is the device's own name, best first. */
    private val NAMED = mapOf("airplay" to 5, "companion-link" to 4, "device-info" to 3, "raop" to 2, "hap" to 1)

    /** Real names, not IDs like "0EOFSXwg…=" or "a2ae6559b1d6…". */
    private fun looksLikeName(s: String) = s.length in 2..60 && !Regex("^[0-9A-Fa-f-]{12,}$").matches(s) &&
        !Regex("^[A-Za-z0-9+/]{16,}={0,2}$").matches(s)

    private fun query(): ByteArray {
        val b = java.io.ByteArrayOutputStream()
        b.write(byteArrayOf(0, 0, 0, 0, 0, TYPES.size.toByte(), 0, 0, 0, 0, 0, 0))
        for (t in TYPES) {
            for (part in "$t.local".split(".")) { b.write(part.length); b.write(part.toByteArray()) }
            b.write(0)
            b.write(byteArrayOf(0, 12, 0x80.toByte(), 1))   // PTR, unicast reply wanted
        }
        return b.toByteArray()
    }

    private fun parse(buf: ByteArray, len: Int, info: Info) {
        fun u16(o: Int) = ((buf[o].toInt() and 0xFF) shl 8) or (buf[o + 1].toInt() and 0xFF)
        fun skipName(o0: Int): Int {
            var o = o0
            while (o < len) {
                val l = buf[o].toInt() and 0xFF
                if (l == 0) return o + 1
                if (l and 0xC0 == 0xC0) return o + 2
                o += l + 1
            }
            return o
        }
        fun readName(o0: Int): String {
            val parts = ArrayList<String>()
            var o = o0
            var hops = 0
            while (o < len && hops < 20) {
                val l = buf[o].toInt() and 0xFF
                if (l == 0) break
                if (l and 0xC0 == 0xC0) { o = ((l and 0x3F) shl 8) or (buf[o + 1].toInt() and 0xFF); hops++; continue }
                parts += String(buf, o + 1, l, Charsets.UTF_8)
                o += l + 1
            }
            return parts.joinToString(".")
        }
        val qd = u16(4)
        val records = u16(6) + u16(8) + u16(10)
        var o = 12
        repeat(qd) { o = skipName(o) + 4 }
        repeat(records) {
            o = skipName(o)
            val type = u16(o)
            val rdLen = u16(o + 8)
            o += 10
            if (type == 12) {   // PTR: "<instance>._service._tcp.local"; for these services the instance is the device's name
                val target = readName(o)
                val service = target.substringAfter("._", "").substringBefore(".")
                val inst = target.substringBefore("._").substringAfter('@')   // AirPlay audio: "MAC@Name"
                val rank = NAMED[service] ?: 0
                if (rank > info.nameRank && looksLikeName(inst)) { info.name = inst; info.nameRank = rank }
            }
            if (type == 16) {   // TXT: key=value strings
                var i = o
                while (i < o + rdLen) {
                    val l = buf[i].toInt() and 0xFF
                    val kv = String(buf, i + 1, l, Charsets.UTF_8)
                    val k = kv.substringBefore('=').lowercase()
                    val v = kv.substringAfter('=', "").trim()
                    if (v.isNotEmpty()) when (k) {
                        "fn" -> if (info.friendly.isEmpty()) info.friendly = v
                        // Exact model codes beat display names; AirPlay's "md" is a codec list ("0,1,2"), skipped.
                        "md", "model", "rpmd" -> {
                            val rank = when (k) { "model" -> 3; "rpmd" -> 2; else -> 1 }
                            if (rank > info.modelRank && !v.matches(Regex("[0-9,]+"))) { info.model = v; info.modelRank = rank }
                        }
                        "manufacturer" -> info.maker = v
                    }
                    i += l + 1
                }
            }
            o += rdLen
        }
    }
}
