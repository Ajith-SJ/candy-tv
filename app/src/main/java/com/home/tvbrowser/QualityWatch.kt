package com.home.tvbrowser

import android.net.TrafficStats
import android.os.Process
import android.os.SystemClock
import org.json.JSONObject

/**
 * Notices when the video you're watching gets worse (the picture drops to a lower resolution,
 * or it stops to load) and works out the likely reason from how fast the browser is
 * downloading right now and whether the VPN is on.
 */
class QualityWatch {
    class Problem(val headline: String, val detail: String, val suggestVpn: Boolean)

    private var video = ""
    private var bestHeight = 0
    private var stalls = 0
    private var lastWarnAt = 0L
    /** Samples in a row the programme has played below [LOW_P] (it may never have been HD). */
    private var lowSamples = 0
    private var toldLow = false
    /** (time, bytes received by this app) every sample, for the download speed. */
    private val samples = ArrayDeque<Pair<Long, Long>>()

    /** Download speed over the last ~10 s, in Mbit/s (null until there are two samples). */
    private fun mbit(): Double? {
        if (samples.size < 2) return null
        val (t0, b0) = samples.first()
        val (t1, b1) = samples.last()
        if (t1 <= t0) return null
        return (b1 - b0) * 8.0 / ((t1 - t0) / 1000.0) / 1_000_000
    }

    /** [state] from QUALITY_JS (null: nothing playing). Returns a problem worth telling about, at most every few minutes. */
    fun sample(state: JSONObject?, vpnOn: Boolean): Problem? {
        val now = SystemClock.uptimeMillis()
        samples.addLast(now to TrafficStats.getUidRxBytes(Process.myUid()))
        while (samples.size > 3) samples.removeFirst()
        if (state == null) return null
        val duration = state.optDouble("d")
        // Ads and previews are short: only the programme itself counts.
        if (duration.isNaN() || duration < MIN_PROGRAMME_S) return null
        val height = state.optInt("h")
        val stallCount = state.optInt("st")
        val key = state.optString("k")
        if (key != video) { video = key; bestHeight = height; stalls = stallCount; lowSamples = 0; toldLow = false; return null }
        bestHeight = maxOf(bestHeight, height)
        val dropped = bestHeight >= 720 && height in 1..(bestHeight * 2 / 3)
        val stalled = stallCount > stalls
        stalls = stallCount
        // Low from the start (never HD, so never "dropped"): tell once it has stayed low a while.
        lowSamples = if (height in 1 until LOW_P) lowSamples + 1 else 0
        val low = !toldLow && lowSamples >= LOW_SAMPLES
        if (!dropped && !stalled && !low) return null
        if (low) toldLow = true
        if (dropped) bestHeight = height   // tell once per drop, not on every sample after it
        if (now - lastWarnAt < QUIET_MS) return null
        lastWarnAt = now

        // Timed video chunks when the site allows it (median of the last few); else the app's average.
        val speed = state.optDouble("mb", -1.0).takeIf { it > 0 } ?: mbit()
        val speedText = speed?.let { String.format(java.util.Locale.ROOT, "%.1f Mbit/s", it) } ?: "unknown speed"
        val headline = when {
            dropped -> "Picture dropped to ${height}p"
            stalled -> "The video stopped to load"
            else -> "Playing in low quality (${height}p)"
        }
        return when {
            speed != null && speed < SLOW_MBIT && vpnOn -> Problem(headline,
                "The VPN connection is slow right now ($speedText). Press ▲ to reconnect the VPN.", true)
            speed != null && speed < SLOW_MBIT -> Problem(headline,
                "Your internet is slow right now ($speedText): something else may be downloading.", false)
            else -> Problem(headline,
                "Your connection looks fine ($speedText): the site's own servers are slow right now.", vpnOn)
        }
    }

    companion object {
        private const val MIN_PROGRAMME_S = 300.0
        /** Below this, chunks arrive too slowly for full HD (a serial needs ~1.5, a film ~5). */
        private const val SLOW_MBIT = 3.0
        private const val QUIET_MS = 3 * 60_000L
        /** Below this the picture looks blurry on a TV. */
        private const val LOW_P = 480
        /** Two samples, about 10 s, so a player's first low-quality seconds don't count. */
        private const val LOW_SAMPLES = 2

        /** The programme (longest playing video), and how many times it stopped to load (LITE_JS counts). */
        const val JS = """(function(){
            var mv = null;
            [].forEach.call(document.querySelectorAll('video'), function(v){
              if (!v.paused && isFinite(v.duration) && (!mv || v.duration > mv.duration)) mv = v; });
            if (!mv) return null;
            var net = (window.__tvNet || []).slice().sort(function(a, b){ return a - b; });
            return {k: location.pathname + '|' + Math.round(mv.duration), d: mv.duration, h: mv.videoHeight,
                    st: window.__tvStalls || 0, mb: net.length ? net[net.length >> 1] : -1};
        })()"""
    }
}
