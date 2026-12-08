package com.home.candy

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.tv.TvContract.WatchNextPrograms
import org.json.JSONObject

/** One thing to continue: from another app's Watch Next entry, or from the Internet browser's stats. */
class Resume(
    val title: String,
    val episode: String,
    val app: String,
    val pkg: String,
    /** https:// or content:// picture, or "". */
    val picture: String,
    val at: Long,
    /** 0..1, or -1 when unknown. */
    val progress: Float,
    val intent: Intent,
    val meta: String = "",
    /** The last episode was finished: OK goes on to the next one. */
    val next: Boolean = false,
)

/**
 * What you left halfway in your apps, from Android TV's shared Watch Next list (apps such as
 * Prime Video and YouTube write it; reading needs READ_TV_LISTINGS, granted over adb). Newest
 * first, at most [PER_APP] per app so one show doesn't fill the row.
 */
object WatchNext {
    private const val PER_APP = 3
    private const val MAX = 12

    fun allowed(c: Context) = c.checkSelfPermission("android.permission.READ_TV_LISTINGS") == PackageManager.PERMISSION_GRANTED

    /** Blocking: call off the main thread. */
    fun load(c: Context): List<Resume> {
        if (!allowed(c)) return emptyList()
        val out = ArrayList<Resume>()
        val cols = arrayOf(
            WatchNextPrograms.COLUMN_PACKAGE_NAME, WatchNextPrograms.COLUMN_TITLE, WatchNextPrograms.COLUMN_EPISODE_TITLE,
            WatchNextPrograms.COLUMN_SEASON_DISPLAY_NUMBER, WatchNextPrograms.COLUMN_EPISODE_DISPLAY_NUMBER,
            WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS, WatchNextPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS,
            WatchNextPrograms.COLUMN_DURATION_MILLIS, WatchNextPrograms.COLUMN_POSTER_ART_URI,
            WatchNextPrograms.COLUMN_THUMBNAIL_URI, WatchNextPrograms.COLUMN_INTENT_URI,
            WatchNextPrograms.COLUMN_BROWSABLE, WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE,
        )
        // Apps also put their own suggestions in this list ("new", "watchlist"), even apps you never
        // open. Only what you started, in apps you've actually used lately, counts.
        val used = recentlyUsedApps(c)
        runCatching {
            c.contentResolver.query(WatchNextPrograms.CONTENT_URI, cols, null, null,
                "${WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS} DESC")
        }.getOrNull()?.use { cur ->
            val perApp = HashMap<String, Int>()
            while (cur.moveToNext() && out.size < MAX) {
                if (!cur.isNull(11) && cur.getInt(11) == 0) continue   // removed by the user
                val type = if (cur.isNull(12)) WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE else cur.getInt(12)
                if (type != WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE && type != WatchNextPrograms.WATCH_NEXT_TYPE_NEXT) continue
                val pkg = cur.getString(0) ?: continue
                if (used != null && pkg !in used) continue
                val title = cur.getString(1).orEmpty()
                if (title.isEmpty()) continue
                val intent = cur.getString(10)?.let { runCatching { Intent.parseUri(it, Intent.URI_INTENT_SCHEME) }.getOrNull() }
                    ?: c.packageManager.getLeanbackLaunchIntentForPackage(pkg) ?: continue
                val n = perApp[pkg] ?: 0
                if (n >= PER_APP) continue
                perApp[pkg] = n + 1
                val season = cur.getString(3).orEmpty()
                val ep = cur.getString(4).orEmpty()
                val episode = listOfNotNull(
                    season.takeIf { it.isNotEmpty() }?.let { "S$it" },
                    ep.takeIf { it.isNotEmpty() }?.let { "Ep $it" },
                    cur.getString(2)?.takeIf { it.isNotEmpty() && it != title },
                ).joinToString(" · ")
                val pos = cur.getLong(6)
                val dur = cur.getLong(7)
                out += Resume(
                    title = title, episode = episode, app = appName(c, pkg), pkg = pkg,
                    picture = cur.getString(9)?.takeIf { it.isNotEmpty() } ?: cur.getString(8).orEmpty(),
                    at = cur.getLong(5),
                    progress = if (dur > 0 && pos in 1000 until dur) pos.toFloat() / dur else -1f,
                    intent = intent,
                )
            }
        }
        return out
    }

    /** Apps that were on screen in the last 60 days (null when usage access isn't granted: then no filter). */
    private fun recentlyUsedApps(c: Context): Set<String>? = runCatching {
        val usm = c.getSystemService(android.app.usage.UsageStatsManager::class.java)
        val now = System.currentTimeMillis()
        usm.queryAndAggregateUsageStats(now - 60L * 24 * 3600 * 1000, now)
            .filterValues { it.totalTimeInForeground > 0 }.keys
    }.getOrNull()?.takeIf { it.isNotEmpty() }

    /** The Internet browser's titles (JioHotstar and other sites) in the same shape. */
    fun fromBrowser(recent: org.json.JSONArray): List<Resume> = (0 until recent.length()).map { i ->
        val t: JSONObject = recent.getJSONObject(i)
        // A finished episode: Continue opens the series (its next episode), not the old one again.
        val finished = t.optBoolean("finished")
        Resume(
            title = t.optString("name"),
            episode = t.optString("sub").let { if (finished && it.isNotEmpty()) "Next after " + it.split(" · ").take(2).joinToString(" · ") else it },
            app = siteName(t.optString("site")),
            pkg = "com.home.tvbrowser",
            // The browser keeps JioHotstar's small 240 px thumbnail; its image server resizes on request.
            // (TMDB posters, e.g. TamilGun's, likewise come in any width.)
            picture = t.optString("img").replace("/upload/f_auto,w_240/", "/upload/f_auto,w_960/")
                .replace(Regex("(image\\.tmdb\\.org/t/p/)w\\d+/"), "$1w780/"), at = t.optLong("at"),
            progress = if (finished) -1f else t.optDouble("progress", -1.0).toFloat(),
            intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(t.optString("resumeUrl").ifEmpty { t.optString("url") }))
                .setPackage("com.home.tvbrowser"),
            meta = listOf(t.optString("lang"), t.optString("genre")).filter { it.isNotEmpty() }.joinToString(" · "),
            next = finished,
        )
    }

    private fun siteName(host: String) = when {
        host.contains("hotstar") -> "JioHotstar"
        host.contains("einthusan") -> "Einthusan"
        host.contains("youtube") -> "YouTube"
        host.contains("tamilgun") -> "TamilGun"
        else -> host
    }

    private fun appName(c: Context, pkg: String) = runCatching {
        c.packageManager.getApplicationLabel(c.packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)
}
