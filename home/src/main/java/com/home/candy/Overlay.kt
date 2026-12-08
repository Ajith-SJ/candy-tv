package com.home.candy

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Candy's card in the top-right corner over whatever is playing, for train reminders. With
 * [actions] it takes the remote (OK picks, ◀ ▶ move, Back closes) until answered; without, it's
 * display-only and playback keeps the remote. It goes by itself after [timeoutMs], calling
 * [onTimeout] (an unanswered reminder means something to Candy).
 *
 * [center] puts it in the middle of the screen instead (a finished timer), and [countUpFrom]
 * (epoch ms) adds a large running "+2:41" since then, so you see how long it has been waiting.
 */
object Overlay {
    enum class Kind(val tint: Int, val icon: Int) {
        HEADS_UP(0xFFFFE45C.toInt(), R.drawable.ic_bell),
        LEAVE(0xFF5CF2C8.toInt(), R.drawable.ic_walk),
        CANCELLED(0xFFFF7DBA.toInt(), R.drawable.ic_train),
        MISSED(0xFFFF9F5A.toInt(), R.drawable.ic_train),
        BEDTIME(0xFFB79CFF.toInt(), R.drawable.ic_moon),
        TIMER(0xFFFFE45C.toInt(), R.drawable.ic_clock),
        SLEEP(0xFFB79CFF.toInt(), R.drawable.ic_moon),
    }

    class Action(val label: String, val run: () -> Unit)

    private val main = Handler(Looper.getMainLooper())
    private var current: View? = null
    /** The window manager that added [current] (the app's, or the helper service's). */
    private var currentWm: WindowManager? = null
    /** Cards waiting their turn: a new one never cuts off one on screen (or its timeout, e.g. midnight's). */
    private val queue = ArrayDeque<() -> Unit>()

    /** A card is on screen (the corner clock steps aside meanwhile). */
    val visible get() = current != null

    fun show(
        c: Context, kind: Kind, headline: String, detail: String,
        actions: List<Action> = emptyList(), timeoutMs: Long = 60_000, onTimeout: () -> Unit = {}, icon: Int = kind.icon,
        center: Boolean = false, countUpFrom: Long? = null,
    ): Unit { main.post {
        watchScreen(c)
        if (current != null) {
            queue.addLast { show(c, kind, headline, detail, actions, timeoutMs, onTimeout, icon, center, countUpFrom) }
            return@post
        }
        val wm = c.getSystemService(WindowManager::class.java)
        val d = c.resources.displayMetrics.density
        fun px(v: Int) = (v * d).toInt()
        val card = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(16), px(22), px(16))
            background = GradientDrawable().apply { cornerRadius = 20 * d; setColor(0xFF241040.toInt()); setStroke(px(2), kind.tint) }
        }
        val top = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL }
        val badge = FrameLayout(c).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x33FFFFFF) } }
        badge.addView(ImageView(c).apply { setImageResource(icon); imageTintList = ColorStateList.valueOf(kind.tint) },
            FrameLayout.LayoutParams(px(26), px(26), Gravity.CENTER))
        top.addView(badge, LinearLayout.LayoutParams(px(50), px(50)))
        val texts = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(px(16), 0, 0, 0) }
        texts.addView(TextView(c).apply { text = "CANDY"; textSize = 12f; letterSpacing = 0.18f; setTextColor(kind.tint) })
        texts.addView(TextView(c).apply {
            text = headline; textSize = 19f; setTextColor(0xFFFFF6FB.toInt()); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        texts.addView(TextView(c).apply { text = detail; textSize = 14f; setTextColor(0xFFCDB8E6.toInt()) })
        top.addView(texts)
        card.addView(top)

        // Time since it finished, counting up: "+2:41".
        val overtime = countUpFrom?.let { from ->
            TextView(c).apply {
                textSize = 44f; setTextColor(kind.tint); fontFeatureSettings = "tnum"
                typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
                setPadding(px(66), px(6), 0, 0)
            }.also { tv ->
                card.addView(tv)
                card.addView(TextView(c).apply {
                    text = "extra time since it finished"; textSize = 13f; setTextColor(0xFFCDB8E6.toInt()); setPadding(px(68), 0, 0, 0)
                })
                val tick = object : Runnable {
                    override fun run() {
                        val s = ((System.currentTimeMillis() - from) / 1000).coerceAtLeast(0)
                        tv.text = if (s < 3600) String.format(java.util.Locale.ROOT, "+%d:%02d", s / 60, s % 60)
                            else String.format(java.util.Locale.ROOT, "+%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
                        main.postDelayed(this, 1000 - System.currentTimeMillis() % 1000)
                    }
                }
                // Ticks only while the card is on screen.
                tv.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: View) = tick.run()
                    override fun onViewDetachedFromWindow(v: View) = main.removeCallbacks(tick)
                })
            }
        }

        var answered = false
        if (actions.isNotEmpty()) {
            val buttons = LinearLayout(c).apply { setPadding(px(66), px(14), 0, 0) }
            actions.forEach { a ->
                buttons.addView(TextView(c).apply {
                    text = a.label; textSize = 15f; gravity = Gravity.CENTER; isFocusable = true; isClickable = true
                    setPadding(px(18), 0, px(18), 0)
                    setTextColor(c.getColorStateList(R.color.chip_text)); setBackgroundResource(R.drawable.chip)
                    setOnClickListener { answered = true; dismiss(c); a.run() }
                }, LinearLayout.LayoutParams(-2, px(40)).apply { marginEnd = px(12) })
            }
            card.addView(buttons)
            // Back closes without answering.
            card.isFocusable = false
            card.setOnKeyListener { _, code, e ->
                if (code == KeyEvent.KEYCODE_BACK && e.action == KeyEvent.ACTION_UP) { dismiss(c); true } else false
            }
            buttons.getChildAt(0).post { buttons.getChildAt(0).requestFocus() }
            (0 until buttons.childCount).forEach { i ->
                buttons.getChildAt(i).setOnKeyListener { _, code, e ->
                    if (code == KeyEvent.KEYCODE_BACK) { if (e.action == KeyEvent.ACTION_UP) dismiss(c); true } else false
                }
            }
        }

        var flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        if (actions.isEmpty()) flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val lp = WindowManager.LayoutParams(px(560), WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, flags, PixelFormat.TRANSLUCENT,
        ).apply { if (center) gravity = Gravity.CENTER else { gravity = Gravity.TOP or Gravity.END; x = px(40); y = px(36) } }
        // "Display over other apps" (granted over adb) first; without it, Candy's always-on helper service can still show it.
        val usedWm = runCatching { wm.addView(card, lp); wm }.getOrElse {
            val hostWm = HomeKeyService.instance?.getSystemService(WindowManager::class.java) ?: return@getOrElse null
            lp.type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            runCatching { hostWm.addView(card, lp); hostWm }.getOrNull()
        } ?: return@post
        current = card
        currentWm = usedWm
        CandyService.refreshClock()
        TripBanner.refresh()
        main.postDelayed({
            if (current === card) { dismiss(c); if (!answered) onTimeout() }
        }, timeoutMs)
    } }

    private var watching = false

    /**
     * The TV going off clears every card, shown or waiting. Their timeouts count uptime, which
     * stands still while the TV sleeps, so a bedtime or sleep-timer card would otherwise still be
     * there, long out of date, when the TV comes back on. No [show]'s onTimeout runs: nobody is
     * watching any more, and turning the TV off was the answer.
     */
    fun watchScreen(c: Context) {
        if (watching) return
        watching = true
        val app = c.applicationContext
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(x: Context, i: android.content.Intent) {
                clearAll(app)
                // A sleep timer's job is done once the TV is off.
                if (Timers.endsAt(app, Timers.SLEEP) != null) Timers.cancel(app, Timers.SLEEP)
            }
        }
        val f = android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_OFF)
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED)
        else app.registerReceiver(r, f)
    }

    fun clearAll(c: Context) {
        main.post { queue.clear(); dismiss(c) }
    }

    fun dismiss(c: Context) {
        val v = current ?: return
        current = null
        runCatching { (currentWm ?: c.getSystemService(WindowManager::class.java)).removeView(v) }
        currentWm = null
        CandyService.refreshClock()
        TripBanner.refresh()
        queue.removeFirstOrNull()?.let { next -> main.post(next) }
    }
}
