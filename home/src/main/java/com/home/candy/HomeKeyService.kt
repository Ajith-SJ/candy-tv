package com.home.candy

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Intent
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/**
 * Google TV opens its own home screen on Home whichever app is set as home, so this service
 * keeps Candy in front instead, without disabling anything of Google's:
 *  - Home pressed on the remote: open Candy (the key never reaches Google's home).
 *  - Google's home screen came up anyway (after boot, Back out of an app, a key we didn't see):
 *    open Candy over it.
 *  - Home held: open Google TV's home and leave it there until the next short Home press.
 * Only the Home key and which window is in front are looked at; every other key returns at once.
 */
class HomeKeyService : AccessibilityService() {

    private var longPressed = false
    /** Set by a long press: the person wants Google's home screen, so don't cover it. */
    private var googleWanted = false
    private var lastOpened = 0L

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) remoteUsed()
        if (event.keyCode != KeyEvent.KEYCODE_HOME) return false
        Debug.log(TAG, "Home key ${event.action} repeat=${event.repeatCount}")
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0) longPressed = false
                else if (!longPressed && event.eventTime - event.downTime >= LONG_PRESS_MS) {
                    longPressed = true
                    googleWanted = true
                    open(ComponentName(GOOGLE_HOME, GOOGLE_HOME_ACTIVITY))
                }
            }
            KeyEvent.ACTION_UP -> if (!longPressed) {
                googleWanted = false
                openCandy()
            }
        }
        return true
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Debug.enabled = applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        // Also runs after every restart of the TV: put back the reminders Android dropped.
        Bedtime.schedule(this)
        Overlay.watchScreen(this)   // the TV going off clears leftover cards
        TripBanner.start(this)      // the train you picked, on top of every screen
        Plan.get(this)?.let { Plan.schedule(this, it) }
        Timers.restore(this)
        // Connected while a Candy screen is already up (after an update): it has its own big clock.
        ownClock = CandyService.screenOpen
        refreshClock()
        // The soundbar's level on screen whenever it changes.
        val hud = VolumeHud(this).also { volumeHud = it }
        Soundbar.watch(this) { hud.show(it) }
    }

    private var volumeHud: VolumeHud? = null

    override fun onDestroy() {
        Soundbar.stopWatching()
        volumeHud?.remove()
        removeClock()
        TripBanner.stop()
        instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Moving around in an app (focus, scrolling, a pointer): someone is using the remote.
        if (event != null && event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) { remoteUsed(); return }
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        // Candy's own screens with a big clock don't need the small one; everything else gets it.
        val pkg = event.packageName?.toString().orEmpty()
        val cls = event.className?.toString().orEmpty()
        // Only a real app screen coming to the front counts: the keyboard, toasts and system
        // panels also report window changes and must not move the clock.
        if (pkg.isNotEmpty() && pkg != packageName && isActivity(pkg, cls)) {
            ownClock = false
            refreshClock()
        }
        if (pkg != GOOGLE_HOME) return
        Debug.log(TAG, "Google home window: $cls (googleWanted=$googleWanted)")
        // Google's home comes back to the front as its activity or just as a view: either way, unless
        // it's one of its panels (the settings/profile dashboard from holding Home, search).
        // Nor while Candy is going through Settings to set up the remote (it opens Candy when done).
        if (googleWanted || RemoteSync.running || PANELS.any { cls.contains(it, ignoreCase = true) }) return
        openCandy()
    }

    fun openCandy(force: Boolean = false) {
        // One Home press can report Google's window more than once.
        val now = SystemClock.uptimeMillis()
        if (!force && now - lastOpened < 800) return
        lastOpened = now
        open(ComponentName(this, HomeActivity::class.java))
    }

    private fun open(component: ComponentName) {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setComponent(component)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        runCatching { startActivity(intent) }
    }

    private val activityCache = HashMap<String, Boolean>()

    private fun isActivity(pkg: String, cls: String) = activityCache.getOrPut("$pkg/$cls") {
        runCatching { packageManager.getActivityInfo(android.content.ComponentName(pkg, cls), 0); true }.getOrDefault(false)
    }

    override fun onInterrupt() = Unit

    // ---------------------------------------------------------------- clock over other apps

    private var clock: android.widget.TextView? = null
    /** One of Candy's own screens is open (they show the time themselves); each reports it in onResume/onPause. */
    var ownClock = false
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    /** The clock is showing because the remote was just used (it fades after [WAKE_MS]). */
    private var awake = false
    private val sleepClock = Runnable { awake = false; refreshClock() }

    /** Every second while the bedtime countdown runs, otherwise every minute. */
    private val tick = object : Runnable {
        override fun run() {
            val c = clock ?: return
            val left = Bedtime.countdownLeftMs(this@HomeKeyService)
            if (left != null) {
                val sec = (left + 999) / 1000
                c.text = String.format(java.util.Locale.ROOT, "%d:%02d", sec / 60, sec % 60)
                c.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_moon, 0, 0, 0)
                main.postDelayed(this, 1000L - System.currentTimeMillis() % 1000L)
            } else {
                // Countdown just ended (or the clock isn't wanted any more): let refreshClock decide.
                if (c.compoundDrawablesRelative[0] != null) { main.post { refreshClock() }; return }
                c.text = android.text.format.DateFormat.format("HH:mm", System.currentTimeMillis())
                c.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, 0, 0)
                main.postDelayed(this, 60_000L - System.currentTimeMillis() % 60_000L)
            }
        }
    }

    /** The remote was used: show the clock for a few seconds (in "when using the remote" mode). */
    private fun remoteUsed() {
        main.removeCallbacks(sleepClock)
        main.postDelayed(sleepClock, WAKE_MS)
        if (!awake) { awake = true; refreshClock() }
    }

    /**
     * Shows or hides the corner chip: the bedtime countdown always (from 20 min before midnight),
     * otherwise the clock per the setting (only after a remote press, always, or never).
     * Never over Candy's own screens (they show the time) or a Candy card.
     */
    fun refreshClock() {
        val prefs = CandyPrefs(this)
        val countdown = Bedtime.countdownLeftMs(this) != null
        val want = !ownClock && !CandyService.dreaming && !Overlay.visible && (countdown || when (prefs.clockMode) {
            CandyPrefs.CLOCK_ALWAYS -> true
            CandyPrefs.CLOCK_REMOTE -> awake
            else -> false
        })
        if (!want) { hideClock(); return }
        val c = clock ?: createClock()
        c.visibility = android.view.View.VISIBLE
        c.alpha = if (countdown) 0.9f else prefs.clockAlpha
        if (!countdown) c.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, 0, 0)
        main.removeCallbacks(tick)
        tick.run()
    }

    private fun createClock(): android.widget.TextView {
        val d = resources.displayMetrics.density
        val v = android.widget.TextView(this).apply {
            textSize = 20f
            setTextColor(0xFFFFFFFF.toInt())
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding((14 * d).toInt(), (5 * d).toInt(), (14 * d).toInt(), (5 * d).toInt())
            compoundDrawablePadding = (8 * d).toInt()
            compoundDrawableTintList = android.content.res.ColorStateList.valueOf(0xFFB79CFF.toInt())
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 16 * d; setColor(0x99000000.toInt()) }
        }
        val lp = android.view.WindowManager.LayoutParams(
            android.view.WindowManager.LayoutParams.WRAP_CONTENT, android.view.WindowManager.LayoutParams.WRAP_CONTENT,
            android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            android.graphics.PixelFormat.TRANSLUCENT,
        // Below where apps keep their top bars (Internet's toolbar, YouTube's buttons).
        ).apply {
            gravity = android.view.Gravity.TOP or android.view.Gravity.END; x = (28 * d).toInt(); y = (120 * d).toInt()
            windowAnimations = 0
        }
        runCatching { getSystemService(android.view.WindowManager::class.java).addView(v, lp) }
            .onFailure { android.util.Log.w(TAG, "clock window failed", it) }
        clock = v
        return v
    }

    /**
     * Hides the clock without removing its window: adding or removing a window over a playing
     * video makes this TV's compositor rebuild the frame, which shows as a brief flicker.
     */
    private fun hideClock() {
        main.removeCallbacks(tick)
        clock?.visibility = android.view.View.GONE
    }

    /** Only when the service stops for good. */
    private fun removeClock() {
        val v = clock ?: return
        clock = null
        main.removeCallbacks(tick)
        runCatching { getSystemService(android.view.WindowManager::class.java).removeView(v) }
    }

    companion object {
        /** The running service, for the clock settings and bedtime's "turn off". */
        @Volatile var instance: HomeKeyService? = null
        private const val GOOGLE_HOME = "com.google.android.apps.tv.launcherx"
        private const val GOOGLE_HOME_ACTIVITY = "$GOOGLE_HOME.home.HomeActivity"
        private const val LONG_PRESS_MS = 600L
        /** How long the clock stays after the last remote press. */
        private const val WAKE_MS = 6000L
        private const val TAG = "CandyHome"
        private val PANELS = listOf("Dashboard", "Search", "Settings", "Input", "Profile", "Account")
    }
}
