package com.home.tvbrowser

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Local usage stats for the start page: time spent in the browser, time spent watching video
 * (with sound, so muted previews don't count), the serials/movies watched and their languages.
 * Stored on the device only.
 */
class Stats(private val prefs: SharedPreferences) {

    /** One serial or movie. [sub] is the latest episode ("S1 · Ep 1193 · Title"), empty for movies. */
    private class Title(
        val name: String, val site: String, var url: String, var watchedMs: Long, var lastAt: Long,
        var sub: String = "", var lang: String = "", var genre: String = "", var img: String = "",
        /** How far into the last episode or the movie (0..1), -1 when unknown. */
        var progress: Float = -1f,
        /** Seconds into it, -1 when unknown. */
        var pos: Double = -1.0,
    )

    private var browseMs = prefs.getLong(K_BROWSE, 0)
    private var watchMs = prefs.getLong(K_WATCH, 0)
    private val since = prefs.getLong(K_SINCE, 0).takeIf { it > 0 } ?: System.currentTimeMillis().also {
        prefs.edit().putLong(K_SINCE, it).apply()
    }

    /** Per-day totals for the last [DAYS_KEPT] days: "yyyy-MM-dd" -> [browseMs, watchMs]. */
    private val days = LinkedHashMap<String, LongArray>()
    private val titles = LinkedHashMap<String, Title>()
    /** Watch time per language ("Tamil" -> ms). */
    private val langs = LinkedHashMap<String, Long>()
    private var dirty = false

    init {
        prefs.getString(K_DAYS, null)?.let { raw ->
            val o = JSONObject(raw)
            o.keys().forEach { d -> o.getJSONArray(d).let { days[d] = longArrayOf(it.getLong(0), it.getLong(1)) } }
        }
        prefs.getString(K_TITLES, null)?.let { raw ->
            val a = JSONArray(raw)
            for (i in 0 until a.length()) {
                val t = a.getJSONObject(i)
                // Re-clean names saved by older versions so a serial's episodes merge into one entry.
                val name = cleanTitle(t.getString("name"))
                if (name.isEmpty()) continue
                val title = Title(
                    name, t.getString("site"), t.getString("url"), t.getLong("ms"), t.getLong("at"),
                    t.optString("sub"), t.optString("lang"), t.optString("genre"), t.optString("img"),
                    t.optDouble("prog", -1.0).toFloat(), t.optDouble("pos", -1.0),
                )
                val old = titles[key(name)]
                if (old == null) titles[key(name)] = title
                else { old.watchedMs += title.watchedMs; if (title.lastAt > old.lastAt) { old.lastAt = title.lastAt; old.url = title.url; old.progress = title.progress; old.pos = title.pos } }
            }
        }
        prefs.getString(K_LANGS, null)?.let { raw ->
            val o = JSONObject(raw)
            o.keys().forEach { langs[it] = o.getLong(it) }
        }
    }

    /**
     * Adds [ms] of time with the browser on screen. [watching] is non-null while a video with
     * sound plays; it holds what the page says about it (see MainActivity.WATCHING_JS).
     */
    @Synchronized
    fun add(ms: Long, watching: JSONObject?, pageTitle: String, url: String) {
        if (ms <= 0) return
        val today = day(System.currentTimeMillis())
        val d = days.getOrPut(today) { LongArray(2) }
        browseMs += ms; d[0] += ms
        if (watching != null) {
            watchMs += ms; d[1] += ms
            val lang = watching.optString("lang")
            if (lang.isNotEmpty()) langs[lang] = (langs[lang] ?: 0) + ms
            val series = watching.optString("series")
            val name = cleanTitle(series.ifEmpty { watching.optString("movie") }.ifEmpty { pageTitle })
            if (name.isNotEmpty() && url.startsWith("http")) {
                val t = titles.getOrPut(key(name)) { Title(name, site(url), url, 0, 0) }
                t.watchedMs += ms; t.lastAt = System.currentTimeMillis(); t.url = url
                if (series.isNotEmpty()) t.sub = episodeLine(watching)
                else if (watching.optString("movie").isNotEmpty()) t.sub = "Movie"
                if (lang.isNotEmpty()) t.lang = lang
                watching.optString("genre").let { if (it.isNotEmpty()) t.genre = it }
                watching.optString("img").let { if (it.startsWith("https://")) t.img = it }
                val dur = watching.optDouble("dur")
                if (!dur.isNaN() && dur > 0) {
                    t.pos = watching.optDouble("pos", 0.0)
                    t.progress = (t.pos / dur).toFloat().coerceIn(0f, 1f)
                }
            }
        }
        dirty = true
    }

    @Synchronized
    fun save() {
        if (!dirty) return
        dirty = false
        while (days.size > DAYS_KEPT) days.remove(days.keys.first())
        val trimmed = titles.values.sortedByDescending { it.lastAt }.take(TITLES_KEPT)
        titles.keys.retainAll(trimmed.map { key(it.name) }.toSet())
        prefs.edit()
            .putLong(K_BROWSE, browseMs)
            .putLong(K_WATCH, watchMs)
            .putString(K_DAYS, JSONObject().apply { days.forEach { (k, v) -> put(k, JSONArray().put(v[0]).put(v[1])) } }.toString())
            .putString(K_TITLES, JSONArray().apply {
                trimmed.forEach {
                    put(JSONObject().put("name", it.name).put("site", it.site).put("url", it.url)
                        .put("ms", it.watchedMs).put("at", it.lastAt).put("sub", it.sub)
                        .put("lang", it.lang).put("genre", it.genre).put("img", it.img).put("prog", it.progress.toDouble()).put("pos", it.pos))
                }
            }.toString())
            .putString(K_LANGS, JSONObject(langs as Map<*, *>).toString())
            .apply()
    }

    /** Summary for the start page. */
    @Synchronized
    fun toJson(recentShown: Int = RECENT_SHOWN): String {
        val now = System.currentTimeMillis()
        val week = (0 until 7).map { day(now - it * DAY_MS) }.toSet()
        var weekBrowse = 0L
        var weekWatch = 0L
        days.forEach { (d, v) -> if (d in week) { weekBrowse += v[0]; weekWatch += v[1] } }
        val watched = titles.values.filter { it.watchedMs >= COUNTS_AS_WATCHED_MS }
        val topLang = langs.maxByOrNull { it.value }
        return JSONObject()
            .put("browseMs", browseMs)
            .put("watchMs", watchMs)
            .put("weekBrowseMs", weekBrowse)
            .put("weekWatchMs", weekWatch)
            .put("titlesWatched", watched.size)
            .put("since", since)
            .put("topLang", topLang?.key ?: "")
            .put("topLangMs", topLang?.value ?: 0)
            .put("recent", JSONArray().apply {
                watched.sortedByDescending { it.lastAt }.take(recentShown).forEach {
                    put(JSONObject().put("name", it.name).put("site", it.site).put("url", it.url).put("ms", it.watchedMs)
                        .put("at", it.lastAt).put("sub", it.sub).put("lang", it.lang).put("genre", it.genre).put("img", it.img)
                        .put("progress", it.progress.toDouble()).put("finished", it.progress >= FINISHED)
                        .put("resumeUrl", resumeUrl(it)))
                }
            })
            .toString()
    }

    /**
     * Where Continue should go: the episode or movie itself, but once an episode is finished (or we
     * don't know how far you got), the series page: JioHotstar puts its own resume-or-next button
     * there, so you don't get the old episode again.
     */
    private fun resumeUrl(t: Title): String {
        // Progress unknown (saved before it was recorded) counts like finished: the series page
        // shows JioHotstar's own resume-or-next button for your account.
        if ((t.progress >= 0 && t.progress < FINISHED) || t.sub == "Movie") return t.url
        val u = android.net.Uri.parse(t.url)
        val p = u.pathSegments
        // hotstar.com/in/shows/<serial>/<id>/<episode>/<id>/watch -> hotstar.com/in/shows/<serial>/<id>
        if (u.host.orEmpty().contains("hotstar") && p.size >= 4 && p[1] == "shows")
            return u.buildUpon().path(p.take(4).joinToString("/", prefix = "/")).query(null).build().toString()
        return t.url
    }

    /** Where to continue [url] from, in seconds: a film or episode left partway (not near the start). */
    @Synchronized
    fun resumeAt(url: String): Double? {
        val t = titles.values.firstOrNull { sameVideo(it.url, url) } ?: return null
        return t.pos.takeIf { it > 60 && t.progress in 0f..FINISHED }
    }

    private fun key(name: String) = name.lowercase(Locale.ROOT)

    private fun day(t: Long) = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date(t))

    private fun site(url: String) = android.net.Uri.parse(url).host.orEmpty().removePrefix("www.")

    /** "S1 · Ep 1193 · Shruthi Settles the Dispute" from the page's episode details. */
    private fun episodeLine(w: JSONObject): String = listOfNotNull(
        w.optString("season").takeIf { it.isNotEmpty() }?.let { if (it.first().isDigit()) "S$it" else it },
        w.optString("ep").takeIf { it.isNotEmpty() }?.let { "Ep $it" },
        w.optString("epName").takeIf { it.isNotEmpty() },
    ).joinToString(" · ")

    companion object {
        /**
         * The same programme's address. JioHotstar adds and drops its "?episodeNumber=…" part
         * along the way (the episode's id is in the path), so there only the path counts.
         */
        fun sameVideo(a: String, b: String): Boolean {
            val x = a.substringBefore('#'); val y = b.substringBefore('#')
            if (x == y) return true
            return android.net.Uri.parse(x).host.orEmpty().contains("hotstar") &&
                x.substringBefore('?').trimEnd('/') == y.substringBefore('?').trimEnd('/')
        }

        private const val K_BROWSE = "stats_browse_ms"
        private const val K_WATCH = "stats_watch_ms"
        private const val K_SINCE = "stats_since"
        private const val K_DAYS = "stats_days"
        private const val K_TITLES = "stats_titles"
        private const val K_LANGS = "stats_langs"
        private const val DAYS_KEPT = 30
        private const val TITLES_KEPT = 100
        private const val RECENT_SHOWN = 3
        private const val DAY_MS = 24 * 60 * 60 * 1000L
        private const val COUNTS_AS_WATCHED_MS = 5 * 60 * 1000L
        /** From here on an episode counts as watched (the credits are left). */
        private const val FINISHED = 0.92f

        private val SITE_SUFFIX = Regex("\\s+on\\s+(Jio ?Hotstar|Hotstar|YouTube|Einthusan)$", RegexOption.IGNORE_CASE)
        private val EPISODE = Regex("\\s+(S\\d+\\s+)?(Episode|Ep\\.?)\\s*\\d+.*$", RegexOption.IGNORE_CASE)

        /**
         * "Watch Siragadikka Aasai S1 Episode 1193 on JioHotstar" -> "Siragadikka Aasai";
         * "I'm Game - Watch Full Movie Online" -> "I'm Game".
         */
        fun cleanTitle(raw: String): String {
            var t = raw.trim()
            for (sep in listOf(" | ", " - ", " – ", " — ")) {
                val i = t.indexOf(sep)
                if (i > 0) t = t.substring(0, i)
            }
            t = t.removePrefix("Watch ").replace(SITE_SUFFIX, "").replace(EPISODE, "").trim()
            return if (t.length in 2..80 && !t.equals("JioHotstar", true) && !t.equals("YouTube", true)) t else ""
        }
    }
}
