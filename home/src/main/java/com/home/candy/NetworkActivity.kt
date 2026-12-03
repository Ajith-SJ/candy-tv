package com.home.candy

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Home network in detail: live numbers on top, data used per day, then every connected device
 * as a card (what it is, maker and model, address). OK on a device renames it.
 */
class NetworkActivity : Activity() {

    private lateinit var shelf: Shelf
    private lateinit var page: LinearLayout
    private lateinit var stats: LinearLayout
    private lateinit var chartBox: LinearLayout
    private lateinit var deviceTitle: TextView
    private lateinit var grid: LinearLayout

    private var hosts: List<HomeNetwork.Device> = emptyList()
    private var said: Map<String, Mdns.Info> = emptyMap()

    override fun onResume() {
        super.onResume()
        CandyService.ownScreen(true)
    }

    override fun onPause() {
        CandyService.ownScreen(false)
        super.onPause()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false; clipToPadding = false
            setPadding(px(56), px(34), px(56), px(160))
        }
        shelf = Shelf(this, null).apply {
            isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER
            addView(page)
        }
        setContentView(shelf)
        // Glide the page so the focused card sits comfortably on screen.
        shelf.viewTreeObserver.addOnGlobalFocusChangeListener { _, now -> if (now != null) follow(now) }

        page.addView(HeaderClock.header(text("Home network", 32f, TEXT, bold = true)))
        page.addView(text("Live from your FRITZ!Box", 15f, MUTED).apply { setPadding(0, px(2), 0, px(18)) })
        stats = LinearLayout(this).apply { clipChildren = false; clipToPadding = false }
        page.addView(stats)
        chartBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.panel)
            setPadding(px(26), px(20), px(26), px(22))
        }
        page.addView(chartBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(22) })
        deviceTitle = text("Devices", 22f, TEXT, bold = true).apply { setPadding(0, px(30), 0, px(4)) }
        page.addView(deviceTitle)
        page.addView(text("Press OK on a device to rename it, or to mark your phone for train reminders", 14f, MUTED).apply { setPadding(0, 0, 0, px(8)) })
        grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        page.addView(grid)

        statTiles(null, null)
        load()
    }

    /** Router first (quick), then what devices say about themselves and their makers (a few seconds). */
    private fun load() = thread {
        val t = HomeNetwork.traffic()
        if (t != null) NetLog.record(this, t)
        val scanned = HomeNetwork.devices()
        val h = scanned.orEmpty()
        val first = Devices.build(this, h, emptyMap())   // off the main thread: may look up makers
        runOnUiThread {
            hosts = h
            statTiles(t, scanned?.size)
            chart()
            devices(first, focus = true)
        }
        val m = Mdns.scan(this, h.map { it.ip })
        val built = Devices.build(this, h, m)
        runOnUiThread { said = m; devices(built, focus = false) }
    }

    // ---------------------------------------------------------------- top

    private fun statTiles(t: NetInfo?, connected: Int?) {
        stats.removeAllViews()
        val today = NetLog.today(this)
        val since = NetLog.startedToday(this)?.let { "since " + android.text.format.DateFormat.format("HH:mm", it) } ?: "today"
        stats.addView(stat(R.drawable.ic_wifi, MINT, connected?.toString() ?: "–", "connected right now"))
        stats.addView(stat(R.drawable.ic_activity, SKY, t?.let { Fmt.mbit(it.downBytesPerSec) } ?: "–",
            t?.let { "download now · ${Fmt.mbit(it.upBytesPerSec)} up" } ?: "speed now"))
        stats.addView(stat(R.drawable.ic_download, LEMON, today?.let { Fmt.gb(it.down + it.up) } ?: "–", "data used $since"))
    }

    private fun stat(icon: Int, tint: Int, value: String, what: String): View {
        val first = stats.childCount == 0
        val card = focusCard(LinearLayout.LayoutParams(0, px(118), 1f).apply { if (!first) marginStart = px(18) })
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(px(22), 0, px(16), 0)
        }
        box.addView(ImageView(this).apply { setImageResource(icon); imageTintList = ColorStateList.valueOf(tint) },
            LinearLayout.LayoutParams(px(24), px(24)))
        box.addView(text(value, 30f, TEXT, bold = true).apply { setPadding(0, px(4), 0, 0) })
        box.addView(text(what, 13f, MUTED))
        card.addView(box, FrameLayout.LayoutParams(-1, -1))
        return card
    }

    private fun chart() {
        chartBox.removeAllViews()
        chartBox.addView(text("Data used, last 7 days", 19f, TEXT, bold = true))
        chartBox.addView(text("Pink: downloaded   ·   Green: uploaded   ·   whole home", 13f, MUTED))
        // Always the last 7 days, oldest first; days before counting began are empty.
        val known = NetLog.days(this).associateBy { it.date }
        val days = (6 downTo 0).map { back ->
            val date = NetLog.day(System.currentTimeMillis() - back * 86_400_000L)
            known[date] ?: NetLog.Day(date, 0, 0)
        }.takeIf { list -> list.any { it.down + it.up > 0 } }.orEmpty()
        if (days.isEmpty()) {
            chartBox.addView(text("Counting has just started: the chart fills in from tomorrow.", 15f, MUTED).apply { setPadding(0, px(16), 0, px(8)) })
        } else {
            chartBox.addView(Bars(this, days), LinearLayout.LayoutParams(-1, px(190)))
        }
        NetLog.startedToday(this)?.let {
            chartBox.addView(text("Counting began today at " + android.text.format.DateFormat.format("HH:mm", it) +
                ", so today covers part of the day.", 12f, MUTED))
        }
    }

    // ---------------------------------------------------------------- devices

    private fun devices(list: List<Devices.Dev>, focus: Boolean) {
        val focusedMac = (currentFocus?.tag as? String)
        deviceTitle.text = "Devices (${list.size})"
        grid.removeAllViews()
        list.chunked(COLUMNS).forEach { row ->
            val line = LinearLayout(this).apply { clipChildren = false; clipToPadding = false }
            row.forEach { d -> line.addView(deviceCard(d)) }
            repeat(COLUMNS - row.size) { line.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f).apply { marginEnd = px(16) }) }
            grid.addView(line, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(14) })
        }
        if (focusedMac != null) grid.findViewWithTag<View>(focusedMac)?.requestFocus()
        else if (focus) stats.getChildAt(0)?.requestFocus()
    }

    private fun deviceCard(d: Devices.Dev): View {
        val card = focusCard(LinearLayout.LayoutParams(0, px(112), 1f).apply { marginEnd = px(16) })
        card.tag = d.mac
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(16), 0, px(14), 0)
        }
        val badge = FrameLayout(this).apply { setBackgroundResource(R.drawable.icon_circle) }
        badge.addView(ImageView(this).apply {
            setImageResource(d.kind.icon); imageTintList = ColorStateList.valueOf(d.kind.tint)
        }, FrameLayout.LayoutParams(px(24), px(24), Gravity.CENTER))
        row.addView(badge, LinearLayout.LayoutParams(px(48), px(48)))
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(14), 0, 0, 0) }
        texts.addView(text(d.title, 16f, TEXT, bold = true).apply { maxLines = 2 })
        texts.addView(text(d.subtitle, 12f, MUTED).apply { setPadding(0, px(2), 0, 0) })
        val where = when {
            Devices.myPhone(this) == d.mac -> "Your phone"
            d.thisTv -> "This TV"
            d.wifi -> "Wi-Fi"
            else -> "Cable"
        }
        val mine = Devices.myPhone(this) == d.mac
        texts.addView(text("$where · ${d.ip}", 12f, if (mine) MINT else MUTED).apply {
            if (!mine) alpha = 0.75f; setPadding(0, px(4), 0, 0)
        })
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(row, FrameLayout.LayoutParams(-1, -1))
        card.setOnClickListener { deviceMenu(d) }
        return card
    }

    /** OK on a device: rename it, or mark it as your phone (how Candy knows you've left for a train). */
    private fun deviceMenu(d: Devices.Dev) {
        val mine = Devices.myPhone(this) == d.mac
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(d.title)
            .setItems(arrayOf("Rename", if (mine) "Not my phone" else "This is my phone")) { _, i ->
                if (i == 0) rename(d)
                else { Devices.setMyPhone(this, if (mine) null else d.mac); refresh() }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun rename(d: Devices.Dev) {
        val input = EditText(this).apply {
            setText(if (d.custom) d.title else ""); hint = d.title; setSingleLine()
            setSelection(text.length)
        }
        val box = FrameLayout(this).apply { setPadding(px(24), px(8), px(24), 0); addView(input) }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Name this device")
            .setMessage("${d.subtitle}\n${d.ip}")
            .setView(box)
            .setPositiveButton("Save") { _, _ -> Devices.rename(this, d.mac, input.text.toString()); refresh() }
            .setNeutralButton("Original name") { _, _ -> Devices.rename(this, d.mac, null); refresh() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun refresh() = thread {
        val built = Devices.build(this, hosts, said)
        runOnUiThread { devices(built, focus = false) }
    }

    // ---------------------------------------------------------------- shared

    /** Rounded glass card that lifts a little with a white ring when focused, like Candy's tiles. */
    private fun focusCard(lp: LinearLayout.LayoutParams) = FrameLayout(this).apply {
        layoutParams = lp
        setBackgroundResource(R.drawable.device_card)
        foreground = getDrawable(R.drawable.tile_ring)
        isFocusable = true; isClickable = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) =
                outline.setRoundRect(0, 0, view.width, view.height, px(18).toFloat())
        }
        clipToOutline = true
        setOnFocusChangeListener { v, has ->
            val s = if (has) 1.05f else 1f
            v.animate().scaleX(s).scaleY(s).setInterpolator(LIFT).setDuration(if (has) 200 else 150).start()
        }
    }

    private fun follow(v: View) {
        var top = 0
        var x: View? = v
        while (x != null && x !== page) { top += x.top; x = x.parent as? View }
        val max = (page.height - shelf.height).coerceAtLeast(0)
        glide(shelf, 0, (top - px(150)).coerceIn(0, max))
    }

    private fun text(s: String, sp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = sp; setTextColor(color); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun px(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** One bar per day: downloads in candy pink (today brighter), uploads as a thin mint bar beside it. */
    private class Bars(c: Context, val days: List<NetLog.Day>) : View(c) {
        private val d = c.resources.displayMetrics.density
        private val down = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xB3FF5CA8.toInt() }
        private val downToday = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFF5CA8.toInt() }
        private val up = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = MINT }
        private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = MUTED; textSize = 13 * d; textAlign = Paint.Align.CENTER }
        private val value = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TEXT; textSize = 14 * d; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD
        }
        private val today = NetLog.day(System.currentTimeMillis())
        private val parse = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
        private val dayName = SimpleDateFormat("EEE d", Locale.ENGLISH)

        override fun onDraw(canvas: Canvas) {
            val max = days.maxOf { maxOf(it.down, it.up) }.coerceAtLeast(1)
            val slot = width / 7f
            val top = 30 * d
            val bottom = height - 24 * d
            days.forEachIndexed { i, day ->
                val cx = slot * i + slot / 2
                val bw = slot * 0.34f
                val h = ((bottom - top) * day.down / max).coerceAtLeast(3 * d)
                canvas.drawRoundRect(RectF(cx - bw / 2 - 5 * d, bottom - h, cx + bw / 2 - 5 * d, bottom), 7 * d, 7 * d,
                    if (day.date == today) downToday else down)
                val hu = ((bottom - top) * day.up / max).coerceAtLeast(3 * d)
                canvas.drawRoundRect(RectF(cx + bw / 2, bottom - hu, cx + bw / 2 + 8 * d, bottom), 4 * d, 4 * d, up)
                if (day.down + day.up > 0) canvas.drawText(Fmt.gb(day.down + day.up), cx, bottom - maxOf(h, hu) - 8 * d, value)
                val name = if (day.date == today) "Today" else runCatching { dayName.format(parse.parse(day.date)!!) }.getOrDefault(day.date)
                canvas.drawText(name, cx, height - 4 * d, label)
            }
        }
    }

    companion object {
        private const val COLUMNS = 3
        private val LIFT = DecelerateInterpolator(2f)
        private const val TEXT = 0xFFFFF6FB.toInt()
        private const val MUTED = 0xFFCDB8E6.toInt()
        private const val MINT = 0xFF5CF2C8.toInt()
        private const val SKY = 0xFF5CC8FF.toInt()
        private const val LEMON = 0xFFFFE45C.toInt()
    }
}
