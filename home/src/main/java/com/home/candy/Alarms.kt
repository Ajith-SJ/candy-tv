package com.home.candy

import android.app.AlarmManager
import android.app.PendingIntent
import android.os.Build

/** Exact alarms where allowed; on Android 12/12L without the special permission, as close as Android allows. */
object Alarms {
    fun at(am: AlarmManager, epochMs: Long, pi: PendingIntent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, epochMs, pi)
        } else {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, epochMs, pi)
        }
    }
}
