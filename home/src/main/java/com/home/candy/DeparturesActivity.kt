package com.home.candy

import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateFormat
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.time.Instant
import kotlin.concurrent.thread

/**
 * Full-screen departure board for the stops within walking distance of home. Updates every 30 s.
 * ◀ ▶ switch stops, the walk chip switches 350 / 500 m, OK on a departure plans to catch it:
 * Candy then says when to leave home and reminds you over whatever is playing.
 */
class DeparturesActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var title: TextView
    private lateinit var sub: TextView
    private lateinit var clock: TextView
    private lateinit var walkChip: TextView
    private lateinit var planBox: LinearLayout
    private lateinit var rows: LinearLayout
    private var stops: List<Departures.Stop> = emptyList()
    private var index = 0
    private var deps: List<Departures.Dep>? = null
    private var resumed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DepartureRows.town = Place.town(this)
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(56), px(30), px(56), px(20))
        }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        title = text("Departures", 32f, TEXT, bold = true)
        sub = text("Finding stops near home…", 15f, MUTED)
        titles.addView(title); titles.addView(sub)
        head.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        walkChip = TextView(this).apply {
            textSize = 15f; gravity = Gravity.CENTER; isFocusable = true; isClickable = true
            setBackgroundResource(R.drawable.chip); setTextColor(getColorStateList(R.color.chip_text))
            setPadding(px(16), 0, px(18), 0)
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_walk, 0, 0, 0)
            compoundDrawablePadding = px(8); compoundDrawableTintList = getColorStateList(R.color.chip_text)
            setOnClickListener {
                Departures.setRadius(this@DeparturesActivity, if (Departures.radius(this@DeparturesActivity) == 350) 500 else 350)
                findStops()
            }
        }
        head.addView(walkChip, LinearLayout.LayoutParams(-2, px(42)).apply { marginEnd = px(24) })
        clock = text("", 34f, TEXT).apply { typeface = Typeface.create("sans-serif-light", Typeface.NORMAL) }
        head.addView(clock)
        page.addView(head)
        planBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(planBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(14) })
        page.addView(View(this).apply { setBackgroundColor(0x33FFFFFF) }, LinearLayout.LayoutParams(-1, px(1)).apply {
            topMargin = px(14); bottomMargin = px(6)
        })
        rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(rows)
        setContentView(page)
        findStops()
    }

    private fun findStops() {
        val radius = Departures.radius(this)
        walkChip.text = "Walk ≤ $radius m"
        thread {
            val loc = Place.here(this)
            val list = if (loc != null) Departures.nearby(loc.latitude, loc.longitude, radius) else emptyList()
            runOnUiThread {
                stops = list
                index = list.indexOfFirst { it.id == Departures.chosen(this) }.coerceAtLeast(0)
                deps = null
                if (list.isEmpty()) { title.text = "Departures"; sub.text = "No stops within $radius m of home."; rows.removeAllViews() }
                else { show(); if (resumed) refresh.run() }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        CandyService.ownScreen(true)
        resumed = true
        tick.run()
        if (stops.isNotEmpty()) refresh.run()
    }

    override fun onPause() {
        CandyService.ownScreen(false)
        resumed = false
        handler.removeCallbacks(tick)
        handler.removeCallbacks(refresh)
        super.onPause()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        // ◀ ▶ change stop, unless focus is on the walk chip row where ◀ ▶ move focus.
        if (stops.size > 1 && event.repeatCount == 0 && currentFocus !== walkChip &&
            (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || keyCode == KeyEvent.KEYCODE_DPAD_LEFT)) {
            index = (index + if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else stops.size - 1) % stops.size
            Departures.choose(this, stops[index].id)
            deps = null
            show()
            refresh.run()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private val refresh = object : Runnable {
        override fun run() {
            handler.removeCallbacks(this)
            val stop = stops.getOrNull(index) ?: return
            thread {
                val d = Departures.next(stop.id, limit = 12)
                runOnUiThread { if (stops.getOrNull(index)?.id == stop.id) { deps = d; show() } }
            }
            handler.postDelayed(this, 30_000)
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            clock.text = DateFormat.format("HH:mm", System.currentTimeMillis())
            if (deps != null) show()
            handler.postDelayed(this, 15_000)
        }
    }

    private fun show() {
        val stop = stops.getOrNull(index) ?: return
        title.text = stop.name
        sub.text = "${stop.metres} m · ${Plan.walkMin(stop.metres)} min walk" +
            (if (stops.size > 1) "   ·   ◀ ${index + 1}/${stops.size} ▶" else "")
        showPlan()
        val focusedKey = (currentFocus?.tag as? String)
        rows.removeAllViews()
        val d = deps
        val plan = Plan.get(this)
        when {
            d == null -> rows.addView(text("Loading departures…", 18f, MUTED))
            d.isEmpty() -> rows.addView(text("No departures in the next while.", 18f, MUTED))
            else -> {
                rows.addView(DepartureRows.header(this, SCALE))
                val walk = Plan.walkMin(stop.metres)
                // Gone-by-the-time-you're-there trains are clutter; cancelled ones stay, marked.
                d.filter { it.cancelled || DepartureRows.urgency(it.time.epochSecond - (walk + Plan.SPARE_MIN) * 60L) != DepartureRows.Urgency.MISSED }
                    .take(if (plan != null) 6 else 8).forEach { dep ->
                val mine = plan != null && plan.stopId == stop.id && plan.matches(dep)
                rows.addView(selectable(DepartureRows.row(this, dep, scale = SCALE, walkMin = Plan.walkMin(stop.metres), planned = mine),
                    key(dep)) { choose(stop, dep, mine) })
            } }
        }
        if (focusedKey != null) rows.findViewWithTag<View>(focusedKey)?.requestFocus()
        else if (currentFocus == null) (0 until rows.childCount).map { rows.getChildAt(it) }.firstOrNull { it.isFocusable }?.requestFocus()
    }

    /** The plan banner: when to leave home for your train. */
    private fun showPlan() {
        planBox.removeAllViews()
        val t = Plan.get(this) ?: return
        val now = Instant.now().epochSecond
        val leave = Instant.ofEpochSecond(t.leaveAt)
        val inMin = Math.ceil((t.leaveAt - now) / 60.0).toInt()
        val u = DepartureRows.urgency(t.leaveAt, now)
        val banner = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(18), px(12), px(20), px(12))
            background = GradientDrawable().apply {
                cornerRadius = px(16).toFloat(); setColor(0x26FFFFFF)
                setStroke(px(2), if (t.cancelled || t.missed || (!t.leaving && DepartureRows.urgency(t.leaveAt) == DepartureRows.Urgency.MISSED)) PINK else MINT)
            }
        }
        banner.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_bell)
            imageTintList = ColorStateList.valueOf(if (t.cancelled || t.missed || (!t.leaving && DepartureRows.urgency(t.leaveAt) == DepartureRows.Urgency.MISSED)) PINK else MINT)
        }, LinearLayout.LayoutParams(px(26), px(26)))
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(14), 0, 0, 0) }
        val headline = when {
            t.missed -> "Your ${t.noun} ${t.line} already left at ${DepartureRows.HHMM.format(Instant.ofEpochSecond(t.departs))}: pick another"
            t.leaving -> "On your way: have a good trip"
            t.cancelled -> "Your ${t.noun} ${t.line} to ${DepartureRows.place(t.destination)} is cancelled: pick another"
            u == DepartureRows.Urgency.MISSED -> "Too late to walk there now: pick another"
            u == DepartureRows.Urgency.GO_NOW || inMin <= 0 -> "Leave now!"
            else -> "Leave home at ${DepartureRows.HHMM.format(leave)} · in $inMin min"
        }
        texts.addView(text(headline, 20f, TEXT, bold = true))
        texts.addView(text("${t.noun.replaceFirstChar { it.uppercase() }} ${t.line} to ${DepartureRows.place(t.destination)} · departs ${DepartureRows.HHMM.format(Instant.ofEpochSecond(t.departs))}" +
            " · Pl. ${t.platform} · ${t.walkMin} min walk + ${Plan.SPARE_MIN} min spare", 14f, MUTED))
        banner.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        planBox.addView(banner)
    }

    private fun choose(stop: Departures.Stop, d: Departures.Dep, mine: Boolean) {
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
        if (mine) {
            dialog.setTitle("Stop planning this ${DepartureRows.mode(d.product).noun}?")
                .setPositiveButton("Stop reminders") { _, _ -> Plan.clear(this); show() }
                .setNegativeButton("Keep", null)
        } else if (d.cancelled) {
            dialog.setTitle("This one is cancelled").setMessage("Pick another departure.").setPositiveButton("OK", null)
        } else {
            val t = Plan.from(stop, d)
            val leave = DepartureRows.HHMM.format(Instant.ofEpochSecond(t.leaveAt))
            dialog.setTitle("Catch the ${d.line} to ${DepartureRows.place(d.destination)}?")
                .setMessage("Departs ${DepartureRows.HHMM.format(d.time)} from ${stop.name}, Pl. ${d.platform}.\n\n" +
                    "Leave home at $leave (${t.walkMin} min walk + ${Plan.SPARE_MIN} min spare).\n" +
                    "Candy reminds you ${Plan.HEADS_UP_MIN} min before and when it's time, over whatever is playing, " +
                    "and follows delays.")
                .setPositiveButton("Catch this one") { _, _ -> Plan.set(this, t); show() }
                .setNegativeButton("Cancel", null)
        }
        dialog.show()
    }

    /** Wraps a row so it can take focus (soft highlight) and be chosen with OK. */
    private fun selectable(row: View, key: String, onClick: () -> Unit) = FrameLayout(this).apply {
        tag = key
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6) }
        isFocusable = true; isClickable = true
        addView(row)
        foreground = getDrawable(R.drawable.tile_ring)
        setOnClickListener { onClick() }
        setOnFocusChangeListener { v, has ->
            v.animate().scaleX(if (has) 1.01f else 1f).scaleY(if (has) 1.01f else 1f).setInterpolator(EASE).setDuration(160).start()
        }
    }

    private fun key(d: Departures.Dep) = "${d.line}|${d.planned.epochSecond}"

    private fun text(s: String, sp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = sp; setTextColor(color); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun px(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val TEXT = 0xFFFFF6FB.toInt()
        private const val MUTED = 0xFFCDB8E6.toInt()
        private const val MINT = 0xFF5CF2C8.toInt()
        private const val PINK = 0xFFFF7DBA.toInt()
        private val EASE = DecelerateInterpolator(2f)
        /** Board text size relative to Candy's card: big enough across the room, room for 8 rows. */
        private const val SCALE = 1.0f
    }
}
