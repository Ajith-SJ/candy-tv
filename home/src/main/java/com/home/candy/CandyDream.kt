package com.home.candy

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.service.dreams.DreamService
import android.text.SpannableStringBuilder
import android.text.TextUtils
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * Candy's screensaver: the time and date, India time, weather, birthday countdowns, the next
 * departures and what's playing, on black. Any key ends it. Pick it once with
 * `settings put secure screensaver_components com.home.candy/.CandyDream`.
 *
 * Laid out on a fixed grid (960 x 540 dp): a left column (x 64-520) and a right one (x 552-896), a
 * top band for time and people and a bottom band for live information, both bands' headers on one
 * line. Every block has its own slot, so nothing shifts when another one is missing.
 *
 * Kept still and cheap for the OLED: it redraws once a minute (once a second only for a playing
 * song's progress line), drifts every minute and is dimmed, more at night. After 10 minutes it
 * becomes the sparser, dimmer always-on display (see CandyPrefs.screensaverMode).
 */
class CandyDream : DreamService() {
    private val handler = Handler(Looper.getMainLooper())
    private val weather by lazy { Weather(this, getSharedPreferences("candy", MODE_PRIVATE)) }
    private lateinit var content: FrameLayout
    private lateinit var time: TextView
    private lateinit var india: TextView
    private lateinit var date: TextView
    private lateinit var weatherIcon: ImageView
    private lateinit var weatherText: TextView
    private lateinit var weatherDot: TextView
    private lateinit var timer: TextView
    private lateinit var birthdays: LinearLayout
    private lateinit var married: LinearLayout
    private lateinit var deps: LinearLayout
    private lateinit var now: FrameLayout
    private lateinit var nowLabel: TextView
    private lateinit var nowArt: ImageView
    private lateinit var nowText: LinearLayout
    private lateinit var nowTitle: TextView
    private lateinit var nowArtist: TextView
    private lateinit var nowFill: View

    private var stops: List<Departures.Stop> = emptyList()
    private var depStop: Departures.Stop? = null
    private var depList: List<Departures.Dep>? = null
    private var lastMinute = -1L
    private var nowKey = ""
    @Volatile private var fetching = false
    private var startedAt = 0L
    /** Always-on look: dimmer and sparser. Else the screensaver look: album art, row cards, glowing hearts. */
    private var aod = false
    private var shownAod: Boolean? = null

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
        CandyService.dreaming(true)
        lastMinute = -1
        startedAt = System.currentTimeMillis()
        handler.post(tick)
        handler.post(refresh)
    }

    override fun onDreamingStopped() {
        handler.removeCallbacksAndMessages(null)
        CandyService.dreaming(false)
        super.onDreamingStopped()
    }

    // ---------------------------------------------------------------- layout

    private fun build(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(0xFF000000.toInt()) }
        content = FrameLayout(this)
        root.addView(content, FrameLayout.LayoutParams(-1, -1))

        // Top left: the time with India's beside it, then date and weather, then a running timer.
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val clocks = LinearLayout(this).apply { gravity = Gravity.BOTTOM }
        time = label("", 112f, TEXT, "sans-serif-thin")
        clocks.addView(time)
        val indiaBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(14)) }
        indiaBox.addView(label("INDIA", 10f, MUTED, "sans-serif-medium").apply { letterSpacing = 0.18f })
        india = label("", 30f, TEXT, "sans-serif-thin").apply { alpha = 0.85f }
        indiaBox.addView(india, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
        clocks.addView(indiaBox, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(24) })
        left.addView(clocks)

        val line = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        date = label("", 22f, MUTED, "sans-serif-light")
        weatherDot = label("  ·  ", 22f, MUTED and 0x80FFFFFF.toInt() or 0x80000000.toInt(), "sans-serif-light")
        weatherIcon = ImageView(this).apply { imageTintList = android.content.res.ColorStateList.valueOf(MUTED) }
        weatherText = label("", 22f, MUTED, "sans-serif-light")
        line.addView(date)
        line.addView(weatherDot)
        line.addView(weatherIcon, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(8) })
        line.addView(weatherText)
        left.addView(line, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) })

        timer = label("", 14f, LEMON).apply {
            visibility = View.GONE
            setCompoundDrawablesRelative(icon(R.drawable.ic_clock, 16, LEMON), null, null, null)
            compoundDrawablePadding = dp(8)
        }
        left.addView(timer, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(12) })
        content.addView(left, at(LEFT_X, TOP_Y, COL_LEFT_W, -2))

        // Top right: birthdays.
        // Side by side, level with the clock.
        birthdays = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        content.addView(birthdays, at(RIGHT_X, 120, COL_RIGHT_W, -2))
        // Under them: time since the wedding day (or in their place when there are none).
        married = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE }
        content.addView(married, at(RIGHT_X, 186, COL_RIGHT_W, -2))

        // Bottom left: departures. Bottom right: now playing. Both headers on one line.
        deps = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        content.addView(deps, at(LEFT_X, BAND_Y, COL_LEFT_W, -2))
        content.addView(buildNow(), at(RIGHT_X, BAND_Y, COL_RIGHT_W, 182))
        return root
    }

    /** Header, album art with title and artist beside it, and a hairline progress line at the bottom. */
    private fun buildNow(): View {
        now = FrameLayout(this).apply { visibility = View.GONE }
        nowLabel = header("PLAYING", PINK)
        now.addView(nowLabel, FrameLayout.LayoutParams(-2, -2))
        nowArt = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(0xFF161616.toInt()) }
            foreground = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setStroke(dp(1), 0x1AFFFFFF) }
        }
        now.addView(nowArt, FrameLayout.LayoutParams(dp(120), dp(120)).apply { topMargin = dp(24) })
        nowText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        nowTitle = label("", 18f, TEXT, "sans-serif-medium").apply {
            isSingleLine = false; maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setLineSpacing(dp(2).toFloat(), 1f)
        }
        nowArtist = label("", 13f, MUTED).apply { isSingleLine = false; maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        nowText.addView(nowTitle)
        nowText.addView(nowArtist, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        now.addView(nowText, FrameLayout.LayoutParams(dp(208), -2).apply { topMargin = dp(26); leftMargin = dp(136) })
        val track = FrameLayout(this).apply { setBackgroundColor(0x1FFFFFFF) }
        nowFill = View(this).apply { setBackgroundColor(PINK); pivotX = 0f }
        track.addView(nowFill, FrameLayout.LayoutParams(-1, -1))
        now.addView(track, FrameLayout.LayoutParams(-1, dp(2)).apply { topMargin = dp(178) })
        return now
    }

    /** Switches between the screensaver and the always-on look. */
    private fun applyMode() {
        if (shownAod == aod) return
        shownAod = aod
        content.pivotX = resources.displayMetrics.widthPixels / 2f
        content.pivotY = resources.displayMetrics.heightPixels / 2f
        content.scaleX = if (aod) AOD_SCALE else 1f
        content.scaleY = content.scaleX
        nowArt.visibility = if (aod) View.GONE else View.VISIBLE
        (nowText.layoutParams as FrameLayout.LayoutParams).apply {
            leftMargin = if (aod) 0 else dp(136)
            width = dp(if (aod) COL_RIGHT_W else 208)
        }
        nowText.requestLayout()
        nowTitle.maxLines = if (aod) 1 else 2
        nowArtist.maxLines = if (aod) 1 else 2
        nowKey = ""
    }

    // ---------------------------------------------------------------- updates

    /** Every second: the song's progress. On each new minute: the clock, countdowns, mode and a drift. */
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
                applyMode()
                showClock()
                showBirthdays()
                showMarried()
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
        time.text = hhmm(t.hour, t.minute)
        val i = ZonedDateTime.now(ZoneId.of("Asia/Kolkata"))
        india.text = hhmm(i.hour, i.minute)
        date.text = t.format(DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.getDefault()))
        // "7°   ↑9° ↓3°   Köln" -> "7°" bright, " Köln" muted.
        val w = weather.text?.replace(Regex("\\s*↑\\S+\\s*↓\\S+"), "")?.trim()?.split(Regex("\\s+"), 2)
        val hasWeather = !w.isNullOrEmpty() && w[0].isNotEmpty()
        listOf(weatherDot, weatherIcon, weatherText).forEach { it.visibility = if (hasWeather) View.VISIBLE else View.GONE }
        if (hasWeather) {
            weatherIcon.setImageResource(weather.icon)
            weatherText.text = SpannableStringBuilder(w!![0]).apply {
                setSpan(ForegroundColorSpan(TEXT), 0, length, 0)
                if (w.size > 1) append(" ${w[1]}")
            }
        }
        val left = listOfNotNull(
            Timers.left(this, Timers.TIMER)?.let { "${Timers.title(this, Timers.TIMER).ifEmpty { "Timer" }} · $it" },
            Timers.left(this, Timers.SLEEP)?.let { "Sleep timer · $it" },
        )
        timer.visibility = if (left.isEmpty()) View.GONE else View.VISIBLE
        timer.text = left.joinToString("    ")
    }

    /** "21:34" with the colon muted, so the digits stand out. */
    private fun hhmm(h: Int, m: Int) = SpannableStringBuilder(String.format(Locale.ROOT, "%02d:%02d", h, m)).apply {
        setSpan(ForegroundColorSpan(MUTED), 2, 3, 0)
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
        nowFill.scaleX = if (dur > 0) (NowPlaying.positionMs(m).toFloat() / dur).coerceIn(0f, 1f) else 0f
        val playing = NowPlaying.isPlaying(m)
        now.alpha = if (playing) 1f else 0.6f
        nowLabel.text = if (playing) "PLAYING" else "PAUSED"
        nowLabel.setTextColor(if (playing) PINK else MUTED)
        nowFill.setBackgroundColor(if (playing) PINK else MUTED)
        return playing
    }

    /** The next ones you can still make: header, then compact rows (three, or two in always-on). */
    private fun showDepartures() {
        val stop = depStop
        val list = depList
        deps.removeAllViews()
        if (stop == null || list == null) { deps.visibility = View.GONE; return }
        val walk = Plan.walkMin(stop.metres)
        val plan = Plan.get(this)
        val usable = list.filter { DepartureRows.urgency(leaveAt(it, walk)) != DepartureRows.Urgency.MISSED }.take(if (aod) 2 else 3)
        deps.visibility = View.VISIBLE
        deps.addView(header(SpannableStringBuilder(stop.name.uppercase(Locale.getDefault())).apply {
            val st = length; append("  ·  "); setSpan(ForegroundColorSpan(0x80F2C879.toInt()), st, length, 0)
            append("$walk MIN WALK")
        }, GOLD))
        if (usable.isEmpty()) {
            deps.addView(label("No departures in the next hour", 15f, MUTED), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(16) })
            return
        }
        usable.forEachIndexed { i, d ->
            deps.addView(depRow(d, walk, plan?.matches(d) == true),
                LinearLayout.LayoutParams(-1, dp(if (aod) 40 else 48)).apply { topMargin = dp(if (i == 0) 10 else 6) })
        }
    }

    private fun leaveAt(d: Departures.Dep, walk: Int) = d.time.epochSecond - (walk + Plan.SPARE_MIN) * 60L

    /**
     * Leave-home time and how long until then (coloured by urgency), the line, the destination, the
     * train's own time with its delay raised beside it, and the platform in a small ring.
     */
    private fun depRow(d: Departures.Dep, walk: Int, planned: Boolean): View {
        val leave = leaveAt(d, walk)
        val u = DepartureRows.urgency(leave)
        val color = when {
            d.cancelled -> MUTED
            u == DepartureRows.Urgency.RELAXED -> MINT
            u == DepartureRows.Urgency.SOON -> LEMON
            else -> ORANGE
        }
        val card = FrameLayout(this).apply {
            if (!aod) background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(0x0FFFFFFF) }
            if (d.cancelled) alpha = 0.45f
        }
        // Your planned train: a short mint bar inside the left edge.
        if (planned) card.addView(View(this).apply {
            background = GradientDrawable().apply { cornerRadius = dp(2).toFloat(); setColor(MINT) }
        }, FrameLayout.LayoutParams(dp(3), dp(24), Gravity.START or Gravity.CENTER_VERTICAL).apply { leftMargin = dp(4) })

        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), 0, dp(12), 0) }
        val leaveBox = LinearLayout(this).apply { gravity = Gravity.BOTTOM }
        leaveBox.addView(label(if (d.cancelled) "–" else DepartureRows.HHMM.format(Instant.ofEpochSecond(leave)), 22f, color, "sans-serif-medium"),
            LinearLayout.LayoutParams(dp(62), -2))
        val n = Math.ceil((leave - Instant.now().epochSecond) / 60.0).toInt()
        leaveBox.addView(label(when {
            d.cancelled -> "Cancelled"
            u == DepartureRows.Urgency.GO_NOW || n <= 0 -> "now"
            n < 60 -> "$n min"
            else -> ""
        }, if (d.cancelled) 12f else 13f, if (d.cancelled) ORANGE else color).apply {
            alpha = if (d.cancelled) 1f else 0.75f; setPadding(0, 0, 0, dp(3))
        }, LinearLayout.LayoutParams(dp(58), -2).apply { marginStart = dp(6) })
        row.addView(leaveBox)

        val m = DepartureRows.mode(d.product)
        row.addView(label(d.line, 12f, if (m == DepartureRows.Mode.BUS) TEXT else 0xFF0E0E12.toInt(), "sans-serif-medium").apply {
            typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                if (m == DepartureRows.Mode.BUS) setStroke(dp(1), MUTED) else setColor(m.color)
            }
        }, LinearLayout.LayoutParams(dp(40), dp(24)).apply { marginStart = dp(8); marginEnd = dp(12) })

        row.addView(label(DepartureRows.place(d.destination), 17f, TEXT).apply {
            ellipsize = TextUtils.TruncateAt.END
            if (d.cancelled) paintFlags = paintFlags or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG
        }, LinearLayout.LayoutParams(0, -2, 1f))

        // Not baseline-aligned, so the delay sits raised: 21:26⁺³⁰.
        val departs = LinearLayout(this).apply { gravity = Gravity.END or Gravity.TOP; isBaselineAligned = false }
        departs.addView(label(DepartureRows.HHMM.format(d.planned), 15f, MUTED))
        val delay = d.delayMin?.takeIf { it > 0 && !d.cancelled }
        departs.addView(label(delay?.let { "+$it" } ?: "", 10f, if ((delay ?: 0) >= 5) ORANGE else LEMON, "sans-serif-medium").apply {
            setPadding(dp(2), 0, 0, 0)
        }, LinearLayout.LayoutParams(dp(22), -2))
        row.addView(departs, LinearLayout.LayoutParams(dp(64), -2).apply { marginStart = dp(10) })

        // "P1": a platform, not just a number.
        row.addView(label("P" + d.platform.take(2), 12f, MUTED, "sans-serif-medium").apply {
            gravity = Gravity.CENTER
            visibility = if (d.platform.isEmpty()) View.INVISIBLE else View.VISIBLE
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setStroke(dp(1), 0x4DB3A3C7) }
        }, LinearLayout.LayoutParams(dp(34), dp(20)).apply { marginStart = dp(8) })
        card.addView(row, FrameLayout.LayoutParams(-1, -1))
        return card
    }

    /** Days to each next birthday: a heart, the name in the heart's colours, and the count. Soonest first. */
    private fun showBirthdays() {
        birthdays.removeAllViews()
        Birthdays.all(this).sortedBy { Birthdays.daysUntil(it.day) }.forEachIndexed { i, p ->
            val days = Birthdays.daysUntil(p.day)
            val pink = p.color == Birthdays.PINK
            val (from, to) = GlowHeart.gradient(pink)
            val item = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            // Always-on: flat hearts, except on the day itself.
            val shine = !aod || days == 0
            item.addView(GlowHeart(this, pink, shine),
                if (aod) LinearLayout.LayoutParams(dp(40), dp(36)).apply { marginEnd = dp(8) }
                else LinearLayout.LayoutParams(dp(44), dp(40)).apply { marginEnd = dp(8) })
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(GradientText(this, from, to).apply {
                text = p.name.uppercase(Locale.getDefault()); textSize = 11f; letterSpacing = 0.18f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); includeFontPadding = false
            })
            col.addView(when (days) {
                0 -> GradientText(this, from, to).apply {
                    text = "Happy birthday!"; textSize = 20f; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    includeFontPadding = false
                }
                1 -> label("Tomorrow", 22f, TEXT, "sans-serif-light")
                else -> label("", 26f, TEXT, "sans-serif-light").apply {
                    text = SpannableStringBuilder("$days").apply {
                        val st = length; append(" days")
                        setSpan(AbsoluteSizeSpan(14, true), st, length, 0)
                        setSpan(ForegroundColorSpan(MUTED), st, length, 0)
                    }
                }
            }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
            item.addView(col)
            birthdays.addView(item, LinearLayout.LayoutParams(-2, dp(48)).apply { if (i > 0) marginStart = dp(28) })
        }
        birthdays.visibility = if (birthdays.childCount == 0) View.GONE else View.VISIBLE
    }

    /** The couple and how long since the wedding: "3 years 3 months 27 days", then days and hours. */
    private fun showMarried() {
        married.removeAllViews()
        val day = Married.date(this)
        if (day == null) { married.visibility = View.GONE; return }
        val s = Married.since(day)
        married.visibility = View.VISIBLE
        (married.layoutParams as FrameLayout.LayoutParams).topMargin = dp(if (birthdays.visibility == View.VISIBLE) 186 else 120)
        married.addView(ImageView(this).apply {
            val own = Married.picture(this@CandyDream, dp(72))
            if (own != null) setImageBitmap(own) else setImageResource(R.drawable.couple)
            alpha = if (aod) 0.7f else 1f
        }, LinearLayout.LayoutParams(dp(64), dp(72)).apply { marginEnd = dp(10) })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(label(if (s.anniversaryIn == 0) "HAPPY ${Married.ordinal(s.anniversary).uppercase(Locale.ROOT)} ANNIVERSARY" else "MARRIED",
            11f, GOLD, "sans-serif-medium").apply { letterSpacing = 0.18f; includeFontPadding = false })
        col.addView(label("", 13f, MUTED, "sans-serif-light").apply {
            text = SpannableStringBuilder().apply {
                fun part(n: Int, unit: String) {
                    if (isNotEmpty()) append("  ")
                    val st = length; append(n.toString())
                    setSpan(AbsoluteSizeSpan(24, true), st, length, 0)
                    setSpan(ForegroundColorSpan(TEXT), st, length, 0)
                    append(" $unit")
                }
                if (s.years > 0) part(s.years, if (s.years == 1) "year" else "years")
                if (s.years > 0 || s.months > 0) part(s.months, if (s.months == 1) "month" else "months")
                part(s.days, if (s.days == 1) "day" else "days")
            }
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(2) })
        val nf = java.text.NumberFormat.getIntegerInstance(Locale.ENGLISH)
        col.addView(label("${nf.format(s.totalDays)} days · ${nf.format(s.totalHours)} hours together", 12f, MUTED))
        married.addView(col)
    }

    /** Somewhere slightly different each minute, and dimmed: more in always-on and at night. */
    private fun drift() {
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

    // ---------------------------------------------------------------- helpers

    /** Section label: 11sp caps, spaced out. */
    private fun header(s: CharSequence, color: Int) = label("", 11f, color, "sans-serif-medium").apply {
        text = s; letterSpacing = 0.14f; alpha = if (aod) 0.8f else 1f
    }

    private fun label(s: String, sp: Float, color: Int, family: String = "sans-serif") = TextView(this).apply {
        text = s; textSize = sp; setTextColor(color); includeFontPadding = false; isSingleLine = true
        typeface = Typeface.create(family, Typeface.NORMAL)
        fontFeatureSettings = "tnum"
    }

    private fun at(x: Int, y: Int, w: Int, h: Int) =
        FrameLayout.LayoutParams(if (w > 0) dp(w) else w, if (h > 0) dp(h) else h).apply { leftMargin = dp(x); topMargin = dp(y) }

    private fun icon(res: Int, sizeDp: Int, tint: Int) =
        getDrawable(res)!!.mutate().apply { setTint(tint); setBounds(0, 0, dp(sizeDp), dp(sizeDp)) }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val TEXT = 0xFFF2ECF5.toInt()
        private const val MUTED = 0xFFB3A3C7.toInt()
        private const val GOLD = 0xFFF2C879.toInt()
        private const val PINK = 0xFFFF7DBA.toInt()
        private const val MINT = 0xFF5CF2C8.toInt()
        private const val LEMON = 0xFFFFE45C.toInt()
        private const val ORANGE = 0xFFFF9F5A.toInt()

        // The grid, in dp on the 960 x 540 canvas.
        private const val LEFT_X = 64
        private const val RIGHT_X = 552
        private const val COL_LEFT_W = 456
        private const val COL_RIGHT_W = 344
        private const val TOP_Y = 64
        private const val BAND_Y = 284

        private const val AOD_SCALE = 0.88f
        /** In "screensaver, then always-on", when it changes over. */
        private const val AOD_AFTER_MS = 10 * 60_000L
    }
}
