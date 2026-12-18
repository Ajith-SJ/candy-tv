package com.home.candy

import android.content.Context
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.Period
import java.time.temporal.ChronoUnit

/**
 * The wedding day, counted up on the home screen and the screensaver. Kept on the TV only (not in
 * the code): set in Candy's settings (Together, Wedding day), or over adb (an empty value removes it):
 * adb shell am broadcast -n com.home.candy/.DeviceNameReceiver --es married 2020-01-31
 *
 * A picture of the two of them can replace the drawn couple, also kept on the TV only:
 * adb push couple.png /sdcard/Android/data/com.home.candy/files/couple.png (delete it to go back).
 */
object Married {
    class Since(
        val years: Int, val months: Int, val days: Int,
        val totalDays: Long, val totalHours: Long, val totalMinutes: Long,
        /** Days to the next anniversary; 0 on the day itself. */
        val anniversaryIn: Int,
        /** Which anniversary comes next (or is today). */
        val anniversary: Int,
    )

    private var cached: Pair<Long, android.graphics.Bitmap>? = null

    /** The couple's own picture (see above), at most [maxPx] tall; null when there is none. */
    fun picture(c: Context, maxPx: Int): android.graphics.Bitmap? {
        val f = java.io.File(c.getExternalFilesDir(null) ?: return null, "couple.png")
        if (!f.isFile) { cached = null; return null }
        cached?.let { (at, bmp) -> if (at == f.lastModified() && bmp.height <= maxPx * 2) return bmp }
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(f.path, o)
        var sample = 1
        while (o.outHeight / (sample * 2) >= maxPx) sample *= 2
        val bmp = android.graphics.BitmapFactory.decodeFile(f.path,
            android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        cached = f.lastModified() to bmp
        return bmp
    }

    fun date(c: Context): LocalDate? =
        prefs(c).getString("date", null)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    fun set(c: Context, value: String) {
        val v = value.trim()
        if (v.isEmpty()) { prefs(c).edit().remove("date").apply(); return }
        LocalDate.parse(v) // must parse: yyyy-MM-dd
        prefs(c).edit().putString("date", v).apply()
    }

    fun since(day: LocalDate, now: LocalDateTime = LocalDateTime.now()): Since {
        val today = now.toLocalDate()
        val p = Period.between(day, today)
        val minutes = Duration.between(day.atStartOfDay(), now).toMinutes().coerceAtLeast(0)
        var n = today.year - day.year
        var next = day.plusYears(n.toLong())
        if (next.isBefore(today)) { n++; next = day.plusYears(n.toLong()) }
        return Since(p.years, p.months, p.days, ChronoUnit.DAYS.between(day, today), minutes / 60, minutes,
            ChronoUnit.DAYS.between(today, next).toInt(), n)
    }

    /** 1st, 2nd, 3rd, 4th … */
    fun ordinal(n: Int): String = n.toString() + when {
        n % 100 in 11..13 -> "th"
        n % 10 == 1 -> "st"
        n % 10 == 2 -> "nd"
        n % 10 == 3 -> "rd"
        else -> "th"
    }

    /** Settings: pick the day with the remote (spinners: up/down changes, left/right moves), or remove it. */
    fun choose(a: android.app.Activity, done: () -> Unit) {
        val d = date(a) ?: LocalDate.now()
        @Suppress("DEPRECATION")
        val dialog = android.app.DatePickerDialog(a, android.app.AlertDialog.THEME_HOLO_DARK, { _, y, m, day ->
            set(a, LocalDate.of(y, m + 1, day).toString()); done()
        }, d.year, d.monthValue - 1, d.dayOfMonth)
        dialog.setTitle("Wedding day")
        dialog.datePicker.maxDate = System.currentTimeMillis()
        if (date(a) != null) dialog.setButton(android.content.DialogInterface.BUTTON_NEUTRAL, "Remove") { _, _ -> set(a, ""); done() }
        dialog.show()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("married", Context.MODE_PRIVATE)
}
