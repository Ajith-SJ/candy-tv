package com.home.tvbrowser

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

class Bookmarks(private val prefs: SharedPreferences) {

    data class Item(val title: String, val url: String)

    private val items = mutableListOf<Item>()

    init {
        val raw = prefs.getString(KEY, null)
        if (raw == null) {
            items += DEFAULTS
            save()
        } else {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                items += Item(o.getString("title"), o.getString("url"))
            }
        }
    }

    @Synchronized
    fun contains(url: String?) = url != null && items.any { same(it.url, url) }

    @Synchronized
    fun add(title: String, url: String) {
        if (!contains(url)) { items += Item(title.ifBlank { url }, url); save() }
    }

    @Synchronized
    fun remove(url: String) {
        if (items.removeAll { same(it.url, url) }) save()
    }

    @Synchronized
    fun toJson(): String = JSONArray().apply {
        items.forEach { put(JSONObject().put("title", it.title).put("url", it.url)) }
    }.toString()

    private fun save() = prefs.edit().putString(KEY, toJson()).apply()

    private fun same(a: String, b: String) = a.trimEnd('/') == b.trimEnd('/')

    companion object {
        private const val KEY = "bookmarks"
        private val DEFAULTS = listOf(
            Item("Google", "https://www.google.com/"),
            Item("YouTube", "https://www.youtube.com/"),
            Item("Wikipedia", "https://www.wikipedia.org/"),
        )
    }
}
