package com.home.candy

import android.content.Context
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Makes the router's device list readable: what each device is, its maker and model, and a
 * name. Sources, best first: the name you gave it in Candy; what the device announces about
 * itself (mDNS, while awake); the maker from the first half of its hardware address (looked up
 * once per maker at api.macvendors.com: only that half is sent); the router's host name.
 */
object Devices {
    enum class Kind(val icon: Int, val tint: Int, val order: Int) {
        PHONE(R.drawable.ic_phone, 0xFFFF5CA8.toInt(), 0),
        TABLET(R.drawable.ic_tablet, 0xFFFF5CA8.toInt(), 1),
        LAPTOP(R.drawable.ic_laptop, 0xFF9B8CFF.toInt(), 2),
        WATCH(R.drawable.ic_watch, 0xFFFF9F5A.toInt(), 3),
        TV(R.drawable.ic_tv, 0xFF5CC8FF.toInt(), 4),
        SPEAKER(R.drawable.ic_speaker, 0xFF5CC8FF.toInt(), 5),
        HUB(R.drawable.ic_hub, 0xFF5CF2C8.toInt(), 6),
        PLUG(R.drawable.ic_plug, 0xFFFFE45C.toInt(), 7),
        LIGHT(R.drawable.ic_bulb, 0xFFFFE45C.toInt(), 7),
        APPLIANCE(R.drawable.ic_fridge, 0xFFFFE45C.toInt(), 8),
        OTHER(R.drawable.ic_unknown, 0xFFCDB8E6.toInt(), 9),
    }

    class Dev(
        val mac: String, val ip: String, val wifi: Boolean, val kind: Kind,
        var title: String, val subtitle: String, val custom: Boolean, val thisTv: Boolean,
    )

    /** Blocking (maker lookups on first sight of a maker). */
    fun build(c: Context, hosts: List<HomeNetwork.Device>, said: Map<String, Mdns.Info>): List<Dev> {
        val names = c.getSharedPreferences("device_names", Context.MODE_PRIVATE)
        val list = hosts.map { h ->
            val m = said[h.ip]
            val private = isPrivate(h.mac)
            val maker = m?.maker?.takeIf { it.isNotEmpty() } ?: if (private) makerFromName(h.name) else vendor(c, h.mac)
            // Apple board codes like "J523AP" mean nothing to people: leave them out.
            val model = m?.model.orEmpty().let { apple(it) ?: it }.takeUnless { Regex("^[A-Z]\\d{2,3}[A-Z]{0,2}AP$").matches(it) }.orEmpty()
            val router = pretty(h.name)
            val custom = names.getString(h.mac, null)
            val blob = listOf(custom.orEmpty(), router, model, maker, m?.friendly.orEmpty(), m?.name.orEmpty(), h.name).joinToString(" ").lowercase(Locale.ROOT)
            val kind = kind(blob)
            val ownName = m?.friendly?.takeIf { it.isNotEmpty() } ?: m?.name?.takeIf { it.isNotEmpty() }
            val title = custom ?: ownName ?: router.ifEmpty { "${short(maker).ifEmpty { "Unknown" }} device" }
            val subtitle = listOf(short(maker), model).filter { it.isNotEmpty() }.distinct()
                .let { parts -> if (parts.size == 2 && parts[1].startsWith(parts[0], true)) listOf(parts[1]) else parts }
                .joinToString(" · ")
                .let { if (private && model.isEmpty()) listOf(it, "private address").filter { p -> p.isNotEmpty() }.joinToString(" · ") else it }
                .ifEmpty { "Maker unknown" }
            Dev(h.mac, h.ip, h.wifi, kind, title, subtitle, custom != null, m?.model.equals("Chromecast", true) && h.ip == ownIp(c))
        }
        // Same name twice (two plugs, two iPhones): number them until you rename them.
        list.filter { !it.custom }.groupBy { it.title.lowercase(Locale.ROOT) }.values.filter { it.size > 1 }.forEach { same ->
            same.sortedBy { it.ip.substringAfterLast('.').toIntOrNull() ?: 0 }.forEachIndexed { i, d -> d.title = "${d.title} ${i + 1}" }
        }
        return list.sortedWith(compareBy<Dev>({ it.kind.order }, { it.title.lowercase(Locale.ROOT) }))
    }

    /** The device you marked as your phone: when it leaves the Wi-Fi, Candy knows you've left home. */
    fun myPhone(c: Context): String? = c.getSharedPreferences("device_names", Context.MODE_PRIVATE).getString("__my_phone", null)

    fun setMyPhone(c: Context, mac: String?) {
        c.getSharedPreferences("device_names", Context.MODE_PRIVATE).edit().apply {
            if (mac == null) remove("__my_phone") else putString("__my_phone", mac)
        }.apply()
    }

    fun rename(c: Context, mac: String, name: String?) {
        c.getSharedPreferences("device_names", Context.MODE_PRIVATE).edit().apply {
            if (name.isNullOrBlank()) remove(mac) else putString(mac, name.trim())
        }.apply()
    }

    /** Phones and laptops often use a made-up ("locally administered") address that hides the maker. */
    private fun isPrivate(mac: String) = mac.getOrNull(1)?.uppercaseChar() in setOf('2', '6', 'A', 'E')

    private fun vendor(c: Context, mac: String): String {
        val oui = mac.take(8)
        if (oui.length < 8) return ""
        val cache = c.getSharedPreferences("oui", Context.MODE_PRIVATE)
        cache.getString(oui, null)?.let { return it }
        val name = runCatching {
            Thread.sleep(1100)   // the free service allows about one lookup a second
            val conn = URL("https://api.macvendors.com/$oui").openConnection() as HttpURLConnection
            conn.connectTimeout = 4000; conn.readTimeout = 4000
            if (conn.responseCode == 200) conn.inputStream.bufferedReader().use { it.readText().trim() } else ""
        }.getOrDefault("")
        if (name.isNotEmpty()) cache.edit().putString(oui, name).apply()
        return name
    }

    private fun makerFromName(host: String) = when {
        Regex("(?i)iphone|ipad|watch|macbook|imac|airpods|homepod").containsMatchIn(host) -> "Apple"
        Regex("(?i)galaxy|samsung").containsMatchIn(host) -> "Samsung"
        Regex("(?i)pixel").containsMatchIn(host) -> "Google"
        else -> ""
    }

    /** "Samsung Electronics Co.,Ltd" -> "Samsung", "Google, Inc." -> "Google". */
    private fun short(maker: String) = maker
        .replace(Regex("(?i)[ ,]+(co\\.?|ltd\\.?|inc\\.?|corporate|corporation|corp\\.?|international|electronics|gmbh|llc|technologies|limited)\\b.*$"), "")
        .replace(Regex("(?i)^lg innotek$"), "LG").trim().trimEnd(',')

    /** "Galaxy-S21-Ultra-5G" -> "Galaxy S21 Ultra 5G"; IDs like "fuchsia-d88c-…" -> "". */
    private fun pretty(host: String): String {
        if (host.isEmpty() || host == "wlan0" || host.startsWith("fuchsia-") || Regex("^[0-9a-fA-F-]{16,}$").matches(host)) return ""
        return when (host) {
            "LGwebOSTV" -> "LG TV"
            else -> host.replace('-', ' ').replace('_', ' ').trim()
        }
    }

    private fun kind(s: String) = when {
        "watch" in s -> Kind.WATCH
        Regex("ipad|\\btab\\b|tablet").containsMatchIn(s) -> Kind.TABLET
        Regex("iphone|galaxy s|galaxy a|pixel|phone").containsMatchIn(s) -> Kind.PHONE
        Regex("macbook|laptop|surface|notebook|thinkpad|cgnlt|intel").containsMatchIn(s) -> Kind.LAPTOP
        Regex("soundbar|speaker|sonos|homepod|q-series").containsMatchIn(s) -> Kind.SPEAKER
        Regex("nest hub|nest mini|echo|fuchsia|google home").containsMatchIn(s) -> Kind.HUB
        Regex("\\btv\\b|webos|chromecast|bravia|apple tv").containsMatchIn(s) -> Kind.TV
        Regex("light|lamp|bulb|licht|lampe").containsMatchIn(s) -> Kind.LIGHT
        Regex("dsp-w|plug|shelly|tapo|d-link").containsMatchIn(s) -> Kind.PLUG
        Regex("refrigerator|fridge|washer|dryer|dishwasher|oven").containsMatchIn(s) -> Kind.APPLIANCE
        else -> Kind.OTHER
    }

    /** Apple's model codes, for the common recent ones. Others are shown as Apple sends them. */
    private fun apple(code: String) = mapOf(
        "iPhone12,1" to "iPhone 11", "iPhone12,3" to "iPhone 11 Pro", "iPhone12,5" to "iPhone 11 Pro Max",
        "iPhone13,2" to "iPhone 12", "iPhone13,3" to "iPhone 12 Pro", "iPhone13,4" to "iPhone 12 Pro Max",
        "iPhone14,5" to "iPhone 13", "iPhone14,2" to "iPhone 13 Pro", "iPhone14,3" to "iPhone 13 Pro Max",
        "iPhone14,7" to "iPhone 14", "iPhone15,2" to "iPhone 14 Pro", "iPhone15,3" to "iPhone 14 Pro Max",
        "iPhone15,4" to "iPhone 15", "iPhone16,1" to "iPhone 15 Pro", "iPhone16,2" to "iPhone 15 Pro Max",
        "iPhone17,3" to "iPhone 16", "iPhone17,1" to "iPhone 16 Pro", "iPhone17,2" to "iPhone 16 Pro Max",
    )[code]

    private fun ownIp(c: Context): String = runCatching {
        val cm = c.getSystemService(android.net.ConnectivityManager::class.java)
        cm.allNetworks.mapNotNull { cm.getLinkProperties(it) }.flatMap { it.linkAddresses }
            .map { it.address.hostAddress.orEmpty() }.firstOrNull { it.startsWith("192.168.") }.orEmpty()
    }.getOrDefault("")
}
