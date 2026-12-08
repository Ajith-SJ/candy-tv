package com.home.candy

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.time.Instant
import kotlin.concurrent.thread

/**
 * The train (or bus) you picked, as a banner at the top of every screen, from the moment you
 * pick it until you leave: "S2 to Erding · leave in 12 min (18:30) · departs 18:42 · Pl. 2".
 * It turns yellow 5 minutes before leave time and pink at leave time, and follows the live
 * times (checked every 2 minutes), so a delay or cancellation shows here first.
 * Shown by Candy's helper service (accessibility overlay), so it is over any app, display only:
 * it never takes the remote. Steps aside while a Candy card is up (the card says the same).
 */
object TripBanner {
    private val main = Handler(Looper.getMainLooper())
    private var view: LinearLayout? = null
    private var icon: ImageView? = null
    private var text: TextView? = null
    private var host: Context? = null
    private var lastLive = 0L

    private const val NORMAL = 0xE6241040.toInt()
    private const val SOON = 0xFFFFE45C.toInt()
    private const val NOW = 0xFFFF7DBA.toInt()
    private const val LIVE_MS = 2 * 60_000L

    /** Starts with Candy's helper service. */
    fun start(c: Context) {
        host = c
        refresh()
    }

    fun stop() {
        main.removeCallbacks(tick)
        view?.let { v -> runCatching { host?.getSystemService(WindowManager::class.java)?.removeView(v) } }
        view = null; host = null
    }

    /** Re-reads the plan now (it was picked, changed or dropped). Any thread. */
    fun refresh() {
        main.post { main.removeCallbacks(tick); tick.run() }
    }

    private val tick = object : Runnable {
        override fun run() {
            val c = host ?: return
            val t = Plan.get(c)?.takeIf { !it.leaving && !it.missed }
            if (t == null) { hide(); main.postDelayed(this, 60_000); return }
            if (Overlay.visible) hide() else show(c, t)
            liveCheck(c, t)
            main.postDelayed(this, 5_000)
        }
    }

    private fun show(c: Context, t: Plan.Trip) {
        val v = view ?: create(c)
        val now = Instant.now().epochSecond
        val leaveIn = Math.ceil((t.leaveAt - now) / 60.0).toLong()
        val departsIn = Math.ceil((t.departs - now) / 60.0).toLong()
        val hhmm = { e: Long -> DepartureRows.HHMM.format(Instant.ofEpochSecond(e)) }
        val delay = t.expected?.let { (it - t.planned) / 60 }?.takeIf { it > 0 }?.let { " (+$it)" }.orEmpty()
        val what = "${t.line} to ${DepartureRows.place(t.destination)}"
        val platform = if (t.platform.isNotEmpty()) " · Pl. ${t.platform}" else ""
        val (msg, color) = when {
            t.cancelled -> "$what is cancelled" to NOW
            leaveIn > 60 -> "$what · leave at ${hhmm(t.leaveAt)} · departs ${hhmm(t.departs)}$delay$platform" to NORMAL
            leaveIn > Plan.HEADS_UP_MIN -> "$what · leave in $leaveIn min (${hhmm(t.leaveAt)}) · departs ${hhmm(t.departs)}$delay$platform" to NORMAL
            leaveIn > 0 -> "Leave in $leaveIn min · $what · departs ${hhmm(t.departs)}$delay$platform" to SOON
            departsIn > 0 -> "Leave now! $what departs in $departsIn min (${hhmm(t.departs)})$delay$platform" to NOW
            else -> "$what has left (${hhmm(t.departs)})" to NOW
        }
        val dark = color == NORMAL
        text?.text = msg
        text?.setTextColor(if (dark) 0xFFFFF6FB.toInt() else 0xFF241040.toInt())
        icon?.setImageResource(t.icon)
        icon?.imageTintList = ColorStateList.valueOf(if (dark) 0xFF5CF2C8.toInt() else 0xFF241040.toInt())
        (v.background as GradientDrawable).setColor(color)
        v.visibility = View.VISIBLE
    }

    /** Live times every 2 minutes while shown: a delay moves the leave time, a cancellation shows. */
    private fun liveCheck(c: Context, t: Plan.Trip) {
        val now = System.currentTimeMillis()
        if (now - lastLive < LIVE_MS || t.departs * 1000 < now) return
        lastLive = now
        thread {
            val dep = Departures.next(t.stopId, limit = 30)?.firstOrNull { t.matches(it) } ?: return@thread
            val fresh = Plan.get(c) ?: return@thread
            if (!fresh.matches(dep)) return@thread
            val expected = dep.expected?.epochSecond
            if (expected != fresh.expected || dep.cancelled != fresh.cancelled) {
                fresh.expected = expected; fresh.cancelled = dep.cancelled
                Plan.update(c, fresh)
                Plan.schedule(c, fresh)   // the reminders move with it
                refresh()
            }
        }
    }

    /** Hidden, not removed: adding or removing a window over playing video flickers on this TV. */
    private fun hide() {
        view?.visibility = View.GONE
    }

    private fun create(c: Context): LinearLayout {
        val d = c.resources.displayMetrics.density
        fun px(v: Int) = (v * d).toInt()
        val v = LinearLayout(c).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(18), px(8), px(22), px(8))
            background = GradientDrawable().apply { cornerRadius = 22 * d; setColor(NORMAL) }
        }
        val i = ImageView(c)
        v.addView(i, LinearLayout.LayoutParams(px(24), px(24)).apply { marginEnd = px(12) })
        val tv = TextView(c).apply {
            textSize = 18f; maxLines = 1
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        v.addView(tv)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = px(14); windowAnimations = 0 }
        runCatching { c.getSystemService(WindowManager::class.java).addView(v, lp) }
        view = v; icon = i; text = tv
        return v
    }
}
