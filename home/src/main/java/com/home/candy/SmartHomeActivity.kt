package com.home.candy

import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.concurrent.thread

/** Smart home: every device by room, with its live on/off state. Read locally; no account. */
class SmartHomeActivity : Activity() {

    private lateinit var shelf: Shelf
    private lateinit var page: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false; clipToPadding = false
            setPadding(px(56), px(34), px(56), px(120))
        }
        shelf = Shelf(this, null).apply { isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; addView(page) }
        setContentView(shelf)
        page.addView(HeaderClock.header(text("Smart home", 32f, TEXT, bold = true)))
        page.addView(text("Live on your home network · no account", 15f, MUTED).apply { setPadding(0, px(2), 0, px(14)) })
        page.addView(text("Reading devices…", 15f, MUTED))
        load()
    }

    override fun onResume() {
        super.onResume()
        CandyService.ownScreen(true)
        load()
    }

    override fun onPause() {
        CandyService.ownScreen(false)
        super.onPause()
    }

    private fun load() = thread {
        val states = SmartHome.scan(this)
        runOnUiThread { show(states) }
    }

    private fun show(states: List<SmartHome.Status>) {
        val focused = currentFocus?.tag as? String
        page.removeViews(2, page.childCount - 2)
        val on = states.count { it.state == SmartHome.State.ON || it.state == SmartHome.State.PLAYING }
        (page.getChildAt(1) as TextView).text =
            "Live on your home network · $on of ${states.size} on · no account"

        states.groupBy { it.thing.room }.forEach { (room, items) ->
            page.addView(text(room.uppercase(), 12f, MUTED).apply { letterSpacing = 0.14f; setPadding(px(4), px(22), 0, px(10)) })
            items.chunked(COLUMNS).forEach { row ->
                val line = LinearLayout(this).apply { clipChildren = false; clipToPadding = false }
                row.forEach { line.addView(deviceCard(it)) }
                repeat(COLUMNS - row.size) { line.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f).apply { marginEnd = px(16) }) }
                page.addView(line, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(14) })
            }
        }
        if (focused != null) page.findViewWithTag<View>(focused)?.requestFocus()
        else page.findViewWithTag<View>(states.firstOrNull()?.thing?.mac)?.requestFocus()
    }

    private fun deviceCard(s: SmartHome.Status): View {
        val card = focusCard()
        card.tag = s.thing.mac
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(16), 0, px(14), 0) }
        val badge = FrameLayout(this).apply { setBackgroundResource(R.drawable.icon_circle) }
        badge.addView(ImageView(this).apply {
            setImageResource(s.thing.kind.icon)
            imageTintList = ColorStateList.valueOf(if (lit(s.state)) s.thing.kind.tint else 0xFF6A5A86.toInt())
        }, FrameLayout.LayoutParams(px(24), px(24), Gravity.CENTER))
        row.addView(badge, LinearLayout.LayoutParams(px(48), px(48)))
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(14), 0, 0, 0) }
        texts.addView(text(s.thing.name, 16f, TEXT, bold = true))
        val dot = if (lit(s.state)) "●" else "○"
        val tint = if (lit(s.state)) MINT else MUTED
        texts.addView(text("$dot  ${label(s.state)}", 13f, tint).apply { setPadding(0, px(2), 0, 0) })
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(row, FrameLayout.LayoutParams(-1, -1))
        card.setOnClickListener { detail(s) }
        return card
    }

    private fun detail(s: SmartHome.Status) {
        val setup = when (s.thing.kind) {
            SmartHome.Kind.LIGHT -> "Switching and brightness need the one-time Tuya key (set up in Candy)."
            SmartHome.Kind.TV, SmartHome.Kind.SPEAKER -> "Control needs a one-time \"Allow\" on the device (accept with its remote)."
            SmartHome.Kind.HUB -> "Can receive announcements and cast; it has no local on/off."
        }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(s.thing.name)
            .setMessage("${s.thing.room} · ${label(s.state)}${s.ip?.let { "\n$it" } ?: "\nnot on the network now"}\n\n$setup")
            .setPositiveButton("OK", null)
            .show()
    }

    private fun lit(st: SmartHome.State) = st == SmartHome.State.ON || st == SmartHome.State.PLAYING
    private fun label(st: SmartHome.State) = when (st) {
        SmartHome.State.ON -> "On"; SmartHome.State.OFF -> "Off"
        SmartHome.State.STANDBY -> "Standby"; SmartHome.State.PLAYING -> "Playing"; SmartHome.State.UNKNOWN -> "—"
    }

    private fun focusCard() = FrameLayout(this).apply {
        layoutParams = LinearLayout.LayoutParams(0, px(96), 1f).apply { marginEnd = px(16) }
        setBackgroundResource(R.drawable.device_card)
        foreground = getDrawable(R.drawable.tile_ring)
        isFocusable = true; isClickable = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, px(18).toFloat())
        }
        clipToOutline = true
        setOnFocusChangeListener { v, has ->
            v.animate().scaleX(if (has) 1.05f else 1f).scaleY(if (has) 1.05f else 1f).setInterpolator(EASE).setDuration(160).start()
        }
    }

    private fun text(s: String, sp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = sp; setTextColor(color); maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun px(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val COLUMNS = 3
        private const val TEXT = 0xFFFFF6FB.toInt()
        private const val MUTED = 0xFFCDB8E6.toInt()
        private const val MINT = 0xFF5CF2C8.toInt()
        private val EASE = DecelerateInterpolator(2f)
    }
}
