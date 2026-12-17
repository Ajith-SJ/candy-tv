package com.home.candy

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Candy settings: one list, OK changes the focused row. */
class SettingsActivity : Activity() {

    private lateinit var list: LinearLayout
    private val prefs by lazy { CandyPrefs(this) }

    override fun onPause() {
        CandyService.ownScreen(false)
        super.onPause()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(180), px(40), px(180), px(40))
        }
        page.addView(HeaderClock.header(text("Candy settings", 32f, TEXT, bold = true)))
        page.addView(text("OK changes the selected setting", 14f, MUTED).apply { setPadding(0, px(4), 0, px(18)) })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(list)
        setContentView(ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(page) })
        build()
        list.getChildAt(1)?.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        CandyService.ownScreen(true)
        build()
    }

    private fun build() {
        val focused = (currentFocus?.tag as? String)
        list.removeAllViews()
        section("TV")
        row("android", "Android TV settings", "Wi-Fi, accounts, apps, display") { startActivity(Intent(android.provider.Settings.ACTION_SETTINGS)) }
        // After moving the Chromecast to another TV: the remote's volume, power and input follow it.
        row("remote", "Set up the remote for this TV", RemoteSync.tvBrand(this)?.let { "$it TV" } ?: "TV not recognised") {
            RemoteSync.start(this)?.let { android.widget.Toast.makeText(this, it, android.widget.Toast.LENGTH_LONG).show() }
        }
        section("Clock")
        row("clock", "Clock over films and apps", CandyPrefs.CLOCK_MODES[prefs.clockMode]) {
            // Off -> when using the remote -> always -> off
            prefs.clockMode = (prefs.clockMode + 1) % CandyPrefs.CLOCK_MODES.size; CandyService.refreshClock()
        }
        row("level", "Clock brightness", CandyPrefs.LEVELS[prefs.clockLevel], enabled = prefs.clockMode != CandyPrefs.CLOCK_OFF) {
            prefs.clockLevel = (prefs.clockLevel + 1) % CandyPrefs.LEVELS.size; CandyService.refreshClock()
        }
        row("saver", "Screensaver", CandyPrefs.SAVER_MODES[prefs.screensaverMode]) {
            prefs.screensaverMode = (prefs.screensaverMode + 1) % CandyPrefs.SAVER_MODES.size
        }
        section("Bedtime")
        row("bedtime", "Bedtime reminders", if (prefs.bedtime) "21:00 · 23:00 · countdown from 23:40" else "Off") {
            prefs.bedtime = !prefs.bedtime; Bedtime.schedule(this)
        }
        row("off", "Turn the TV off at midnight", if (prefs.bedtimeOff) "After 1 minute" else "Off", enabled = prefs.bedtime) {
            prefs.bedtimeOff = !prefs.bedtimeOff
        }
        section("Trains and buses")
        row("walk", "Stops within walking distance", "${Departures.radius(this)} m") {
            Departures.setRadius(this, if (Departures.radius(this) == 350) 500 else 350)
        }
        row("home", "Home location", Place.manual(this)?.label ?: "Automatic") { HomeLocation.choose(this) { build() } }
        section("Together")
        // Shows the Together widget at the bottom of the home screen, and the count on the screensaver.
        row("married", "Wedding day", Married.date(this)?.format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.ENGLISH))
            ?: "Not set") { Married.choose(this) { build() } }
        if (focused != null) list.findViewWithTag<View>(focused)?.requestFocus()
    }

    private fun section(title: String) {
        list.addView(text(title.uppercase(), 12f, MUTED).apply { letterSpacing = 0.14f; setPadding(px(4), px(18), 0, px(8)) })
    }

    private fun row(key: String, title: String, value: String, enabled: Boolean = true, onClick: () -> Unit) {
        val r = object : LinearLayout(this) { override fun hasOverlappingRendering() = false }.apply {
            tag = key
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(22), 0, px(22), 0)
            isFocusable = true; isClickable = true
            alpha = if (enabled) 1f else 0.45f
            background = GradientDrawable().apply { cornerRadius = px(14).toFloat(); setColor(0x14FFFFFF) }
            foreground = getDrawable(R.drawable.tile_ring)
            setOnClickListener { if (enabled) { onClick(); build() } }
            setOnFocusChangeListener { v, has ->
                (v.background as GradientDrawable).setColor(if (has) 0x2EFFFFFF else 0x14FFFFFF)
                v.animate().scaleX(if (has) 1.01f else 1f).scaleY(if (has) 1.01f else 1f).setInterpolator(EASE).setDuration(150).start()
            }
        }
        r.addView(text(title, 18f, TEXT), LinearLayout.LayoutParams(0, -2, 1f))
        r.addView(text(value, 16f, ACCENT).apply { gravity = Gravity.END })
        list.addView(r, LinearLayout.LayoutParams(-1, px(56)).apply { bottomMargin = px(8) })
    }

    private fun text(s: String, sp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = sp; setTextColor(color); maxLines = 1
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun px(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val TEXT = 0xFFFFF6FB.toInt()
        private const val MUTED = 0xFFCDB8E6.toInt()
        private const val ACCENT = 0xFF5CF2C8.toInt()
        private val EASE = DecelerateInterpolator(2f)
    }
}
