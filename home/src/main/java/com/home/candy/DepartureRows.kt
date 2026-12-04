package com.home.candy

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** One departure as a board row: time · delay · train/bus icon and line · destination · platform · countdown. */
object DepartureRows {
    /** Follows the TV's time zone even if it changes while Candy runs. */
    val HHMM: DateTimeFormatter get() = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())
    private const val TEXT = 0xFFFFF6FB.toInt()
    private const val MUTED = 0xFFCDB8E6.toInt()
    private const val LATE = 0xFFFFE45C.toInt()
    private const val ON_TIME = 0xFF5CF2C8.toInt()
    private const val CANCELLED = 0xFFFF7DBA.toInt()

    /** [noun] is how Candy talks about it: "your bus", "the train". */
    enum class Mode(val icon: Int, val color: Int, val label: String, val noun: String) {
        SBAHN(R.drawable.ic_train, 0xFF39C9A0.toInt(), "S-Bahn", "train"),
        TRAIN(R.drawable.ic_train, 0xFFE8B931.toInt(), "Train", "train"),
        TRAM(R.drawable.ic_tram, 0xFFFF5CA8.toInt(), "Stadtbahn", "tram"),
        BUS(R.drawable.ic_bus, 0xFF9B5CFF.toInt(), "Bus", "bus"),
    }

    fun mode(product: String): Mode {
        val p = product.lowercase()
        return when {
            "s-bahn" in p -> Mode.SBAHN
            "bus" in p -> Mode.BUS
            "stadtbahn" in p || "tram" in p || "u-bahn" in p -> Mode.TRAM
            else -> Mode.TRAIN
        }
    }

    /** How catchable a departure is on foot, from when you'd have to leave home. */
    enum class Urgency { RELAXED, SOON, GO_NOW, MISSED }

    fun urgency(leaveAt: Long, now: Long = Instant.now().epochSecond): Urgency {
        val min = (leaveAt - now) / 60.0
        return when {
            min > 5 -> Urgency.RELAXED
            min > 0 -> Urgency.SOON
            // The spare minutes are still there: hurrying makes it.
            min > -Plan.SPARE_MIN -> Urgency.GO_NOW
            else -> Urgency.MISSED
        }
    }

    /** Column labels for the full board. */
    fun header(c: Context, scale: Float): LinearLayout {
        val dp = c.resources.displayMetrics.density
        fun px(v: Float) = (v * scale * dp).toInt()
        fun label(s: String, w: Int, weight: Float = 0f) = TextView(c).apply {
            text = s; textSize = 12f * scale; setTextColor(MUTED); letterSpacing = 0.12f
        }.also { it.layoutParams = LinearLayout.LayoutParams(if (weight > 0) 0 else w, -2, weight) }
        return LinearLayout(c).apply {
            setPadding(px(14f), 0, px(14f), px(4f))
            addView(label("LEAVE HOME", px(150f)))
            addView(label("DEPARTS", px(118f)))
            addView(label("LINE", px(98f)))
            addView(label("TO", 0, 1f))
            addView(label("PL.", px(50f)))
        }
    }

    /**
     * [walkMin] is the walk from home to this stop. Leave-home time first (coloured by how soon),
     * then the train's own time and delay. [planned] marks your train.
     */
    fun row(c: Context, d: Departures.Dep, scale: Float, walkMin: Int, planned: Boolean = false): LinearLayout {
        val dp = c.resources.displayMetrics.density
        fun px(v: Float) = (v * scale * dp).toInt()
        fun text(s: String, sp: Float, color: Int, bold: Boolean = false) = TextView(c).apply {
            text = s; textSize = sp * scale; setTextColor(color); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val m = mode(d.product)
        val leaveAt = d.time.epochSecond - (walkMin + Plan.SPARE_MIN) * 60L
        val u = urgency(leaveAt)
        // Each departure on its own soft card: separated without shadows (costly on this GPU).
        // Dimmed rows draw straight through: a translucent group would otherwise be redrawn into
        // an offscreen buffer every frame while the page scrolls (measured: janky on this GPU).
        val row = object : LinearLayout(c) { override fun hasOverlappingRendering() = false }.apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(14f), px(4f), px(14f), px(4f))
            background = GradientDrawable().apply {
                cornerRadius = 12f * scale * dp
                setColor(if (planned) 0x2E5CF2C8 else 0x14FFFFFF)
            }
            if (d.cancelled || u == Urgency.MISSED) alpha = 0.5f
        }

        // Leave home: the time, then how long until then.
        val leave = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL }
        val leaveColor = when {
            d.cancelled -> MUTED
            u == Urgency.RELAXED -> ON_TIME
            u == Urgency.SOON -> LATE
            u == Urgency.GO_NOW -> CANCELLED
            else -> MUTED
        }
        leave.addView(text(if (d.cancelled) "–" else HHMM.format(Instant.ofEpochSecond(leaveAt)), 18f, leaveColor, bold = true))
        val inMin = Math.ceil((leaveAt - Instant.now().epochSecond) / 60.0).toInt()
        leave.addView(text(when {
            d.cancelled -> ""
            u == Urgency.MISSED -> "missed"
            u == Urgency.GO_NOW || inMin <= 0 -> "go now"
            inMin < 60 -> "in $inMin min"
            else -> ""
        }, 12f, leaveColor).apply { setPadding(px(8f), 0, 0, 0) })
        row.addView(leave, LinearLayout.LayoutParams(px(150f), -2))

        // The train: its own time, the delay small and raised after it (14:02⁺³) in a slot of its
        // own, so the times stay in one column. Yellow up to 4 minutes, orange from 5.
        val train = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL }
        train.addView(text(HHMM.format(d.planned), 16f, TEXT).apply { fontFeatureSettings = "tnum" })
        val delay = d.delayMin?.takeIf { it > 0 && !d.cancelled }
        train.addView(text(delay?.let { "+$it" } ?: "", 10f, if ((delay ?: 0) >= 5) 0xFFFF9F5A.toInt() else LATE, bold = true).apply {
            gravity = Gravity.START or Gravity.TOP; includeFontPadding = false; setPadding(px(2f), 0, 0, 0)
        }, LinearLayout.LayoutParams(px(26f), px(20f)))
        row.addView(train, LinearLayout.LayoutParams(px(118f), -2))

        row.addView(ImageView(c).apply { setImageResource(m.icon); imageTintList = ColorStateList.valueOf(m.color) },
            LinearLayout.LayoutParams(px(22f), px(22f)).apply { marginEnd = px(8f) })
        row.addView(TextView(c).apply {
            text = d.line; textSize = 13f * scale; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; maxLines = 1
            setTextColor(if (m == Mode.TRAIN) 0xFF1C0A33.toInt() else TEXT)
            background = GradientDrawable().apply { setColor(m.color); cornerRadius = 7f * scale * dp }
        }, LinearLayout.LayoutParams(px(52f), px(26f)).apply { marginEnd = px(16f) })
        val dest = text(place(d.destination), 17f, TEXT)
        if (d.cancelled) dest.paintFlags = dest.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
        row.addView(dest, LinearLayout.LayoutParams(0, -2, 1f))
        if (planned && !d.cancelled) row.addView(pill(c, "Your ${m.noun}", ON_TIME, scale), LinearLayout.LayoutParams(-2, px(26f)).apply { marginEnd = px(8f) })
        // Status in a column of its own: Cancelled, Delayed (yellow, orange from 5 min) or On time.
        // No pill when the service has no live data for it (it can't say either way).
        val status = when {
            d.cancelled -> pill(c, "Cancelled", CANCELLED, scale)
            d.delayMin == null -> null
            d.delayMin!! > 0 -> pill(c, "Delayed", if (d.delayMin!! >= 5) 0xFFFF9F5A.toInt() else LATE, scale)
            else -> pill(c, "On time", ON_TIME, scale)
        }
        row.addView(FrameLayout(c).apply {
            status?.let { addView(it, FrameLayout.LayoutParams(-2, px(26f), Gravity.END or Gravity.CENTER_VERTICAL)) }
        }, LinearLayout.LayoutParams(px(104f), px(26f)).apply { marginEnd = px(12f) })
        row.addView(text(d.platform, 15f, MUTED), LinearLayout.LayoutParams(px(50f), -2))
        return row
    }

    /** Home's town, set at start-up: "Köln Worringen S-Bahn" -> "Worringen" (the line badge already says S-Bahn). */
    @Volatile var town = ""

    fun place(destination: String) =
        (if (town.isNotEmpty()) destination.removePrefix("$town ") else destination)
            .removeSuffix(" S-Bahn").removeSuffix(" (S)").ifEmpty { destination }

    private fun pill(c: Context, s: String, color: Int, scale: Float) = TextView(c).apply {
        val dp = c.resources.displayMetrics.density
        text = s; textSize = 12f * scale; setTextColor(color); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
        setPadding((10 * scale * dp).toInt(), 0, (10 * scale * dp).toInt(), 0)
        background = GradientDrawable().apply {
            cornerRadius = 13f * scale * dp; setColor(color and 0x00FFFFFF or 0x26000000); setStroke((1.5f * dp).toInt(), color)
        }
    }

}
