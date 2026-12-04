package com.home.tvbrowser

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.RectF
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import android.text.TextUtils
import org.json.JSONObject
import java.io.ByteArrayInputStream

class MainActivity : Activity(), CursorView.Listener {

    private lateinit var root: FrameLayout
    private lateinit var toolbar: ViewGroup
    private lateinit var omnibox: EditText
    private lateinit var webHolder: FrameLayout
    private lateinit var web: WebView
    private lateinit var progress: ProgressBar
    private lateinit var fullscreen: FrameLayout
    private lateinit var cursor: CursorView
    private lateinit var osd: TextView
    private lateinit var btnBack: ImageButton
    private lateinit var btnForward: ImageButton
    private lateinit var btnStar: ImageButton
    private lateinit var btnUa: ImageButton
    private lateinit var btnVpn: TextView

    private lateinit var bookmarks: Bookmarks
    private lateinit var stats: Stats
    private lateinit var adBlock: AdBlocker
    private lateinit var desktopUa: String
    private lateinit var mobileUa: String

    private val prefs by lazy { getSharedPreferences("browser", MODE_PRIVATE) }
    private val imm by lazy { getSystemService(InputMethodManager::class.java) }
    private val handler = Handler(Looper.getMainLooper())

    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null
    private var desktopMode = true
    private var webScale = 1f
    private var edgeBusy = false
    private var edgeStarted = 0L
    private var lastBackPress = 0L
    private var loading = false
    private var lastCrash = 0L
    private var reloadOnResume = false
    private var vpnOn: Boolean? = null
    private var pausedForVpn = false
    private var resumed = false
    private var lastTick = 0L
    private var lastStatsSave = 0L
    private val quality = QualityWatch()
    private lateinit var notice: View
    /** The notice on screen offers ▲ to reconnect the VPN. */
    private var noticeVpn = false
    /** ▲ went down while the reconnect offer applied; its release reconnects. */
    private var vpnKeyArmed = false

    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = refreshVpn()
        override fun onLost(network: Network) = refreshVpn()
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = refreshVpn()
    }

    @Volatile
    private var currentUrl = HOME
    private var currentTitle = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashGuard()
        setContentView(R.layout.activity_main)

        root = findViewById(R.id.root)
        toolbar = findViewById(R.id.toolbar)
        omnibox = findViewById(R.id.omnibox)
        webHolder = findViewById(R.id.web_holder)
        web = findViewById(R.id.web)
        progress = findViewById(R.id.progress)
        fullscreen = findViewById(R.id.fullscreen)
        cursor = findViewById(R.id.cursor)
        osd = findViewById(R.id.osd)
        btnBack = findViewById(R.id.btn_back)
        btnForward = findViewById(R.id.btn_forward)
        btnStar = findViewById(R.id.btn_star)
        btnUa = findViewById(R.id.btn_ua)
        btnVpn = findViewById(R.id.btn_vpn)
        notice = findViewById(R.id.notice)

        webScale = resources.displayMetrics.density
        bookmarks = Bookmarks(prefs)
        stats = Stats(prefs)
        adBlock = AdBlocker(this)
        desktopMode = prefs.getBoolean("desktop", true)

        setupUserAgents()
        setupWebView()
        setupToolbar()

        cursor.listener = this
        btnVpn.setOnClickListener { openVpnApp(reconnect = vpnOn != true) }
        refreshVpn()
        // Default requests exclude VPN networks; drop that filter so we hear about the VPN too.
        connectivity.registerNetworkCallback(
            NetworkRequest.Builder().removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(),
            networkCallback,
        )
        root.viewTreeObserver.addOnGlobalLayoutListener { updateCursorBounds() }

        val start = intent?.dataString ?: prefs.getString("last_url", null) ?: HOME
        load(start)
        focusPage()
        handler.postDelayed(keepAwakeCheck, KEEP_AWAKE_INTERVAL_MS)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.dataString?.let { load(it); focusPage() }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        lastTick = SystemClock.uptimeMillis()
        web.onResume()
        if (reloadOnResume) {
            reloadOnResume = false
            load(if (currentUrl.startsWith("http")) currentUrl else HOME)
        }
        refreshVpn()
        handler.removeCallbacks(qualityCheck)
        handler.postDelayed(qualityCheck, QUALITY_INTERVAL_MS)
    }

    override fun onPause() {
        resumed = false
        handler.removeCallbacks(qualityCheck)
        stats.save()
        if (currentUrl.startsWith("http")) prefs.edit().putString("last_url", currentUrl).apply()
        cursor.hideNow()
        web.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        try { connectivity.unregisterNetworkCallback(networkCallback) } catch (_: Exception) {}
        web.destroy()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- setup

    private fun setupUserAgents() {
        val def = WebSettings.getDefaultUserAgent(this)
        val major = Regex("Chrome/(\\d+)").find(def)?.groupValues?.get(1) ?: "130"
        // Present as regular Chrome rather than an embedded WebView.
        desktopUa = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/$major.0.0.0 Safari/537.36"
        mobileUa = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/$major.0.0.0 Safari/537.36"
    }

    /** If the app itself ever crashes, don't reopen the page that caused it. */
    private fun installCrashGuard() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            prefs.edit().remove("last_url").commit()
            previous?.uncaughtException(t, e)
        }
    }

    /**
     * A page can kill the web engine (heavy sites on a 2 GB device). Swap in a fresh
     * WebView and reload instead of crashing; go home if it keeps happening.
     */
    private fun recoverFromRendererCrash(dead: WebView, crashed: Boolean) {
        if (dead !== web) {
            dead.destroy(); return
        }
        customView?.let { fullscreen.removeView(it) }
        customView = null
        customCallback = null
        fullscreen.visibility = View.GONE
        findViewById<View>(R.id.content).visibility = View.VISIBLE

        webHolder.removeView(dead)
        dead.destroy()
        web = WebView(this)
        webHolder.addView(web, 0, FrameLayout.LayoutParams(-1, -1))
        setupWebView()

        // Android freeing memory while we're in the background isn't the page's fault: just
        // reload when the user comes back.
        if (!crashed || !resumed) {
            reloadOnResume = true
            return
        }
        val now = SystemClock.uptimeMillis()
        val repeated = now - lastCrash < 30_000
        lastCrash = now
        if (repeated || !currentUrl.startsWith("http")) {
            load(HOME); showOsd("That page keeps crashing, so I went home")
        } else {
            load(currentUrl); showOsd("The page crashed, reloading…")
        }
        focusPage()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        // Page inspection over adb, only while USB/wireless debugging is switched on.
        WebView.setWebContentsDebuggingEnabled(
            android.provider.Settings.Global.getInt(contentResolver, android.provider.Settings.Global.ADB_ENABLED, 0) == 1)
        web.setBackgroundColor(getColor(R.color.bg))
        web.setDownloadListener { _, _, _, _, _ -> showOsd("Downloads aren't supported on the TV") }
        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = false
            displayZoomControls = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(true)
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            userAgentString = if (desktopMode) desktopUa else mobileUa
        }
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(web, true)
        }
        web.isFocusable = true
        web.isFocusableInTouchMode = true
        web.addJavascriptInterface(HomeBridge(), "TVHome")
        // Install the page tweaks before the site's own scripts run, so autoplaying previews
        // are caught from the start. onPageFinished still injects them as a fallback.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(web, LITE_JS, setOf("*"))
        }
        web.webViewClient = Client()
        web.webChromeClient = Chrome()
        updateUaButton()
    }

    private fun setupToolbar() {
        btnBack.setOnClickListener { if (web.canGoBack()) web.goBack() }
        btnForward.setOnClickListener { if (web.canGoForward()) web.goForward() }
        findViewById<View>(R.id.btn_reload).setOnClickListener {
            if (loading) web.stopLoading() else web.reload()
            focusPage()
        }
        findViewById<View>(R.id.btn_home).setOnClickListener { load(HOME); focusPage() }
        btnStar.setOnClickListener { toggleBookmark() }
        btnUa.setOnClickListener { toggleDesktop() }

        omnibox.setOnEditorActionListener { _, actionId, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId != EditorInfo.IME_NULL || enter) {
                // Nothing typed: stay on the current page.
                if (omnibox.text.isNotBlank()) load(toUrl(omnibox.text.toString()))
                imm.hideSoftInputFromWindow(omnibox.windowToken, 0)
                focusPage()
                true
            } else false
        }
        omnibox.setOnFocusChangeListener { _, has ->
            if (has) {
                // Start empty so you can type straight away (the TV keyboard can't replace a
                // selection); the current address stays visible as the grey hint.
                omnibox.setText("")
                omnibox.hint = if (isHome(currentUrl)) getString(R.string.omnibox_hint)
                    else currentUrl.removePrefix("https://").removePrefix("http://").removePrefix("www.")
            } else {
                omnibox.hint = getString(R.string.omnibox_hint)
                showUrl(currentUrl)
            }
        }
    }

    // ---------------------------------------------------------------- navigation

    private fun load(url: String) {
        web.loadUrl(url)
    }

    private fun toUrl(input: String): String {
        val t = input.trim()
        if (t.isEmpty()) return HOME
        if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://").containsMatchIn(t)) return t
        if (!t.contains(' ') && Regex("^[^\\s]+\\.[a-zA-Z]{2,}(:\\d+)?(/.*)?$").matches(t)) return "https://$t"
        return "https://www.google.com/search?q=" + Uri.encode(t)
    }

    private fun isHome(url: String?) = url == null || url.startsWith(HOME)

    private fun showUrl(url: String) {
        if (omnibox.hasFocus()) return
        val text = if (isHome(url)) "" else url.removePrefix("https://").removePrefix("http://").removePrefix("www.")
        if (omnibox.text.toString() != text) omnibox.setText(text)
    }

    private fun isSameSite(a: String, b: String) = Uri.parse(a).host == Uri.parse(b).host

    /** Same registrable site, e.g. einthusan.tv and cdn.einthusan.tv. */
    private fun sameSite(a: String, b: String): Boolean {
        fun root(u: String) = Uri.parse(u).host?.lowercase()?.split('.')?.takeLast(2)?.joinToString(".")
        val ra = root(a) ?: return false
        return ra.isNotEmpty() && ra == root(b)
    }

    private fun onNavigated(url: String) {
        currentUrl = url
        showUrl(url)
        btnBack.isEnabled = web.canGoBack()
        btnBack.alpha = if (web.canGoBack()) 1f else 0.4f
        btnForward.isEnabled = web.canGoForward()
        btnForward.alpha = if (web.canGoForward()) 1f else 0.4f
        val starred = bookmarks.contains(url)
        if (starred != starShown) {
            starShown = starred
            btnStar.setImageResource(if (starred) R.drawable.ic_star else R.drawable.ic_star_border)
        }
    }

    private var starShown = false

    private fun toggleBookmark() {
        val url = currentUrl
        if (isHome(url)) return
        if (bookmarks.contains(url)) {
            bookmarks.remove(url); showOsd("Removed from bookmarks")
        } else {
            bookmarks.add(currentTitle, url); showOsd("Added to bookmarks")
        }
        onNavigated(url)
    }

    private fun toggleDesktop() {
        desktopMode = !desktopMode
        prefs.edit().putBoolean("desktop", desktopMode).apply()
        web.settings.userAgentString = if (desktopMode) desktopUa else mobileUa
        updateUaButton()
        showOsd(if (desktopMode) "Desktop site" else "Mobile site")
        web.reload()
    }

    private fun updateUaButton() {
        btnUa.setImageResource(if (desktopMode) R.drawable.ic_desktop else R.drawable.ic_mobile)
    }

    // ---------------------------------------------------------------- focus

    private fun focusPage() {
        imm.hideSoftInputFromWindow(omnibox.windowToken, 0)
        resetInputConnection()
        cursor.show()
    }

    /**
     * When memory is tight Android may kill the keyboard app while a page field still holds
     * its connection; the remote's key presses then go to the dead keyboard and are lost.
     * Cycling focus makes the system bind a fresh connection.
     */
    private fun resetInputConnection() {
        if (web.hasFocus()) web.clearFocus()
        web.requestFocus()
        imm.restartInput(web)
    }

    private fun focusToolbar() {
        cursor.hideNow()
        omnibox.requestFocus()
    }

    private fun updateCursorBounds() {
        val target: View = if (customView != null) fullscreen else webHolder
        val t = IntArray(2).also { target.getLocationInWindow(it) }
        val c = IntArray(2).also { cursor.getLocationInWindow(it) }
        val l = (t[0] - c[0]).toFloat()
        val top = (t[1] - c[1]).toFloat()
        val r = RectF(l, top, l + target.width, top + target.height)
        if (r != cursor.bounds) cursor.bounds = r
    }

    // ---------------------------------------------------------------- keys

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val code = e.keyCode
        val down = e.action == KeyEvent.ACTION_DOWN

        if (code in MEDIA_KEYS) {
            if (down && e.repeatCount == 0) mediaKey(code)
            return true
        }
        if (code == KeyEvent.KEYCODE_BACK) {
            if (!down) handleBack()
            return true
        }

        // ▲ reconnects only while the pointer and toolbar are out of the way, so moving the
        // pointer or scrolling up while the notice is showing can't trigger it by accident.
        if (code == KeyEvent.KEYCODE_DPAD_UP) {
            if (down && e.repeatCount == 0) vpnKeyArmed = noticeVpn && notice.visibility == View.VISIBLE &&
                !cursor.isShowing && !toolbar.hasFocus()
            if (vpnKeyArmed) {
                if (!down) { vpnKeyArmed = false; hideNotice.run(); openVpnApp(reconnect = true) }
                return true
            }
        }

        if (toolbar.hasFocus()) return toolbarKey(e)

        if (code in DPAD_KEYS) {
            if (customView != null && !cursor.isShowing) {
                // One action per press: held keys would fire ~20 seeks a second, each a rebuffer.
                if (down && e.repeatCount == 0) when (code) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> videoCommand("-10")
                    KeyEvent.KEYCODE_DPAD_RIGHT -> videoCommand("10")
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> openMenuMode()
                    else -> videoCommand("'pp'")
                }
                return true
            }
            return cursor.onKey(e)
        }
        return super.dispatchKeyEvent(e)
    }

    private fun toolbarKey(e: KeyEvent): Boolean {
        val down = e.action == KeyEvent.ACTION_DOWN
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (down) focusPage()
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP -> return true
        }
        if (omnibox.hasFocus()) {
            when (e.keyCode) {
                // Treat the address bar as one stop in the row instead of moving the text caret.
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (down) {
                        val dir = if (e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) View.FOCUS_LEFT else View.FOCUS_RIGHT
                        omnibox.focusSearch(dir)?.requestFocus()
                    }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    if (!down) {
                        omnibox.selectAll()
                        imm.showSoftInput(omnibox, InputMethodManager.SHOW_IMPLICIT)
                    }
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(e)
    }

    private fun handleBack() {
        when {
            customView != null && cursor.isShowing -> closeMenuMode()
            customView != null -> exitFullscreen()
            toolbar.hasFocus() -> focusPage()
            web.canGoBack() -> web.goBack()
            !isHome(currentUrl) -> load(HOME)
            SystemClock.uptimeMillis() - lastBackPress < 2000 -> finish()
            else -> {
                lastBackPress = SystemClock.uptimeMillis()
                showOsd("Press Back again to exit")
            }
        }
    }

    private fun mediaKey(code: Int) {
        when (code) {
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> videoCommand("10")
            KeyEvent.KEYCODE_MEDIA_REWIND -> videoCommand("-10")
            else -> videoCommand("'pp'")
        }
    }

    /** Plays/pauses ('pp') or seeks by N seconds on the page's main video. */
    private fun videoCommand(arg: String) {
        web.evaluateJavascript(VIDEO_JS.replace("__ARG__", arg)) { res ->
            when (res?.trim('"')) {
                "playing" -> showOsd("▶  Playing")
                "paused" -> showOsd("❚❚  Paused")
                "seek" -> showOsd(if (arg.startsWith("-")) "⟲  10 s" else "10 s  ⟳")
                else -> {
                    // Video is in a frame we can't script: let the site's own player handle keys.
                    val key = when (arg) {
                        "10" -> KeyEvent.KEYCODE_DPAD_RIGHT
                        "-10" -> KeyEvent.KEYCODE_DPAD_LEFT
                        else -> KeyEvent.KEYCODE_SPACE
                    }
                    val target = customView ?: web
                    target.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
                    target.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
                }
            }
        }
    }

    // ---------------------------------------------------------------- cursor

    override fun onCursorClick(x: Float, y: Float) {
        val target = customView ?: web
        if (customView == null) web.requestFocus()
        val (lx, ly) = toLocal(target, x, y)
        val t = SystemClock.uptimeMillis()
        val downEv = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, lx, ly, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        val upEv = MotionEvent.obtain(t, t + 50, MotionEvent.ACTION_UP, lx, ly, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        target.dispatchTouchEvent(downEv)
        target.dispatchTouchEvent(upEv)
        downEv.recycle(); upEv.recycle()
    }

    override fun onCursorHover(x: Float, y: Float) {
        val target = customView ?: web
        val (lx, ly) = toLocal(target, x, y)
        val t = SystemClock.uptimeMillis()
        val ev = MotionEvent.obtain(t, t, MotionEvent.ACTION_HOVER_MOVE, lx, ly, 0).apply {
            source = InputDevice.SOURCE_MOUSE
        }
        target.dispatchGenericMotionEvent(ev)
        ev.recycle()
    }

    /** Shows the pointer over fullscreen video so the player's menus can be used; playback continues. */
    private fun openMenuMode() {
        cursor.show()
    }

    private fun closeMenuMode() {
        val x = cursor.cx
        val y = cursor.cy
        cursor.hideNow()
        onCursorIdle(x, y)
    }

    /**
     * Players keep their controls up while the mouse rests over them, and controls drawn over
     * the video force it off the fast hardware path. Tell the page the mouse left, like a real
     * mouse moving away.
     */
    override fun onCursorIdle(x: Float, y: Float) {
        val target = customView ?: web
        val (lx, ly) = toLocal(target, x, y)
        val t = SystemClock.uptimeMillis()
        val ev = MotionEvent.obtain(t, t, MotionEvent.ACTION_HOVER_EXIT, lx, ly, 0).apply {
            source = InputDevice.SOURCE_MOUSE
        }
        target.dispatchGenericMotionEvent(ev)
        ev.recycle()
    }

    /**
     * Smooth scrolling: a small mouse-wheel step every frame, accelerating while held. Wheel
     * events scroll whatever is under the pointer (popups, rows of posters) and are handled on
     * the engine's compositor thread, so they glide instead of jumping.
     */
    override fun onCursorEdge(dx: Int, dy: Int, heldMs: Long) {
        if (customView != null) return
        val px = minOf(SCROLL_MAX_PX, SCROLL_BASE_PX + heldMs * SCROLL_ACCEL) * resources.displayMetrics.density
        val (lx, ly) = toLocal(web, cursor.cx, cursor.cy)
        val t = SystemClock.uptimeMillis()
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE })
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            x = lx; y = ly
            setAxisValue(MotionEvent.AXIS_VSCROLL, -dy * px / wheelStepPx)
            setAxisValue(MotionEvent.AXIS_HSCROLL, dx * px / wheelStepPx)
        })
        val ev = MotionEvent.obtain(t, t, MotionEvent.ACTION_SCROLL, 1, props, coords, 0, 0, 1f, 1f, 0, 0,
            InputDevice.SOURCE_MOUSE, 0)
        web.dispatchGenericMotionEvent(ev)
        ev.recycle()
        if (dy < 0) checkTopForToolbar()
    }

    private val wheelStepPx by lazy { android.view.ViewConfiguration.get(this).scaledVerticalScrollFactor }

    /** Pushing up at the very top of a page moves focus to the toolbar (read-only probe, ~3x a second). */
    private fun checkTopForToolbar() {
        val now = SystemClock.uptimeMillis()
        if (edgeBusy && now - edgeStarted < 800) return
        if (now - edgeStarted < 350) return
        edgeBusy = true
        edgeStarted = now
        val (lx, ly) = toLocal(web, cursor.cx, cursor.cy)
        val js = AT_TOP_JS
            .replace("__X__", (lx / webScale).toString())
            .replace("__Y__", (ly / webScale).toString())
        web.evaluateJavascript(js) { res ->
            edgeBusy = false
            if (res == "true" && cursor.isShowing) focusToolbar()
        }
    }

    private fun toLocal(target: View, x: Float, y: Float): Pair<Float, Float> {
        val t = IntArray(2).also { target.getLocationInWindow(it) }
        val c = IntArray(2).also { cursor.getLocationInWindow(it) }
        return Pair(x + c[0] - t[0], y + c[1] - t[1])
    }

    // ---------------------------------------------------------------- fullscreen

    private fun enterFullscreen(view: View, callback: WebChromeClient.CustomViewCallback) {
        if (customView != null) {
            callback.onCustomViewHidden(); return
        }
        customView = view
        customCallback = callback
        fullscreen.addView(view, FrameLayout.LayoutParams(-1, -1))
        fullscreen.visibility = View.VISIBLE
        // Android still draws views hidden under the fullscreen layer; skip that GPU work.
        findViewById<View>(R.id.content).visibility = View.INVISIBLE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        cursor.hideNow()
        showOsd("OK  play/pause   ◀ ▶  skip   ▲ ▼  pointer   Back  exit")
    }

    private fun exitFullscreen() {
        val cb = customCallback
        removeCustomView()
        cb?.onCustomViewHidden()
    }

    private fun removeCustomView() {
        val v = customView ?: return
        customView = null
        customCallback = null
        fullscreen.removeView(v)
        fullscreen.visibility = View.GONE
        findViewById<View>(R.id.content).visibility = View.VISIBLE
        focusPage()
    }

    /**
     * Every 15 s: keep the screen awake while a video with sound plays, and add the elapsed time
     * to the start-page stats (watching = a video with sound playing, so muted previews don't count).
     */
    private val keepAwakeCheck = object : Runnable {
        override fun run() {
            if (resumed) {
                web.evaluateJavascript(WATCHING_JS) { res ->
                    val watching = if (res != null && res.startsWith("{")) runCatching { JSONObject(res) }.getOrNull() else null
                    val playing = watching != null
                    if (playing) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else if (customView == null) {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else {
                        // Fullscreen: let the TV sleep once the video is paused. A player in a
                        // frame we can't see into ("none") keeps the screen on, as before.
                        web.evaluateJavascript(FULLSCREEN_VIDEO_JS) { state ->
                            if (state == "\"paused\"" && customView != null)
                                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        }
                    }
                    val now = SystemClock.uptimeMillis()
                    stats.add(minOf(now - lastTick, 2 * KEEP_AWAKE_INTERVAL_MS), watching, currentTitle, currentUrl)
                    lastTick = now
                    if (now - lastStatsSave > 60_000) { stats.save(); lastStatsSave = now }
                }
            }
            handler.postDelayed(this, KEEP_AWAKE_INTERVAL_MS)
        }
    }

    // ---------------------------------------------------------------- VPN

    @Suppress("DEPRECATION")
    private fun isVpnConnected(): Boolean {
        val active = connectivity.activeNetwork?.let { connectivity.getNetworkCapabilities(it) }
        if (active?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) return true
        return connectivity.allNetworks.any {
            connectivity.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
    }

    /** Network callbacks arrive on a background thread; always update the UI on the main one. */
    private fun refreshVpn() {
        handler.post {
            val on = isVpnConnected()
            val previous = vpnOn
            if (on == previous) return@post
            vpnOn = on
            btnVpn.text = if (on) "VPN on" else "VPN off"
            btnVpn.setBackgroundResource(if (on) R.drawable.vpn_chip_on else R.drawable.vpn_chip_off)
            if (isHome(currentUrl)) web.evaluateJavascript("window.onVpn && onVpn($on)", null)
            if (previous == true && !on) onVpnDropped()
            if (previous == false && on) onVpnRestored()
        }
    }

    private fun onStreamingSite() = Uri.parse(currentUrl).host.orEmpty().let { h ->
        VPN_SITES.any { h == it || h.endsWith(".$it") }
    }

    /** Pause JioHotstar and put the remote on the reconnect button: one OK press fixes it. */
    private fun onVpnDropped() {
        if (!onStreamingSite()) {
            showOsd("VPN disconnected"); return
        }
        if (customView != null) exitFullscreen()
        web.evaluateJavascript(PAUSE_ALL_JS) { res -> if (res == "true") pausedForVpn = true }
        cursor.hideNow()
        btnVpn.requestFocus()
        showOsd("VPN dropped — press OK to reconnect")
    }

    private fun onVpnRestored() {
        if (pausedForVpn) {
            pausedForVpn = false
            focusPage()
            web.evaluateJavascript(RESUME_JS, null)
            showOsd("VPN connected — resuming")
        } else {
            showOsd("VPN connected")
        }
    }

    /**
     * reconnect = ask ExpressVPN to connect to its most recent location (set it to an India
     * server once and this always brings India back). Falls back to opening the app.
     */
    private fun openVpnApp(reconnect: Boolean = false) {
        if (reconnect) {
            try {
                startActivity(
                    Intent(VPN_ACTION_RECENT).setPackage(VPN_PACKAGE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                showOsd("Reconnecting VPN to your last location…")
                return
            } catch (_: Exception) {
                // Older/newer ExpressVPN without the shortcut: just open the app.
            }
        }
        val pm = packageManager
        val launch = pm.getLeanbackLaunchIntentForPackage(VPN_PACKAGE) ?: pm.getLaunchIntentForPackage(VPN_PACKAGE)
        try {
            if (launch != null) {
                startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } else {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$VPN_PACKAGE")))
            }
        } catch (_: Exception) {
            showOsd("Couldn't open ExpressVPN")
        }
    }

    private fun setLoading(on: Boolean) {
        loading = on
        progress.visibility = if (on) View.VISIBLE else View.GONE
        findViewById<ImageButton>(R.id.btn_reload).setImageResource(if (on) R.drawable.ic_close else R.drawable.ic_reload)
    }

    private fun showErrorPage(view: WebView, url: String, message: String) {
        val html = assets.open("error.html").bufferedReader().use { it.readText() }
            .replace("{{MESSAGE}}", TextUtils.htmlEncode(message))
            .replace("{{URL}}", TextUtils.htmlEncode(url))
            // A JS string inside an HTML attribute: quote for JS, then escape for HTML.
            .replace("{{URL_JS}}", TextUtils.htmlEncode(JSONObject.quote(url)))
        view.stopLoading()
        view.loadDataWithBaseURL(url, html, "text/html", "utf-8", url)
    }

    private val hideOsd = Runnable { osd.visibility = View.GONE }

    /** Every 5 s while on screen: has the video got worse, and why (see QualityWatch). */
    private val qualityCheck = object : Runnable {
        override fun run() {
            if (!resumed) return
            web.evaluateJavascript(QualityWatch.JS) { res ->
                val state = if (res != null && res.startsWith("{")) runCatching { JSONObject(res) }.getOrNull() else null
                quality.sample(state, isVpnConnected())?.let { showNotice(it) }
            }
            handler.postDelayed(this, QUALITY_INTERVAL_MS)
        }
    }

    private val hideNotice = Runnable { notice.visibility = View.GONE; noticeVpn = false }

    /** A small card at the top, over the video; it goes by itself. */
    private fun showNotice(p: QualityWatch.Problem) {
        findViewById<TextView>(R.id.notice_title).text = p.headline
        findViewById<TextView>(R.id.notice_detail).text = p.detail
        noticeVpn = p.suggestVpn && p.detail.contains("▲")
        notice.visibility = View.VISIBLE
        handler.removeCallbacks(hideNotice)
        handler.postDelayed(hideNotice, if (noticeVpn) 12_000 else 8_000)
    }

    private fun showOsd(text: String) {
        osd.text = text
        osd.visibility = View.VISIBLE
        handler.removeCallbacks(hideOsd)
        handler.postDelayed(hideOsd, 2200)
    }

    private inner class Client : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url
            when (url.scheme?.lowercase()) {
                "http", "https", "about", "data", "javascript", "blob" -> return false
                // Only Internet's own pages (start page, error page); websites can't open local files.
                "file" -> return !url.toString().startsWith("file:///android_asset/")
                "intent" -> {
                    // Sites pushing their app: follow the web fallback if there is one (web addresses only).
                    try {
                        Intent.parseUri(url.toString(), Intent.URI_INTENT_SCHEME)
                            .getStringExtra("browser_fallback_url")
                            ?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                            ?.let { view.loadUrl(it) }
                    } catch (_: Exception) {
                    }
                }
            }
            return true
        }

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            if (!request.isForMainFrame && adBlock.isBlocked(request.url.host)) {
                return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
            }
            return null
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            if (!toolbar.hasFocus() && customView == null) resetInputConnection()
            val host = Uri.parse(url).host.orEmpty()
            if (vpnOn == false && VPN_SITES.any { host == it || host.endsWith(".$it") } && !isSameSite(url, currentUrl)) {
                showOsd("VPN is off — JioHotstar may not play. Select “VPN off” in the toolbar")
            }
            onNavigated(url)
            setLoading(true)
            progress.progress = 5
        }

        override fun onPageFinished(view: WebView, url: String) {
            setLoading(false)
            onNavigated(url)
            view.evaluateJavascript(LITE_JS, null)
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (!request.isForMainFrame) return
            val message = when (error.errorCode) {
                ERROR_HOST_LOOKUP, ERROR_CONNECT, ERROR_TIMEOUT, ERROR_IO ->
                    "Can't reach this site. Check the Wi-Fi or VPN connection, then try again."
                ERROR_FAILED_SSL_HANDSHAKE -> "A secure connection to this site couldn't be made."
                ERROR_REDIRECT_LOOP -> "This site keeps redirecting. Try switching between desktop and mobile site (toolbar), or try the VPN."
                ERROR_BAD_URL, ERROR_UNSUPPORTED_SCHEME -> "That address doesn't look right."
                else -> return
            }
            showErrorPage(view, request.url.toString(), message)
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            val crashed = detail.didCrash()
            handler.post { recoverFromRendererCrash(view, crashed) }
            return true
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            onNavigated(url)
            view.evaluateJavascript(LITE_JS, null)
        }

        override fun onScaleChanged(view: WebView, oldScale: Float, newScale: Float) {
            webScale = newScale
        }
    }

    private inner class Chrome : WebChromeClient() {
        override fun onProgressChanged(view: WebView, newProgress: Int) {
            progress.progress = newProgress
            if (newProgress >= 100) progress.visibility = View.GONE
        }

        override fun onReceivedTitle(view: WebView, title: String?) {
            currentTitle = title ?: ""
        }

        override fun onShowCustomView(view: View, callback: CustomViewCallback) = enterFullscreen(view, callback)

        override fun onHideCustomView() = removeCustomView()

        override fun onPermissionRequest(request: PermissionRequest) {
            // Allow DRM (needed for JioHotstar and other paid streams); refuse camera/mic.
            val drm = request.resources.filter { it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID }
            if (drm.isNotEmpty()) request.grant(drm.toTypedArray()) else request.deny()
        }

        override fun getDefaultVideoPoster(): Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)

        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
            // Only popups the user clicked for, opened in the same tab; ad hosts are dropped.
            if (!isUserGesture) return false
            val tmp = WebView(this@MainActivity)
            var handled = false
            fun open(url: String?) {
                if (handled || url.isNullOrBlank() || url == "about:blank") return
                handled = true
                // Follow a popup only when it stays on the current site; ad pop-unders and
                // redirect tabs always jump off-site, so they're dropped.
                val host = Uri.parse(url).host
                if (!adBlock.isBlocked(host) && sameSite(currentUrl, url)) web.loadUrl(url)
                else showOsd("Blocked a pop-up to ${host.orEmpty().removePrefix("www.")}")
                handler.post { tmp.destroy() }
            }
            tmp.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                    open(r.url.toString()); return true
                }

                override fun onPageStarted(v: WebView, url: String, favicon: Bitmap?) = open(url)
            }
            (resultMsg.obj as WebView.WebViewTransport).webView = tmp
            resultMsg.sendToTarget()
            handler.postDelayed({ if (!handled) { handled = true; tmp.destroy() } }, 5000)
            return true
        }
    }

    /** Lets the built-in start page read and edit bookmarks. */
    private inner class HomeBridge {
        @JavascriptInterface
        fun bookmarks(): String = if (isHome(currentUrl)) bookmarks.toJson() else "[]"

        @JavascriptInterface
        fun remove(url: String) {
            if (isHome(currentUrl)) bookmarks.remove(url)
        }

        @JavascriptInterface
        fun vpnOn(): Boolean = isHome(currentUrl) && isVpnConnected()

        @JavascriptInterface
        fun stats(): String = if (isHome(currentUrl)) stats.toJson() else "null"

        @JavascriptInterface
        fun openVpn(reconnect: Boolean) {
            if (isHome(currentUrl)) handler.post { openVpnApp(reconnect) }
        }
    }

    companion object {
        private const val HOME = "file:///android_asset/home.html"
        private const val VPN_PACKAGE = "com.expressvpn.vpn"
        private val VPN_SITES = listOf("hotstar.com", "jiohotstar.com")
        private const val VPN_ACTION_RECENT = "com.expressvpn.vpn.home.action_quick_recent_location"

        // Pause marks the videos it paused; resume plays only those (not an ad or preview).
        private const val PAUSE_ALL_JS = """(function(){var p=false;
            document.querySelectorAll('video').forEach(function(v){if(!v.paused){v.pause();v.__tvP=1;p=true}});return p})()"""
        private const val RESUME_JS = """(function(){if(window.__tvTouched) __tvTouched();
            document.querySelectorAll('video').forEach(function(v){if(v.__tvP){v.__tvP=0;v.play();}});})()"""
        // Smooth scroll speed in dp per frame: starts gentle, speeds up while held.
        private const val SCROLL_BASE_PX = 12f
        private const val SCROLL_MAX_PX = 70f
        private const val SCROLL_ACCEL = 0.06f
        private const val KEEP_AWAKE_INTERVAL_MS = 15_000L
        private const val QUALITY_INTERVAL_MS = 5_000L

        private val DPAD_KEYS = setOf(
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A,
        )
        private val MEDIA_KEYS = setOf(
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND,
        )

        /** 'playing' if any video plays (even muted), 'paused' if there are videos but none plays, else 'none'. */
        private const val FULLSCREEN_VIDEO_JS = """(function(){
            var v = [].filter.call(document.querySelectorAll('video'), function(x){ return x.readyState > 0; });
            if (!v.length) return 'none';
            return v.some(function(x){ return !x.paused && !x.ended; }) ? 'playing' : 'paused';
        })()"""

        private const val VIDEO_JS ="""(function(a){
            if(window.__tvTouched) __tvTouched();
            var v=[].slice.call(document.querySelectorAll('video')).filter(function(x){return x.readyState>0})
              .sort(function(x,y){return y.clientWidth*y.clientHeight-x.clientWidth*x.clientHeight})[0];
            if(!v) return 'none';
            if(a==='pp'){ if(v.paused){v.play();return 'playing'} v.pause(); return 'paused'; }
            v.currentTime=Math.max(0,v.currentTime+a); return 'seek';
        })(__ARG__)"""

        /**
         * True when nothing under the pointer and not the page itself is scrolled down, i.e. we
         * really are at the top. Read-only: no scrolling and no style queries.
         */
        private const val AT_TOP_JS = """(function(x,y){
            for(var e=document.elementFromPoint(x,y);e;e=e.parentElement) if(e.scrollTop>0) return false;
            return (document.scrollingElement||document.documentElement).scrollTop<=0;
        })(__X__,__Y__)"""

        /**
         * Pure CSS, no ongoing script work (an earlier MutationObserver re-styled whole subtrees
         * on every hover and made pages lag):
         *  - backdrop-filter blur re-blurs moving video every frame on the Chromecast's GPU;
         *  - silent preview videos that autoplay are paused (they decode full HD under page UI);
         *  - in fullscreen, player controls over the video lose shadows and filters, which must
         *    otherwise be blended with every video frame. (Icons and fade animations are kept:
         *    players draw icons as backgrounds and rely on transitions to hide their controls.)
         */
        private const val LITE_JS = """(function(){
            if (window.__tvLite) return; window.__tvLite = true;
            // Times the programme stopped to load (not seeks, not its first seconds): see QualityWatch.
            document.addEventListener('waiting', function(e){
              var v = e.target;
              if (v.tagName === 'VIDEO' && !v.seeking && v.currentTime > 5 && v.duration > 300)
                window.__tvStalls = (window.__tvStalls || 0) + 1;
            }, true);
            // Real download speed: how long each big chunk (video segments) took to arrive, last 6.
            // The plain average would read low whenever the player's buffer is full and it waits.
            try {
              new PerformanceObserver(function(list){
                list.getEntries().forEach(function(r){
                  var ms = r.responseEnd - r.requestStart;
                  if (r.transferSize > 100000 && ms > 0) {
                    var a = window.__tvNet || (window.__tvNet = []);
                    a.push(r.transferSize * 8 / (ms / 1000) / 1e6);
                    if (a.length > 6) a.shift();
                  }
                });
              }).observe({type: 'resource'});
            } catch (e) {}
            var st = document.createElement('style');
            st.textContent = '*{backdrop-filter:none!important;-webkit-backdrop-filter:none!important}' +
              // Hide empty ad slots (standard ad identifiers) so blocked ads leave no blank gaps.
              'ins.adsbygoogle,iframe[id^="google_ads"],iframe[id^="goog_"],.adspace-lb,[id^="div-gpt-ad"]{display:none!important}' +
              ':fullscreen *:not(video){box-shadow:none!important;text-shadow:none!important;filter:none!important}';
            // At document start there may be no <html> yet; appending then would throw and
            // skip everything below.
            function addStyle(){ (document.head || document.documentElement).appendChild(st); }
            if (document.documentElement) addStyle(); else document.addEventListener('DOMContentLoaded', addStyle);

            // Silent preview/trailer videos (home-page banners, hover previews) decode full HD
            // under page UI, which goes through the GPU and makes the whole page stutter.
            // Pause muted videos that start on their own; anything started by a click plays.
            var lastUser = 0;
            function touched(){ lastUser = Date.now(); }
            window.__tvTouched = touched;
            document.addEventListener('pointerdown', touched, true);
            document.addEventListener('keydown', touched, true);
            function isPreview(v){
              if (v.mediaKeys) return false; // DRM-protected = the real programme, never a trailer
              return (v.muted || v.volume === 0) && !document.fullscreenElement && Date.now() - lastUser > 2500;
            }
            document.addEventListener('play', function(e){
              var v = e.target;
              if (v && v.tagName === 'VIDEO' && isPreview(v)) v.pause();
            }, true);
            [].forEach.call(document.querySelectorAll('video'), function(v){ if (!v.paused && isPreview(v)) v.pause(); });

            // Phone-number and OTP boxes are often plain text fields (JioHotstar's is), so the
            // TV keyboard opens as QWERTY. Ask for the number pad when the field or its label
            // says mobile/phone/OTP, or it sits in an OTP box group (JioHotstar: one box per
            // digit inside data-testid="otp-container"). Set just before focus.
            var NUM = /\b(mobile|phone|otp|one[- ]?time|verification|passcode|pin)\b/i;
            function numeric(el){
              if (!el || el.tagName !== 'INPUT') return;
              if (el.type !== 'text' && el.type !== 'search') return;
              var m = el.inputMode;
              if (m === 'numeric' || m === 'tel' || m === 'decimal') return;
              var hint = [el.title, el.placeholder, el.name, el.id, el.autocomplete, el.getAttribute('aria-label')].join(' ');
              for (var p = el.parentElement, k = 0; k < 3 && p; k++, p = p.parentElement) {
                var t = p.innerText || '';
                if (t.length < 80) hint += ' ' + t;
              }
              if (NUM.test(hint) || el.maxLength === 1 || /one-time-code|tel/.test(el.autocomplete) ||
                  el.closest('[data-testid*="otp" i],[id*="otp" i],[class*="otp" i],[name*="otp" i]'))
                el.setAttribute('inputmode', 'numeric');
            }
            function onField(e){ numeric(e.target); }
            document.addEventListener('pointerdown', onField, true);
            document.addEventListener('focusin', onField, true);
        })()"""

        /**
         * null unless a video with sound is playing; then what the page says about it, from its
         * schema.org data (JioHotstar has series/season/episode, language, genre) and og:image.
         */
        private const val WATCHING_JS = """(function(){
            if (![].some.call(document.querySelectorAll('video'), function(v){
              return !v.paused && !v.ended && !v.muted && v.volume > 0; })) return null;
            var m = {};
            function str(x){ x = [].concat(x)[0]; return typeof x === 'string' ? x : (x && x.name) || ''; }
            [].forEach.call(document.querySelectorAll('script[type="application/ld+json"]'), function(s){
              var d; try { d = JSON.parse(s.textContent); } catch (e) { return; }
              [].concat(d['@graph'] || d).forEach(function(o){
                if (!o) return;
                if (o['@type'] === 'TVSeries') {
                  m.series = str(o.name);
                  var se = [].concat(o.containsSeason || [])[0];
                  if (se) {
                    m.season = String(se.seasonNumber || se.name || '');
                    var ep = [].concat(se.episode || [])[0];
                    if (ep) { m.ep = String(ep.episodeNumber || ''); m.epName = str(ep.name); }
                  }
                } else if (o['@type'] === 'Movie') m.movie = str(o.name);
                if (o.inLanguage && !m.lang) m.lang = str(o.inLanguage);
                if (o.genre && !m.genre) m.genre = str(o.genre);
              });
            });
            // How far into the programme (the longest video; ads are short).
            var mv = null;
            [].forEach.call(document.querySelectorAll('video'), function(v){
              if (isFinite(v.duration) && v.duration > 300 && (!mv || v.duration > mv.duration)) mv = v; });
            if (mv) { m.pos = mv.currentTime; m.dur = mv.duration; }
            var img = document.querySelector('meta[property="og:image"]');
            // Small poster for the start page (JioHotstar's image CDN resizes on request).
            if (img) m.img = img.content.replace('/upload/f_auto/', '/upload/f_auto,w_240/');
            return m;
        })()"""
    }
}
