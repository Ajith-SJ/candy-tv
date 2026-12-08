package com.home.tvbrowser

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * TV view of a page full of posters (a site's film list, search results): the browser reads
 * the page's picture links (MainActivity.POSTERS_JS) and shows them as its own grid, moved
 * with the arrow keys like a TV app. OK opens one; the site's sections, its search and the
 * next page are buttons at the top and bottom. Works on any site whose lists are picture links.
 */
class PosterGrid(
    private val act: Activity,
    private val parent: FrameLayout,
    private val userAgent: () -> String,
    private val listener: Listener,
) {
    interface Listener {
        /** A poster: open it as a page (the grid closes). */
        fun onOpenItem(url: String)
        /** A section or the next page: another list (the grid stays, showing it once loaded). */
        fun onOpenList(url: String)
        fun onSearch()
        /** Show the website itself. */
        fun onWebsite()
        /** A picture Android can't decode (AVIF): the page decodes it for us, as a JPEG ([done] on the main thread). */
        fun decodeInPage(url: String, width: Int, done: (Bitmap?) -> Unit)
    }

    private val d = act.resources.displayMetrics.density
    private fun px(v: Int) = (v * d).toInt()
    private val main = Handler(Looper.getMainLooper())

    private val root = FrameLayout(act).apply {
        setBackgroundColor(BG); visibility = View.GONE; isClickable = true
    }
    private val scroll = ScrollView(act).apply { isFillViewport = true; clipChildren = false; isSmoothScrollingEnabled = true; isVerticalScrollBarEnabled = false }
    private val column = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL; setPadding(px(48), px(28), px(48), px(40)); clipChildren = false; clipToPadding = false
    }
    private val loading = TextView(act).apply {
        text = "Loading…"; textSize = 22f; setTextColor(MUTED); gravity = Gravity.CENTER; visibility = View.GONE
    }
    /** Which poster had focus, per list page, so Back to a list lands where you were. */
    private val lastFocus = HashMap<String, Int>()
    private val siteNames = HashMap<String, String>()
    private var pageUrl = ""

    val isShowing get() = root.visibility == View.VISIBLE

    /** The browser underneath (toolbar and page): out of the arrows' reach while the grid is up. */
    private val behind get() = parent.getChildAt(0) as? ViewGroup

    private fun setVisible(on: Boolean) {
        root.visibility = if (on) View.VISIBLE else View.GONE
        behind?.descendantFocusability = if (on) ViewGroup.FOCUS_BLOCK_DESCENDANTS else ViewGroup.FOCUS_BEFORE_DESCENDANTS
    }

    init {
        scroll.addView(column)
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        root.addView(loading, FrameLayout.LayoutParams(-1, -1))
        parent.addView(root, 1, FrameLayout.LayoutParams(-1, -1))   // over the page, under the video and the messages
    }

    /** A list page is loading: keep the grid up with a loading note instead of showing the site. */
    fun showLoading() {
        setVisible(true)
        loading.visibility = View.VISIBLE
        scroll.visibility = View.INVISIBLE
        loading.isFocusable = true
        loading.requestFocusFromTouch()
    }

    fun hide() {
        rememberFocus()
        setVisible(false)
    }

    /** [page] is POSTERS_JS's answer for [url]. */
    fun show(page: JSONObject, url: String) {
        rememberFocus()
        pageUrl = url
        column.removeAllViews()
        val items = page.optJSONArray("items")
        val n = items?.length() ?: 0

        // Header: site, page, and the buttons.
        val header = LinearLayout(act).apply { gravity = Gravity.CENTER_VERTICAL }
        val titles = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        // Search pages often lack the site's name: keep the one its other pages gave.
        val host = android.net.Uri.parse(url).host.orEmpty().removePrefix("www.")
        val site = page.optString("site").let { if (it.isEmpty() || it == host) siteNames[host] ?: host else it.also { n -> siteNames[host] = n } }
        page.put("site", site)
        titles.addView(TextView(act).apply {
            text = site; textSize = 30f; setTextColor(TEXT)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        titles.addView(TextView(act).apply {
            text = pageName(page.optString("title"), page.optString("site")) + "  ·  $n"
            textSize = 15f; setTextColor(MUTED); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        })
        header.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        if (page.optBoolean("search")) header.addView(button("🔍  Search") { listener.onSearch() })
        header.addView(button("Website") { listener.onWebsite() })
        column.addView(header)

        // The site's sections as a row of chips.
        val sections = page.optJSONArray("sections")
        if (sections != null && sections.length() > 0) {
            val row = LinearLayout(act)
            for (i in 0 until sections.length()) {
                val s = sections.getJSONObject(i)
                val here = s.optString("u").trimEnd('/') == url.substringBefore('#').trimEnd('/')
                row.addView(button(s.optString("t"), selected = here) { listener.onOpenList(s.optString("u")) })
            }
            column.addView(HorizontalScrollView(act).apply { isHorizontalScrollBarEnabled = false; addView(row) },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(16) })
        }

        // Quick filters (Movies · HD movies · Everything), then the posters.
        pageItems = (0 until n).map { items!!.getJSONObject(it) }
        val filterRow = LinearLayout(act)
        column.addView(filterRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(18) })
        val gridBox = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        column.addView(gridBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(18) })
        this.filterRow = filterRow; this.gridBox = gridBox
        val cards = renderGrid(null)

        page.optString("next").takeIf { it.isNotEmpty() && it.substringBefore('#') != url.substringBefore('#') }?.let { next ->
            column.addView(button("More  ›") { listener.onOpenList(next) },
                LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = px(8) })
        }

        loading.visibility = View.GONE
        scroll.visibility = View.VISIBLE
        setVisible(true)
        val focus = cards.getOrNull(lastFocus[url] ?: 0) ?: cards.firstOrNull() ?: filterRow.getChildAt(0) ?: header.getChildAt(header.childCount - 1)
        scroll.scrollTo(0, 0)
        // From touch mode (a pointer click) a plain requestFocus would leave nothing highlighted.
        focus.post { focus.requestFocusFromTouch() }
    }

    private var pageItems: List<JSONObject> = emptyList()
    private var filterRow: LinearLayout? = null
    private var gridBox: LinearLayout? = null

    private fun isFilm(o: JSONObject) = o.optBoolean("f", true)
    private fun isHd(o: JSONObject) = isFilm(o) && o.optString("q") == "HD"

    /**
     * Lays out the posters for the chosen filter ([pick] = the one pressed, null = the default):
     * films only by default, so episodes, trailers, live streams and shows stay out; HD films
     * only (no CAM copies); or everything. A page mostly about other things (a Web Series
     * section) starts on Everything. Returns the cards.
     */
    private fun renderGrid(pick: Int?): List<View> {
        val all = pageItems
        val films = all.count(::isFilm)
        val hd = all.count(::isHd)
        if (pick != null) filter = pick
        var shown = pick ?: filter
        if (pick == null) {
            if (shown != ALL && films * 3 < all.size) shown = ALL
            if (shown == HD_ONLY && hd == 0) shown = FILMS
            if (shown == FILMS && films == 0) shown = ALL
        }
        val list = when (shown) { FILMS -> all.filter(::isFilm); HD_ONLY -> all.filter(::isHd); else -> all }

        val row = filterRow!!
        row.removeAllViews()
        listOf(FILMS to "Movies  $films", HD_ONLY to "HD movies  $hd", ALL to "Everything  ${all.size}").forEach { (f, label) ->
            row.addView(button(label, selected = f == shown) {
                renderGrid(f)
                row.getChildAt(f)?.post { row.getChildAt(f)?.requestFocus() }
            })
        }

        // Pictures wider than tall are video stills (4 a row), otherwise posters (6 a row).
        val wide = all.count { it.optInt("w") > it.optInt("h") }
        val landscape = wide * 2 >= all.size
        val cols = if (landscape) 4 else 6
        val gap = px(22)
        val contentW = act.resources.displayMetrics.widthPixels - px(96)
        val cardW = (contentW - gap * (cols - 1)) / cols
        val imgH = if (landscape) cardW * 9 / 16 else cardW * 3 / 2

        val box = gridBox!!
        box.removeAllViews()
        val grid = GridLayout(act).apply { columnCount = cols; clipChildren = false; clipToPadding = false }
        val cards = ArrayList<View>()
        list.forEachIndexed { i, it ->
            val card = card(it, cardW, imgH) { listener.onOpenItem(it.optString("u")) }
            cards += card
            grid.addView(card, GridLayout.LayoutParams().apply {
                width = cardW; height = ViewGroup.LayoutParams.WRAP_CONTENT
                setMargins(0, 0, if (i % cols == cols - 1) 0 else gap, gap)
            })
        }
        box.addView(grid)
        if (list.isEmpty()) box.addView(TextView(act).apply {
            text = if (all.isEmpty()) "Nothing found on this page" else "None on this page: try Everything"
            textSize = 20f; setTextColor(MUTED); setPadding(0, px(30), 0, px(20))
        })
        return cards
    }

    private fun rememberFocus() {
        if (!isShowing || pageUrl.isEmpty()) return
        val f = root.findFocus() ?: return
        val grid = (f.parent as? GridLayout) ?: return
        lastFocus[pageUrl] = grid.indexOfChild(f)
    }

    private fun pageName(title: String, site: String): String {
        var t = title
        for (sep in listOf(" | ", " - ", " – ", " — ")) t = t.split(sep).firstOrNull { !it.contains(site, true) }?.trim() ?: t
        return t.ifEmpty { title }
    }

    private fun focusRing(radius: Float, fill: Int = 0) = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
            cornerRadius = radius; setColor(if (fill != 0) ACCENT else CARD_HI); setStroke(px(3), ACCENT)
        })
        addState(intArrayOf(), GradientDrawable().apply { cornerRadius = radius; setColor(if (fill != 0) fill else 0) })
    }

    private fun button(label: String, selected: Boolean = false, onClick: () -> Unit) = TextView(act).apply {
        text = label; textSize = 17f; gravity = Gravity.CENTER
        isFocusable = true; isClickable = true
        setPadding(px(20), px(9), px(20), px(9))
        background = focusRing(22 * d, if (selected) TEAL else CARD)
        setTextColor(android.content.res.ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(BG, TEXT)))
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(12) }
    }

    private fun card(item: JSONObject, w: Int, imgH: Int, onClick: () -> Unit): View {
        val title = item.optString("t")
        val card = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = true; isClickable = true
            setPadding(px(6), px(6), px(6), px(8))
            background = focusRing(16 * d)
            setOnClickListener { onClick() }
            setOnFocusChangeListener { v, has ->
                v.animate().scaleX(if (has) 1.07f else 1f).scaleY(if (has) 1.07f else 1f).setDuration(120).start()
                v.translationZ = if (has) 8 * d else 0f
            }
        }
        val frame = FrameLayout(act)
        val pic = ImageView(act).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply { cornerRadius = 12 * d; setColor(CARD) }
            clipToOutline = true
        }
        frame.addView(pic, FrameLayout.LayoutParams(-1, imgH))
        // Quality at a glance: HD, or CAM (a cinema recording).
        item.optString("q").takeIf { it.isNotEmpty() }?.let { q ->
            frame.addView(TextView(act).apply {
                text = q; textSize = 12f; setTextColor(0xFFFFFFFF.toInt())
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(px(8), px(2), px(8), px(2))
                background = GradientDrawable().apply { cornerRadius = 8 * d; setColor(if (q == "HD") TEAL else CAM_RED) }
            }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(px(8), px(8), 0, 0) })
        }
        card.addView(frame, LinearLayout.LayoutParams(-1, imgH))
        card.addView(TextView(act).apply {
            text = title; textSize = 15f; setTextColor(TEXT); maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            setPadding(px(4), px(8), px(4), 0)
        })
        listOf(item.optString("y"), item.optString("c")).filter { it.isNotEmpty() }.joinToString("  ·  ").takeIf { it.isNotEmpty() }?.let { meta ->
            card.addView(TextView(act).apply {
                text = meta; textSize = 12f; setTextColor(MUTED); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                setPadding(px(4), px(2), px(4), 0)
            })
        }
        val img = item.optString("i")
        load(pic, img, w)
        return card
    }

    // ---------------------------------------------------------------- pictures

    private fun load(view: ImageView, url: String, width: Int) {
        if (url.isEmpty()) return
        view.tag = url
        cache.get(url)?.let { view.setImageBitmap(it); return }
        val referer = pageUrl
        val ua = userAgent()   // read here: the page's settings belong to the main thread
        pool.execute {
            val bmp = runCatching { fetch(url, width, referer, ua) }.getOrNull()
            if (bmp == null) {
                main.post { if (view.tag == url) listener.decodeInPage(url, width) { b ->
                    if (b != null) { cache.put(url, b); if (view.tag == url) view.setImageBitmap(b) } } }
                return@execute
            }
            cache.put(url, bmp)
            main.post { if (view.tag == url) view.setImageBitmap(bmp) }
        }
    }

    private fun fetch(url: String, width: Int, referer: String, ua: String): Bitmap? {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 10000
        c.setRequestProperty("User-Agent", ua)
        if (referer.startsWith("http")) c.setRequestProperty("Referer", referer)
        return try {
            val bytes = c.inputStream.use { it.readBytes() }
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            var sample = 1
            while (o.outWidth / (sample * 2) >= width) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        } finally { c.disconnect() }
    }

    private companion object {
        val pool = Executors.newFixedThreadPool(4)
        val cache = object : LruCache<String, Bitmap>(40 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap) = value.byteCount
        }
        const val BG = 0xFF083635.toInt()
        const val CARD = 0xFF0B4645.toInt()
        const val CARD_HI = 0xFF0F5A58.toInt()
        const val TEXT = 0xFFF1F3E6.toInt()
        const val MUTED = 0xFF9DB8AE.toInt()
        const val ACCENT = 0xFFC8C96A.toInt()
        const val TEAL = 0xFF088B7D.toInt()
        const val CAM_RED = 0xFFC62F3B.toInt()
        const val FILMS = 0
        const val HD_ONLY = 1
        const val ALL = 2
        /** The filter you last chose; films only until then. Kept while the browser runs. */
        var filter = FILMS
    }
}
