package com.home.candy

import java.net.HttpURLConnection
import java.net.URL

/** What the FRITZ!Box says about the home network. */
class NetInfo(
    val downBytesPerSec: Long, val upBytesPerSec: Long,
    val totalDown: Long, val totalUp: Long, val uptimeSec: Long,
)

/**
 * Reads the FRITZ!Box over TR-064 on the home network, using only status queries it answers
 * without a login: no password is stored anywhere. The router counts traffic for the whole
 * connection only, so there is no per-device data figure.
 */
object HomeNetwork {
    private const val BOX = "http://192.168.178.1:49000"
    private const val HOSTS = "urn:dslforum-org:service:Hosts:1"
    private const val WAN = "urn:schemas-upnp-org:service:WANCommonInterfaceConfig:1"
    private const val IP = "urn:schemas-upnp-org:service:WANIPConnection:1"

    /** Live speed and totals: one quick call each. Blocking. */
    fun traffic(): NetInfo? = runCatching {
        val w = soap("/igdupnp/control/WANCommonIFC1", WAN, "GetAddonInfos")
        val up = soap("/igdupnp/control/WANIPConn1", IP, "GetStatusInfo")
        // A busy router can answer with an error instead of numbers: never pass that on as zeros.
        require(w.containsKey("NewX_AVM_DE_TotalBytesReceived64") && up.long("NewUptime") > 0)
        NetInfo(
            downBytesPerSec = w.long("NewByteReceiveRate"), upBytesPerSec = w.long("NewByteSendRate"),
            totalDown = w.long("NewX_AVM_DE_TotalBytesReceived64"), totalUp = w.long("NewX_AVM_DE_TotalBytesSent64"),
            uptimeSec = up.long("NewUptime"),
        )
    }.getOrNull()

    class Device(val name: String, val wifi: Boolean, val ip: String, val mac: String)

    /** Devices online now, by name (one query per known device, ~100 small calls). Blocking. */
    fun devices(): List<Device>? = runCatching {
        val n = soap("/upnp/control/hosts", HOSTS, "GetHostNumberOfEntries").long("NewHostNumberOfEntries").toInt()
        (0 until n).mapNotNull { i ->
            // One entry the router won't answer for shouldn't lose the whole list.
            val h = runCatching { soap("/upnp/control/hosts", HOSTS, "GetGenericHostEntry", "NewIndex" to i.toString()) }
                .getOrNull() ?: return@mapNotNull null
            // Active = connected right now. Entries with no interface are the router itself.
            if (h["NewActive"] != "1" || h["NewInterfaceType"].isNullOrEmpty()) null
            else Device(h["NewHostName"].orEmpty(), h["NewInterfaceType"] == "802.11", h["NewIPAddress"].orEmpty(),
                h["NewMACAddress"].orEmpty().uppercase())
        }
    }.getOrNull()

    /** Is this device on the home network right now? null if the router can't be asked. Blocking. */
    fun isActive(mac: String): Boolean? = runCatching {
        soap("/upnp/control/hosts", HOSTS, "GetSpecificHostEntry", "NewMACAddress" to mac)["NewActive"] == "1"
    }.getOrNull()

    private fun Map<String, String>.long(k: String) = this[k]?.toLongOrNull() ?: 0L

    private fun soap(path: String, service: String, action: String, vararg args: Pair<String, String>): Map<String, String> {
        val params = args.joinToString("") { (k, v) -> "<$k>$v</$k>" }
        val body = """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" """ +
            """s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:$action xmlns:u="$service">$params""" +
            """</u:$action></s:Body></s:Envelope>"""
        val c = URL(BOX + path).openConnection() as HttpURLConnection
        c.connectTimeout = 2500; c.readTimeout = 4000
        c.requestMethod = "POST"; c.doOutput = true
        c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
        c.setRequestProperty("SoapAction", "$service#$action")
        c.outputStream.use { it.write(body.toByteArray()) }
        val xml = c.inputStream.bufferedReader().use { it.readText() }
        return Regex("<(New[\\w-]+)>([^<]*)<").findAll(xml).associate { it.groupValues[1] to it.groupValues[2] }
    }
}
