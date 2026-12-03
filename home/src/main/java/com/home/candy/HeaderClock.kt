package com.home.candy

import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.format.DateFormat
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Page header for Candy's own screens: title on the left, the time on the right (Candy's screens
 * keep the corner clock off, so each shows the time itself). Updates every minute while attached.
 */
object HeaderClock {
    fun header(title: TextView): LinearLayout {
        val c = title.context
        val clock = TextView(c).apply {
            textSize = 32f; setTextColor(0xFFFFF6FB.toInt()); gravity = Gravity.END
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        }
        val main = Handler(Looper.getMainLooper())
        val tick = object : Runnable {
            override fun run() {
                clock.text = DateFormat.format("HH:mm", System.currentTimeMillis())
                main.postDelayed(this, 60_000L - System.currentTimeMillis() % 60_000L)
            }
        }
        clock.addOnAttachStateChangeListener(object : android.view.View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: android.view.View) = tick.run()
            override fun onViewDetachedFromWindow(v: android.view.View) = main.removeCallbacks(tick)
        })
        return LinearLayout(c).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(title, LinearLayout.LayoutParams(0, -2, 1f))
            addView(clock)
        }
    }
}
