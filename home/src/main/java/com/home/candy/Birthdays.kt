package com.home.candy

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import org.json.JSONArray
import java.time.LocalDate
import java.time.MonthDay
import java.time.temporal.ChronoUnit

/**
 * Birthdays counted down on the screensaver. Kept on the TV only (not in the code), set over adb:
 * adb shell am broadcast -n com.home.candy/.DeviceNameReceiver --es birthdays '[{"name":"Sam","date":"07-23","color":"blue"}]'
 * date is MM-dd; color is blue or pink.
 */
object Birthdays {
    class Person(val name: String, val day: MonthDay, val color: Int)

    fun all(c: Context): List<Person> = runCatching {
        val a = JSONArray(prefs(c).getString("list", "[]"))
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            val (m, d) = o.getString("date").split("-").map { it.trim().toInt() }
            Person(o.getString("name"), MonthDay.of(m, d), if (o.optString("color") == "pink") PINK else BLUE)
        }
    }.getOrDefault(emptyList())

    fun set(c: Context, json: String) {
        JSONArray(json) // must parse
        prefs(c).edit().putString("list", json).apply()
    }

    /** 0 on the day itself. */
    fun daysUntil(day: MonthDay, today: LocalDate = LocalDate.now()): Int {
        var next = day.atYear(today.year)
        if (next.isBefore(today)) next = day.atYear(today.year + 1)
        return ChronoUnit.DAYS.between(today, next).toInt()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("birthdays", Context.MODE_PRIVATE)

    const val BLUE = 0xFF4FA8FF.toInt()
    const val PINK = 0xFFFF5CA8.toInt()
}

/**
 * A smooth, glowing heart in a sunset gradient (cyan to blue, or orange to hot pink), with a soft
 * neon glow and a glossy shine. Drawn once a minute on the screensaver, so the blur is affordable.
 */
class GlowHeart(c: Context, pink: Boolean, private val shine: Boolean = true) : View(c) {
    private val top = gradient(pink).first
    private val bottom = gradient(pink).second
    private val glowColor = if (pink) 0xFFFF4FA3.toInt() else 0xFF4F9BFF.toInt()
    private val path = android.graphics.Path()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x80FFFFFF.toInt() }
    private val gloss = Paint(Paint.ANTI_ALIAS_FLAG)

    // The glow's blur needs a software layer; the flat heart (always-on) doesn't.
    init { if (shine) setLayerType(LAYER_TYPE_SOFTWARE, null) }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val pad = minOf(w, h) * 0.16f
        val l = pad; val t = pad; val W = w - 2 * pad; val H = h - 2 * pad
        fun x(f: Float) = l + f * W
        fun y(f: Float) = t + f * H
        path.reset()
        path.moveTo(x(.5f), y(.95f))
        path.cubicTo(x(.18f), y(.72f), x(0f), y(.52f), x(0f), y(.30f))
        path.cubicTo(x(0f), y(.11f), x(.14f), y(0f), x(.28f), y(0f))
        path.cubicTo(x(.39f), y(0f), x(.46f), y(.07f), x(.5f), y(.17f))
        path.cubicTo(x(.54f), y(.07f), x(.61f), y(0f), x(.72f), y(0f))
        path.cubicTo(x(.86f), y(0f), x(1f), y(.11f), x(1f), y(.30f))
        path.cubicTo(x(1f), y(.52f), x(.82f), y(.72f), x(.5f), y(.95f))
        path.close()
        fill.shader = android.graphics.LinearGradient(0f, t, 0f, t + H, top, bottom, android.graphics.Shader.TileMode.CLAMP)
        glow.color = glowColor
        glow.alpha = 170
        glow.maskFilter = android.graphics.BlurMaskFilter(pad * 0.9f, android.graphics.BlurMaskFilter.Blur.NORMAL)
        rim.strokeWidth = maxOf(1f, W * 0.025f)
        gloss.shader = android.graphics.RadialGradient(x(.3f), y(.22f), W * 0.22f,
            0x99FFFFFF.toInt(), 0x00FFFFFF, android.graphics.Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        if (!shine) { canvas.drawPath(path, fill); return }
        canvas.drawPath(path, glow)
        canvas.drawPath(path, fill)
        canvas.save()
        canvas.clipPath(path)
        canvas.drawPaint(gloss)
        canvas.restore()
        canvas.drawPath(path, rim)
    }

    companion object {
        /** Top and bottom of each heart's sunset gradient (also used for the names). */
        fun gradient(pink: Boolean) =
            if (pink) 0xFFFFB36B.toInt() to 0xFFFF3D9A.toInt() else 0xFF6FF3FF.toInt() to 0xFF4A5CFF.toInt()
    }
}

/** Text filled with a left-to-right gradient (the birthday names, in their heart's colours). */
class GradientText(c: Context, private val from: Int, private val to: Int) : android.widget.TextView(c) {
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        paint.shader = android.graphics.LinearGradient(0f, 0f, maxOf(1f, w.toFloat()), 0f, from, to,
            android.graphics.Shader.TileMode.CLAMP)
    }
}
