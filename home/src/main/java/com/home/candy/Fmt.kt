package com.home.candy

import java.util.Locale

object Fmt {
    fun mbit(bytesPerSec: Long): String {
        val m = bytesPerSec * 8 / 1_000_000.0
        return if (m < 10) String.format(Locale.ROOT, "%.1f Mbit/s", m) else "${Math.round(m)} Mbit/s"
    }

    fun gb(bytes: Long): String {
        val g = bytes / 1_000_000_000.0
        return when {
            g >= 10 -> "${Math.round(g)} GB"
            g >= 0.1 -> String.format(Locale.ROOT, "%.1f GB", g)
            else -> "${Math.round(bytes / 1_000_000.0)} MB"
        }
    }

    fun days(sec: Long): String {
        val d = sec / 86_400
        return if (d >= 1) "$d day${if (d == 1L) "" else "s"}" else "${sec / 3600} h"
    }
}
