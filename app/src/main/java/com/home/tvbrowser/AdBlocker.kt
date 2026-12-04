package com.home.tvbrowser

import android.content.Context
import kotlin.concurrent.thread

/** Host-based blocklist loaded from assets/adhosts.txt (one domain per line). */
class AdBlocker(context: Context) {

    @Volatile
    private var hosts: Set<String> = FALLBACK

    init {
        val app = context.applicationContext
        thread(name = "adblock-load") {
            try {
                val set = HashSet<String>(100_000)
                app.assets.open("adhosts.txt").bufferedReader().useLines { lines ->
                    lines.forEach { l ->
                        val h = l.trim()
                        if (h.isNotEmpty() && !h.startsWith("#")) set.add(h)
                    }
                }
                set.addAll(FALLBACK)
                hosts = set
            } catch (_: Exception) {
                // Keep the built-in fallback list.
            }
        }
    }

    fun isBlocked(host: String?): Boolean {
        var h = host?.lowercase() ?: return false
        // Ad and tracker endpoints that live under otherwise-allowed parents (e.g. Google's video
        // ad SDK under googleapis.com): block these first, before the allow-list.
        if (AD_FORCE.any { h == it || h.endsWith(".$it") }) return true
        if (ALLOW.any { h == it || h.endsWith(".$it") }) return false
        val set = hosts
        while (true) {
            if (h in set) return true
            val i = h.indexOf('.')
            if (i < 0) return false
            h = h.substring(i + 1)
            if (h.indexOf('.') < 0) return false
        }
    }

    companion object {
        // Never block streaming sites and the services their players depend on.
        private val ALLOW = listOf(
            "hotstar.com", "hotstarext.com", "jio.com", "jiocinema.com", "jiohotstar.com",
            "einthusan.tv", "einthusan.com", "einthusan.io", "youtube.com", "googlevideo.com", "ytimg.com",
            "google.com", "gstatic.com", "googleapis.com", "akamaized.net", "cloudfront.net",
        )

        /** Always ads/trackers, even under an allowed parent domain. Checked before ALLOW. */
        // Only the ad-creative / VAST servers. The IMA SDK (imasdk.googleapis.com) and the
        // bidding/consent scripts are left alone so Einthusan's anti-adblock is satisfied; with no
        // creative to fetch, the player reports "no ad" and skips straight to the film.
        private val AD_FORCE = listOf(
            "2mdn.net", "doubleclick.net", "googlesyndication.com", "googleadservices.com",
            "adservice.google.com",
        )

        private val FALLBACK = setOf(
            "doubleclick.net", "googlesyndication.com", "googleadservices.com", "adservice.google.com",
            "amazon-adsystem.com", "adnxs.com", "taboola.com", "outbrain.com", "popads.net",
            "popcash.net", "propellerads.com", "onclickads.net", "adsterra.com", "exoclick.com",
            "juicyads.com", "mgid.com", "revcontent.com", "criteo.com", "criteo.net", "pubmatic.com",
            "rubiconproject.com", "openx.net", "moatads.com", "scorecardresearch.com", "zedo.com",
            "hilltopads.net", "adcash.com", "clickadu.com", "trafficjunky.net", "a-ads.com",
        )
    }
}
