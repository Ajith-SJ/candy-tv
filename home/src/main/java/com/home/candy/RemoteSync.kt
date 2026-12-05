package com.home.candy

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo

/**
 * One tap in Candy's settings: points the remote's volume, power and input buttons at the TV the
 * Chromecast is plugged into now (after moving it to another TV, they still send the old TV's codes).
 *
 * Google keeps those settings to itself, so Candy reads the TV's brand from HDMI and then goes
 * Settings -> Remotes and accessories -> Set up remote buttons on its own, choosing as you would:
 * volume and power "<Brand> TV (IR)", input "Auto (CEC)". The clicks come from Candy's helper
 * service, which reads the screen only while this runs and only in Settings.
 */
object RemoteSync {
    private const val TAG = "CandyRemote"
    private const val SETTINGS = "com.android.tv.settings"
    private const val AUTO = "Auto (CEC)"
    private const val SETUP = "Set up remote buttons"
    private const val STEP_MS = 700L
    private const val TIMEOUT_MS = 45_000L

    /** HDMI manufacturer codes (EDID PnP IDs) of TV makers, as Google names them in the remote setup. */
    private val BRANDS = mapOf(
        "MEI" to "Panasonic", "MAT" to "Panasonic", "GSM" to "LG", "SAM" to "Samsung", "SEC" to "Samsung",
        "SNY" to "Sony", "PHL" to "Philips", "TCL" to "TCL", "HEC" to "Hisense", "HIS" to "Hisense",
        "VIZ" to "Vizio", "TSB" to "Toshiba", "TOS" to "Toshiba", "SHP" to "Sharp", "GRU" to "Grundig",
        "LOE" to "Loewe", "MTC" to "Metz",
    )

    /** The connected TV's brand, from what it reports over HDMI ("Panasonic"), or null if unknown. */
    fun tvBrand(c: Context): String? {
        if (Build.VERSION.SDK_INT < 31) return null
        val info = c.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
            ?.deviceProductInfo ?: return null
        BRANDS[info.manufacturerPnpId?.uppercase()]?.let { return it }
        val name = info.name.orEmpty()
        return BRANDS.values.distinct().firstOrNull { name.contains(it, ignoreCase = true) }
    }

    private class Job(val row: String, val want: String) { var done: String? = null }

    private val main = Handler(Looper.getMainLooper())
    @Volatile var running = false
        private set
    private var brand = ""
    private var jobs = emptyList<Job>()
    private var picking: Job? = null
    private var deadline = 0L
    private var idle = 0

    /** Starts the sync; returns why it can't (nothing done), or null once it is under way. */
    fun start(c: Context, brandOverride: String? = null): String? {
        val svc = HomeKeyService.instance ?: return "Turn on Candy's helper in Accessibility settings first"
        val b = brandOverride ?: tvBrand(c) ?: return "Couldn't tell which TV this is"
        if (Build.VERSION.SDK_INT < 33) return "Needs Android 13 or later"
        if (running) return null
        brand = b
        jobs = listOf(Job("Volume control", "$b TV (IR)"), Job("Power button", "$b TV (IR)"), Job("Input button", AUTO))
        picking = null; idle = 0
        deadline = SystemClock.uptimeMillis() + TIMEOUT_MS
        running = true
        Log.i(TAG, "sync for $b")
        svc.startActivity(Intent(android.provider.Settings.ACTION_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        main.postDelayed(::step, STEP_MS * 2)
        return null
    }

    private fun step() {
        if (!running) return
        val svc = HomeKeyService.instance ?: return finish(false)
        if (SystemClock.uptimeMillis() > deadline || idle > 25) return finish(false)
        val root = svc.rootInActiveWindow
        val focus = root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (root == null || root.packageName != SETTINGS) { main.postDelayed(::step, STEP_MS); return }
        // Nothing focused (touch mode, after a tap or a phone's remote app): a ▼ brings the focus back.
        if (focus == null) {
            svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DPAD_DOWN); idle++
            main.postDelayed(::step, STEP_MS); return
        }

        // In the focused list itself: with "Set up remote buttons" selected, the preview beside it shows the same page.
        val onButtons = inPane(root, focus, "REMOTE BUTTONS") != null || inPane(root, focus, "Add a TV, receiver or soundbar") != null
        val p = picking
        when {
            // A button's choices are open: this TV, or Auto when this TV isn't in Google's list yet.
            p != null && !onButtons -> {
                val target = if (inColumn(root, focus, p.want) != null) p.want else AUTO
                if (goTo(svc, root, focus, target)) { p.done = target; picking = null; Log.i(TAG, "${p.row} -> $target") }
            }
            p != null -> Unit // the choices are still opening
            onButtons -> {
                val job = jobs.firstOrNull { it.done == null } ?: return finish(true)
                val texts = texts(focus)
                // Already right: nothing to change (and nothing re-sent to the remote).
                if (texts.firstOrNull() == job.row && job.want in texts) { job.done = job.want; idle = 0 }
                else if (goTo(svc, root, focus, job.row)) picking = job
            }
            texts(focus).firstOrNull() == SETUP || inColumn(root, focus, SETUP) != null -> goTo(svc, root, focus, SETUP)
            else -> goTo(svc, root, focus, "Remotes and accessories")
        }
        main.postDelayed(::step, STEP_MS)
    }

    /**
     * One move toward the item labelled [text], as with the remote: OK once it has focus (true),
     * otherwise ▲ or ▼ toward it, or ▼ to bring it on screen. Settings' lists act on the focused
     * item and only hold the items in view, so clicking or scrolling them directly goes astray.
     */
    private fun goTo(svc: HomeKeyService, root: AccessibilityNodeInfo, focus: AccessibilityNodeInfo, text: String): Boolean {
        if (texts(focus).firstOrNull() == text) {
            svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DPAD_CENTER); idle = 0; return true
        }
        val target = inColumn(root, focus, text)
        val up = target != null && bounds(target).centerY() < bounds(focus).centerY()
        svc.performGlobalAction(if (up) AccessibilityService.GLOBAL_ACTION_DPAD_UP else AccessibilityService.GLOBAL_ACTION_DPAD_DOWN)
        idle++
        return false
    }

    /**
     * The on-screen item labelled exactly [text] in the focused list: not the preview pane beside
     * it, nor a page title (which can't take focus).
     */
    private fun inColumn(root: AccessibilityNodeInfo, focus: AccessibilityNodeInfo, text: String) =
        inPane(root, focus, text, mustFocus = true)

    /** Any on-screen text labelled exactly [text] in the focused list's pane (headers too). */
    private fun inPane(root: AccessibilityNodeInfo, focus: AccessibilityNodeInfo, text: String, mustFocus: Boolean = false): AccessibilityNodeInfo? {
        val f = bounds(focus)
        return root.findAccessibilityNodeInfosByText(text).firstOrNull {
            val b = bounds(it)
            it.text?.toString() == text && it.isVisibleToUser && b.left < f.right && b.right > f.left && (!mustFocus || focusable(it))
        }
    }

    private fun focusable(n: AccessibilityNodeInfo): Boolean {
        var v: AccessibilityNodeInfo? = n
        while (v != null) { if (v.isFocusable) return true; v = v.parent }
        return false
    }

    private fun bounds(n: AccessibilityNodeInfo) = android.graphics.Rect().also { n.getBoundsInScreen(it) }

    private fun finish(ok: Boolean) {
        running = false
        main.removeCallbacksAndMessages(null)
        val svc = HomeKeyService.instance ?: return
        Log.i(TAG, "done ok=$ok ${jobs.map { "${it.row}=${it.done}" }}")
        svc.openCandy(force = true)
        val power = jobs.getOrNull(1)?.done
        if (ok) Overlay.show(svc, Overlay.Kind.HEADS_UP, "Remote set up for the $brand TV",
            if (power == AUTO) "No $brand TV in Google's remote list yet, so volume and power go over HDMI"
            else "Volume and power: $brand TV · Input: automatic", timeoutMs = 8_000)
        else Overlay.show(svc, Overlay.Kind.HEADS_UP, "Couldn't finish setting up the remote",
            "Settings → Remotes and accessories → Set up remote buttons", timeoutMs = 10_000)
    }

    // ---------------------------------------------------------------- reading Settings' screen

    private fun texts(n: AccessibilityNodeInfo): List<String> {
        val out = ArrayList<String>()
        fun walk(v: AccessibilityNodeInfo?) {
            if (v == null) return
            v.text?.let { out += it.toString() }
            for (i in 0 until v.childCount) walk(v.getChild(i))
        }
        walk(n)
        return out
    }
}
