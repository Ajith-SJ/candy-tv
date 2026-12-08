package com.home.tvbrowser

import android.content.SharedPreferences
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.pow

/**
 * Pages visited, for the start page: the most recent pages (History) and the sites you open most
 * (Frequently visited: visits counted per site, older ones counting less, halving every two
 * weeks). Stored on the TV only; the start page can remove single pages or clear everything.
 */
class History(private val prefs: SharedPreferences) {

    private class Page(val url: String, var title: String, var at: Long)
    private class Site(val host: String, var url: String, var visits: Int, var lastAt: Long)

    private val pages = ArrayList<Page>()            // newest first
    private val sites = LinkedHashMap<String, Site>()

    init {
        runCatching {
            prefs.getString(K_PAGES, null)?.let { raw ->
                val a = JSONArray(raw)
                for (i in 0 until a.length()) a.getJSONObject(i).let { pages += Page(it.getString("u"), it.optString("t"), it.getLong("at")) }
            }
            prefs.getString(K_SITES, null)?.let { raw ->
                val a = JSONArray(raw)
                for (i in 0 until a.length()) a.getJSONObject(i).let {
                    sites[it.getString("h")] = Site(it.getString("h"), it.getString("u"), it.getInt("n"), it.getLong("at"))
                }
            }
        }
    }

    /** A page was opened (not a reload). Web pages only. */
    @Synchronized
    fun visit(url: String) {
        if (!url.startsWith("http")) return
        val host = host(url) ?: return
        val now = System.currentTimeMillis()
        val top = pages.firstOrNull()
        // The same page again, or the same page re-addressed within seconds (a site adding
        // "?ref=…"), is one entry.
        if (top != null && (top.url == url || (now - top.at < 15_000 && path(top.url) == path(url)))) {
            if (top.url != url) { pages[0] = Page(url, top.title, now) } else top.at = now
        }
        else {
            pages.removeAll { it.url == url }
            pages.add(0, Page(url, "", now))
            while (pages.size > MAX_PAGES) pages.removeAt(pages.size - 1)
            val s = sites.getOrPut(host) { Site(host, root(url), 0, now) }
            s.visits++; s.lastAt = now
        }
        save()
    }

    /** The page's title arrived (after [visit]). */
    @Synchronized
    fun title(url: String, title: String) {
        val p = pages.firstOrNull { it.url == url } ?: return
        if (title.isNotBlank() && !title.startsWith("http") && p.title != title) { p.title = title.trim(); save() }
    }

    @Synchronized
    fun remove(url: String) {
        if (pages.removeAll { it.url == url }) save()
    }

    @Synchronized
    fun removeSite(host: String) {
        sites.remove(host)
        pages.removeAll { host(it.url) == host }
        save()
    }

    @Synchronized
    fun clear() {
        pages.clear(); sites.clear(); save()
    }

    /** {frequent: [{host, url, visits}], pages: [{url, title, host, at}]} for the start page. */
    @Synchronized
    fun toJson(skipHosts: Set<String>): String {
        val now = System.currentTimeMillis()
        fun score(s: Site) = s.visits * 0.5.pow((now - s.lastAt) / HALF_LIFE_MS.toDouble())
        val frequent = sites.values.filter { it.host !in skipHosts && it.visits >= 2 }
            .sortedByDescending { score(it) }.take(FREQUENT_SHOWN)
        return JSONObject()
            .put("frequent", JSONArray().apply {
                frequent.forEach { put(JSONObject().put("host", it.host).put("url", it.url).put("visits", it.visits)) }
            })
            .put("pages", JSONArray().apply {
                pages.take(PAGES_SHOWN).forEach {
                    put(JSONObject().put("url", it.url).put("title", it.title).put("host", host(it.url)).put("at", it.at))
                }
            })
            .toString()
    }

    private fun save() {
        prefs.edit()
            .putString(K_PAGES, JSONArray().apply {
                pages.forEach { put(JSONObject().put("u", it.url).put("t", it.title).put("at", it.at)) }
            }.toString())
            .putString(K_SITES, JSONArray().apply {
                sites.values.forEach { put(JSONObject().put("h", it.host).put("u", it.url).put("n", it.visits).put("at", it.lastAt)) }
            }.toString())
            .apply()
    }

    companion object {
        private const val K_PAGES = "history_pages"
        private const val K_SITES = "history_sites"
        private const val MAX_PAGES = 300
        private const val PAGES_SHOWN = 100
        private const val FREQUENT_SHOWN = 8
        private const val HALF_LIFE_MS = 14L * 24 * 3600 * 1000

        /** "www.youtube.com" -> "youtube.com". */
        fun host(url: String): String? = Uri.parse(url).host?.lowercase()?.removePrefix("www.")?.takeIf { it.contains('.') }

        private fun path(url: String) = Uri.parse(url).let { "${it.host}${it.path}" }

        private fun root(url: String): String = Uri.parse(url).let { "${it.scheme}://${it.host}/" }
    }
}
