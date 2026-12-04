package com.home.candy

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The soundbar's level, shown for a moment whenever it changes (the remote's own on-screen
 * +/- has no number). Top centre, over anything. One window made once and only shown or
 * hidden: adding and removing windows over a playing video flickers on this TV.
 */
class VolumeHud(private val c: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val d = c.resources.displayMetrics.density
    private var card: View? = null
    private lateinit var fill: View
    private lateinit var number: TextView
    private lateinit var icon: ImageView
    /** Slides up a little and fades out, like a phone's volume indicator. */
    private val hide = Runnable {
        val v = card ?: return@Runnable
        v.animate().alpha(0f).translationY(-12 * d).setDuration(220).setInterpolator(android.view.animation.AccelerateInterpolator(1.5f))
            .withLayer().withEndAction { v.visibility = View.GONE }.start()
    }
    private val ease = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)

    private fun px(v: Int) = (v * d).toInt()

    private fun create(): View {
        val row = LinearLayout(c).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(18), px(12), px(22), px(12))
            background = GradientDrawable().apply { cornerRadius = 26 * d; setColor(0xFF241040.toInt()); setStroke((1 * d).toInt(), 0x33FFFFFF) }
        }
        icon = ImageView(c).apply { setImageResource(R.drawable.ic_speaker) }
        row.addView(icon, LinearLayout.LayoutParams(px(22), px(22)))
        val track = FrameLayout(c).apply { background = GradientDrawable().apply { cornerRadius = 3 * d; setColor(0x33FFFFFF) } }
        fill = View(c).apply { setBackgroundResource(R.drawable.progress_fill); pivotX = 0f }
        track.addView(fill, FrameLayout.LayoutParams(-1, -1))
        row.addView(track, LinearLayout.LayoutParams(px(200), px(6)).apply { marginStart = px(14); marginEnd = px(14) })
        number = TextView(c).apply {
            textSize = 20f; setTextColor(0xFFFFF6FB.toInt()); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            fontFeatureSettings = "tnum"; minWidth = px(78)
        }
        row.addView(number)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = px(36); windowAnimations = 0 }
        runCatching { c.getSystemService(WindowManager::class.java).addView(row, lp) }
        card = row
        return row
    }

    fun show(v: Soundbar.Volume) = main.post {
        val view = card ?: create()
        val color = if (v.muted) 0xFFFF7DBA.toInt() else 0xFFFFF6FB.toInt()
        icon.imageTintList = android.content.res.ColorStateList.valueOf(color)
        // The bar glides to the new level.
        fill.animate().scaleX(if (v.muted) 0f else v.percent / 100f).setDuration(180).setInterpolator(ease).start()
        number.text = android.text.SpannableStringBuilder().apply {
            if (v.muted) append("Muted") else {
                append("${v.percent}")
                val st = length; append(" / 100")
                setSpan(android.text.style.ForegroundColorSpan(0xFFCDB8E6.toInt()), st, length, 0)
                setSpan(android.text.style.RelativeSizeSpan(0.65f), st, length, 0)
            }
        }
        number.setTextColor(color)
        // Slides down and fades in (or, already showing, just stays and updates).
        if (view.visibility != View.VISIBLE || view.alpha < 1f) {
            view.animate().cancel()
            if (view.visibility != View.VISIBLE) { view.alpha = 0f; view.translationY = -16 * d; view.visibility = View.VISIBLE }
            view.animate().alpha(1f).translationY(0f).setDuration(260).setInterpolator(ease).withLayer().start()
        }
        main.removeCallbacks(hide)
        main.postDelayed(hide, 2500)
    }

    fun remove() {
        main.removeCallbacks(hide)
        card?.let { runCatching { c.getSystemService(WindowManager::class.java).removeView(it) } }
        card = null
    }
}
