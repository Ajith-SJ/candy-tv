package com.home.candy

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.service.dreams.DreamService
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * Candy's screensaver: a big clock and date, India time, weather, the next departures and what's
 * playing, on black. Any key ends it. Pick it once with
 * `settings put secure screensaver_components com.home.candy/.CandyDream`.
 *
 * Kept still and cheap: it redraws once a minute (once a second only for a playing song's progress
 * line), and the whole layout drifts every minute and is dimmed (more at night) so nothing burns
 * into the OLED panel.
 */
class CandyDream : DreamService() {
    private val handler = Handler(Looper.getMainLooper())
    private val weather by lazy { Weather(this, getSharedPreferences("candy", MODE_PRIVATE)) }
    private lateinit var content: LinearLayout
    private lateinit var time: TextView
    private lateinit var date: TextView
    private lateinit var info: TextView
    private lateinit var timer: TextView
    private lateinit var now: LinearLayout
    private lateinit var nowArt: ImageView
    private lateinit var nowTitle: TextView
    private lateinit var nowArtist: TextView
    private lateinit var nowBar: View
    private lateinit var nowLabel: TextView
    private lateinit var deps: LinearLayout

    private var stops: List<Departures.Stop> = emptyList()
    private var depStop: Departures.Stop? = null
    private var depList: List<Departures.Dep>? = null
    private var lastMinute = -1L
    private var nowKey = ""
    @Volatile private var fetching = false
    private var startedAt = 0L
    /** Always-on look: dim and sparse. Else the screensaver look: brighter, with art and row cards. */
    private var aod = false

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        isScreenBright = true
        DepartureRows.town = Place.town(this)
        setContentView(build())
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        // Its own big clock: no corner clock on top.
        CandyService.ownScreen(true)
        lastMinute = -1
        startedAt = System.currentTimeMillis()
        handler.post(tick)
        handler.post(refresh)
    }

    override fun onDreamingStopped() {
        handler.removeCallbacksAndMessages(null)
        CandyService.ownScreen(false)
        super.onDreamingStopped()
    }

    // ---------------------------------------------------------------- layout

    private fun build(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(0xFF000000.toInt()) }
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(56), dp(40), dp(56), dp(36)) }

        val top = LinearLayout(this).apply { gravity = Gravity.BOTTOM }
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        time = label("", 150f, TEXT).apply { typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL); fontFeatureSettings = "tnum" }
        date = label("", 24f, MUTED).apply { typeface = Typeface.create("sans-serif-light", Typeface.NORMAL) }
        info = label("", 18f, MUTED).apply { compoundDrawablePadding = dp(8) }
        timer = label("", 16f, GOLD).apply { visibility = View.GONE }
        left.addView(time)
        left.addView(date, LinearLayout.LayoutParams(-2, -2).apply { topMargin = -dp(6) })
        left.addView(info, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(10) })
        left.addView(timer, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) })
        top.addView(left, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(buildNow(), LinearLayout.LayoutParams(dp(380), -2))
        content.addView(top, LinearLayout.LayoutParams(-1, -2))

        deps = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        content.addView(View(this), LinearLayout.LayoutParams(-1, 0, 1f))
        content.addView(deps, LinearLayout.LayoutParams(-1, -2))

        root.addView(content, FrameLayout.LayoutParams(-1, -1))
        return root
    }

    /** Album art and the song, with a thin progress line; hidden when nothing plays. */
    private fun buildNow(): View {
        now = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE }
        nowArt = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(0xFF1A1A1A.toInt()) }
        }
        now.addView(nowArt, LinearLayout.LayoutParams(dp(120), dp(120)).apply { marginEnd = dp(18) })
        val text = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        nowLabel = label("NOW PLAYING", 10f, PINK).apply { letterSpacing = 0.14f; typeface = Typeface.DEFAULT_BOLD }
        text.addView(nowLabel)
        nowTitle = label("", 20f, TEXT).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }
        nowArtist = label("", 15f, MUTED)
        text.addView(nowTitle, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        text.addView(nowArtist)
        val track = FrameLayout(this).apply { background = GradientDrawable().apply { cornerRadius = dp(2).toFloat(); setColor(0x33FFFFFF) } }
        nowBar = View(this).apply {
            background = GradientDrawable().apply { cornerRadius = dp(2).toFloat(); setColor(PINK) }
            pivotX = 0f
        }
        track.addView(nowBar, FrameLayout.LayoutParams(-1, -1))
        text.addView(track, LinearLayout.LayoutParams(-1, dp(3)).apply { topMargin = dp(10) })
        now.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
        return now
    }

    // ---------------------------------------------------------------- updates

    /** Every second: the song's progress; on each new minute, the clock, the rows' countdowns and a small drift. */
    private val tick = object : Runnable {
        override fun run() {
            val minute = System.currentTimeMillis() / 60_000
            if (minute != lastMinute) {
                lastMinute = minute
                aod = when (CandyPrefs(this@CandyDream).screensaverMode) {
                    CandyPrefs.SAVER_ONLY -> false
                    CandyPrefs.SAVER_AOD -> true
                    else -> System.currentTimeMillis() - startedAt >= AOD_AFTER_MS
                }
                nowArt.visibility = if (aod) View.GONE else View.VISIBLE
                showClock()
                showDepartures()
                drift()
            }
            val playing = showNow()
            // Nothing moving on screen: wake up at the next minute only.
            val wait = if (playing) 1000L else 60_000L - System.currentTimeMillis() % 60_000L + 50
            handler.postDelayed(this, wait)
        }
    }

    /** Weather and departures from the network, every minute (weather itself is cached for 30). */
    private val refresh = object : Runnable {
        override fun run() {
            handler.postDelayed(this, 60_000)
            if (fetching) return
            fetching = true
            thread {
                try {
                    if (weather.isStale) weather.fetch()
                    if (stops.isEmpty()) {
                        val loc = Place.here(this@CandyDream)
                        stops = if (loc != null) Departures.nearby(loc.latitude, loc.longitude, Departures.radius(this@CandyDream)) else emptyList()
                    }
                    val stop = stops.firstOrNull { it.id == Departures.chosen(this@CandyDream) } ?: stops.firstOrNull()
                    val list = stop?.let { Departures.next(it.id, limit = 10) }
                    handler.post {
                        if (list != null) { depStop = stop; depList = list }
                        showClock(); showDepartures()
                    }
                } finally { fetching = false }
            }
        }
    }

    private fun showClock() {
        val t = LocalDateTime.now()
        time.text = String.format(Locale.ROOT, "%02d:%02d", t.hour, t.minute)
        date.text = t.format(DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.getDefault()))
        val india = ZonedDateTime.now(ZoneId.of("Asia/Kolkata"))
        val w = weather.text?.replace(Regex("\\s*↑\\S+\\s*↓\\S+"), "")?.trim()
        info.text = listOfNotNull(
            String.format(Locale.ROOT, "India %02d:%02d", india.hour, india.minute),
            w?.replace(Regex("\\s{2,}"), " "),
        ).joinToString("    ·    ")
        info.setCompoundDrawablesRelative(if (w != null) icon(weather.icon, 20, MUTED) else null, null, null, null)
        val left = listOfNotNull(
            Timers.left(this, Timers.TIMER)?.let { "Timer · $it" },
            Timers.left(this, Timers.SLEEP)?.let { "Sleep · $it" },
        )
        timer.visibility = if (left.isEmpty()) View.GONE else View.VISIBLE
        timer.text = left.joinToString("    ")
    }

    /** True while a song plays (the progress line needs a tick a second). */
    private fun showNow(): Boolean {
        val m = NowPlaying.pick(this)
        if (m == null) { now.visibility = View.GONE; nowKey = ""; return false }
        now.visibility = View.VISIBLE
        val title = NowPlaying.title(m)
        val key = "${m.packageName}|$title"
        if (key != nowKey) {
            nowKey = key
            nowTitle.text = title
            nowArtist.text = NowPlaying.artist(m)
            val bmp = NowPlaying.art(m)
            val uri = NowPlaying.artUri(m)
            nowArt.tag = null
            when {
                bmp != null -> nowArt.setImageBitmap(bmp)
                uri != null -> Images.load(uri, nowArt, maxW = dp(120))
                else -> nowArt.setImageDrawable(null)
            }
        }
        val dur = NowPlaying.durationMs(m)
        nowBar.scaleX = if (dur > 0) (NowPlaying.positionMs(m).toFloat() / dur).coerceIn(0f, 1f) else 0f
        val playing = NowPlaying.isPlaying(m)
        now.alpha = if (playing) 1f else 0.55f
        nowLabel.text = if (playing) "NOW PLAYING" else "PAUSED"
        return playing
    }

    /** The next three you can still make, with the full board's rows (leave-home time first). */
    private fun showDepartures() {
        val stop = depStop
        val list = depList
        deps.removeAllViews()
        if (stop == null || list == null) { deps.visibility = View.GONE; return }
        val walk = Plan.walkMin(stop.metres)
        val plan = Plan.get(this)
        val usable = list.filter {
            DepartureRows.urgency(it.time.epochSecond - (walk + Plan.SPARE_MIN) * 60L) != DepartureRows.Urgency.MISSED
        }.take(if (aod) 2 else 3)
        deps.visibility = View.VISIBLE
        deps.addView(label("DEPARTURES · ${stop.name.uppercase(Locale.getDefault())}   ·   $walk min walk", 11f, GOLD).apply {
            letterSpacing = 0.12f; typeface = Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        if (usable.isEmpty()) {
            deps.addView(label("No departures in the next hour", 16f, MUTED))
            return
        }
        usable.forEachIndexed { i, d ->
            // Always-on: no grey card behind each row (on an OLED, a lit rectangle that barely moves).
            deps.addView(DepartureRows.row(this, d, 1f, walk, plan?.matches(d) == true).apply { if (aod) background = null },
                LinearLayout.LayoutParams(-1, -2).apply { if (i > 0) topMargin = dp(6) })
        }
    }

    /** A few pixels somewhere else each minute, so the clock never sits in one place for hours. */
    private fun drift() {
        // OLED: dimmed, more so in always-on and at night; always-on also wanders further.
        val h = LocalDateTime.now().hour
        val night = h >= 23 || h < 7
        content.alpha = when {
            aod -> if (night) 0.3f else 0.5f
            else -> if (night) 0.55f else 0.85f
        }
        val range = if (aod) 40 else 16
        content.translationX = Random.nextInt(-range, range + 1) * resources.displayMetrics.density
        content.translationY = Random.nextInt(-range, range + 1) * resources.displayMetrics.density
    }

    private fun label(s: String, sp: Float, color: Int) = TextView(this).apply {
        text = s; textSize = sp; setTextColor(color); includeFontPadding = false; isSingleLine = sp < 20f
    }

    private fun icon(res: Int, sizeDp: Int, tint: Int) =
        getDrawable(res)!!.mutate().apply { setTint(tint); setBounds(0, 0, dp(sizeDp), dp(sizeDp)) }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val TEXT = 0xFFF2ECF5.toInt()
        private const val MUTED = 0xFFB3A3C7.toInt()
        private const val GOLD = 0xFFF2C879.toInt()
        private const val PINK = 0xFFFF7DBA.toInt()
        /** How far the layout may wander, in dp each way. */
        /** In "screensaver, then always-on", when it changes over. */
        private const val AOD_AFTER_MS = 10 * 60_000L
    }
}
