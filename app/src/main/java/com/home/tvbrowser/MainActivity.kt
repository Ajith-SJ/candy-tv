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
    private lateinit var grid: PosterGrid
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
    private lateinit var history: History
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
        history = History(prefs)
        adBlock = AdBlocker(this)
        desktopMode = prefs.getBoolean("desktop", true)

        setupUserAgents()
        setupWebView()
        setupToolbar()
        setupTvView()

        cursor.listener = this
        btnVpn.setOnClickListener { openVpnApp(reconnect = vpnOn != true) }
        refreshVpn()
        // Default requests exclude VPN networks; drop that filter so we hear about the VPN too.
        connectivity.registerNetworkCallback(
            NetworkRequest.Builder().removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(),
            networkCallback,
        )
        root.viewTreeObserver.addOnGlobalLayoutListener { updateCursorBounds() }

        guardedSites.forEach { addGuardScript(it) }
        val start = intent?.dataString ?: prefs.getString("last_url", null) ?: HOME
        askResume(start)
        load(start)
        focusPage()
        handler.postDelayed(keepAwakeCheck, KEEP_AWAKE_INTERVAL_MS)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.dataString?.let { askResume(it); load(it); focusPage() }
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
            val hd = VPN_SITES.flatMap { listOf("https://$it", "https://*.$it") }.toSet()
            WebViewCompat.addDocumentStartJavaScript(web, FORCE_HD_JS + PROFILE_JS, hd)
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
        findViewById<View>(R.id.btn_tv).setOnClickListener { if (!grid.isShowing) scanPage(manual = true) }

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

    // ---------------------------------------------------------------- click hijackers

    /** Until when (uptime) leaving the site counts as an ad's redirect: just after a pop-up trick. */
    @Volatile private var adRedirectUntil = 0L

    private fun isAdRedirect(r: WebResourceRequest): Boolean {
        if (!r.isForMainFrame || SystemClock.uptimeMillis() > adRedirectUntil) return false
        val u = r.url.toString()
        return u.startsWith("http") && !sameSite(currentUrl, u)
    }

    /** Sites whose link clicks are kept from their scripts (LITE_JS, window.__tvGuard): seen hijacking. */
    private val guardedSites by lazy { (prefs.getStringSet("guarded_sites", null).orEmpty() + GUARDED_SITES).toMutableSet() }

    private fun siteRoot(url: String) = Uri.parse(url).host?.lowercase()?.split('.')?.takeLast(2)?.joinToString(".")
        ?.takeIf { it.contains('.') }

    private fun addGuardScript(root: String) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        runCatching {
            WebViewCompat.addDocumentStartJavaScript(web, "window.__tvGuard=1;",
                setOf("https://$root", "https://*.$root", "http://$root", "http://*.$root"))
        }
    }

    /** The page tried a pop-up trick: from now on (and on later visits) its link clicks are guarded. */
    private fun guard(url: String) {
        val root = siteRoot(url) ?: return
        // Sites whose own links run through their scripts (single-page apps) are never guarded.
        if (!url.startsWith("http") || root in VPN_SITES || root in NEVER_GUARDED) return
        web.evaluateJavascript("window.__tvGuard=1", null)
        if (guardedSites.add(root)) {
            prefs.edit().putStringSet("guarded_sites", guardedSites - GUARDED_SITES.toSet()).apply()
            addGuardScript(root)
        }
    }

    // ---------------------------------------------------------------- continue watching

    /** Opened from Candy's Continue watching: where that film was left (url, seconds). */
    private var resumeAsked: Pair<String, Double>? = null

    private fun askResume(url: String) {
        // YouTube continues by itself, per account. (JioHotstar's web player starts an episode
        // opened by its address from the beginning, so it is continued here too.)
        if (Uri.parse(url).host.orEmpty().contains("youtube")) return
        resumeAsked = stats.resumeAt(url)?.let { url to it }
    }

    /** Also called as a site moves to its player without loading a page (JioHotstar, after "Who's watching?"). */
    private fun resumeIfAsked(url: String) {
        val (want, at) = resumeAsked ?: return
        if (!Stats.sameVideo(url, want)) return
        resumeAsked = null
        web.evaluateJavascript("window.__tvResume=$at", null)
        val s = at.toLong()
        val time = if (s >= 3600) String.format(java.util.Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
            else String.format(java.util.Locale.ROOT, "%d:%02d", s / 60, s % 60)
        // JioHotstar plays by itself; other sites mostly wait for play.
        showOsd(if (isVpnSite(url)) "Continuing from $time" else "Press play: it continues from $time")
    }

    private fun isVpnSite(url: String) =
        (History.host(url) ?: "").let { h -> VPN_SITES.any { h == it || h.endsWith(".$it") } }

    // ---------------------------------------------------------------- TV view

    /** A list was asked for from the grid (a section, the next page, a search, Back): show it there. */
    private var gridWanted = false
    /** The list page left with "Website": not covered again until you go elsewhere. */
    private var gridDeclined: String? = null
    private var playerMode = false
    private var playerIndex = 0

    /** Sites that open in TV view by themselves: the ones you used it on. */
    private val tvSites by lazy { (prefs.getStringSet("tv_sites", null).orEmpty() + TV_SITES).toMutableSet() }

    private fun setupTvView() {
        grid = PosterGrid(this, root, { web.settings.userAgentString }, object : PosterGrid.Listener {
            override fun onOpenItem(url: String) { gridWanted = false; grid.hide(); load(url) }
            override fun onOpenList(url: String) { gridWanted = true; grid.showLoading(); load(url) }
            override fun onSearch() = askSearch()
            override fun onWebsite() { gridDeclined = currentUrl; grid.hide(); focusPage() }
            override fun decodeInPage(url: String, width: Int, done: (Bitmap?) -> Unit) = pageThumb(url, width, done)
        })
    }

    /**
     * Has the page draw a picture into a JPEG for the grid: the web engine reads formats this
     * TV's Android can't (AVIF). Only the site's own pictures (others can't be read back).
     */
    private fun pageThumb(url: String, width: Int, done: (Bitmap?) -> Unit, tries: Int = 0) {
        val js = THUMB_JS.replace("__U__", JSONObject.quote(url)).replace("__W__", width.toString())
        web.evaluateJavascript(js) { res ->
            val r = runCatching { org.json.JSONTokener(res).nextValue() as? String }.getOrNull()
            when {
                r == null -> if (tries < 15) handler.postDelayed({ pageThumb(url, width, done, tries + 1) }, 400) else done(null)
                r.startsWith("data:image") -> {
                    val bytes = android.util.Base64.decode(r.substringAfter(","), android.util.Base64.DEFAULT)
                    done(android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                }
                else -> done(null)
            }
        }
    }

    private val scanRunnable = Runnable { scanPage(manual = false) }

    private fun maybeScan(url: String) {
        if (!gridWanted && siteRoot(url) !in tvSites) return
        handler.removeCallbacks(scanRunnable)
        // Lists often fill in just after the page reports loaded.
        handler.postDelayed(scanRunnable, 900)
    }

    /** Shows the page's posters as the grid, or failing that its video player full screen. */
    private fun scanPage(manual: Boolean) {
        val url = currentUrl
        if (!url.startsWith("http")) {
            if (manual) showOsd("TV view works on websites")
            if (gridWanted) { gridWanted = false; grid.hide(); focusPage() }
            return
        }
        web.evaluateJavascript(POSTERS_JS) { res ->
            if (currentUrl != url) return@evaluateJavascript
            val page = runCatching { JSONObject(org.json.JSONTokener(res).nextValue() as String) }.getOrNull()
            val n = page?.optJSONArray("items")?.length() ?: 0
            val q = Uri.parse(url)
            val search = q.getQueryParameter("s") != null || q.getQueryParameter("q") != null || q.path.orEmpty().contains("search")
            val wanted = gridWanted
            gridWanted = false
            val isList = page != null && (n >= 6 || ((search || manual || wanted) && n >= 1))
            if (isList && (manual || wanted || url != gridDeclined)) {
                grid.show(page!!, url)
                cursor.hideNow()
                if (manual) rememberTvSite(url)
            } else {
                if (grid.isShowing) { grid.hide(); focusPage() }
                if (manual || siteRoot(url) in tvSites) enterPlayerMode(auto = !manual)
            }
        }
    }

    private fun rememberTvSite(url: String) {
        val root = siteRoot(url) ?: return
        if (tvSites.add(root)) prefs.edit().putStringSet("tv_sites", tvSites - TV_SITES.toSet()).apply()
    }

    /** Back in the grid: the previous page, shown in the grid again if it's a list. */
    private fun gridBack() {
        if (web.canGoBack()) { gridWanted = true; grid.showLoading(); web.goBack() }
        else { grid.hide(); focusPage() }
    }

    private fun askSearch() {
        val input = EditText(this).apply {
            setSingleLine(); hint = "Film or actor"; imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        }
        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle("Search " + Uri.parse(currentUrl).host.orEmpty().removePrefix("www."))
            .setView(input)
            .setPositiveButton("Search") { _, _ -> runSearch(input.text.toString()) }
            .setNegativeButton("Cancel", null)
            .create()
        input.setOnEditorActionListener { _, _, _ -> dialog.dismiss(); runSearch(input.text.toString()); true }
        dialog.show()
        input.requestFocus()
        input.postDelayed({ imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT) }, 200)
    }

    private fun runSearch(q: String) {
        if (q.isBlank()) return
        gridWanted = true
        grid.showLoading()
        web.evaluateJavascript(SEARCH_JS.replace("__Q__", JSONObject.quote(q.trim()))) { ok ->
            if (ok != "true") { gridWanted = false; grid.hide(); focusPage(); showOsd("This site has no search box") }
        }
    }

    /** The page's video player (index-th, cycling) fills the screen; the toolbar steps aside. */
    private fun enterPlayerMode(auto: Boolean, index: Int = 0) {
        web.evaluateJavascript(PLAYER_JS.replace("__A__", index.toString())) { res ->
            val r = res?.trim('"').orEmpty()
            if (r.isEmpty() || r == "none" || r == "null") { if (!auto) showOsd("No video player on this page"); return@evaluateJavascript }
            val first = !playerMode
            playerMode = true
            playerIndex = index
            toolbar.visibility = View.GONE
            cursor.hideNow()
            showOsd(if (first) "OK  play/pause   ◀ ▶  skip   ▲  other player   ▼  pointer   Back  page" else "Player $r")
        }
    }

    private fun exitPlayerMode() {
        if (!playerMode) return
        playerMode = false
        toolbar.visibility = View.VISIBLE
        web.evaluateJavascript(PLAYER_JS.replace("__A__", "'off'"), null)
    }

    /** OK in player view: play/pause the video, or press the player's own play button if it has none yet. */
    private fun playerToggle() {
        web.evaluateJavascript(PLAYER_PP_JS) { res ->
            when (res?.trim('"')) {
                "playing" -> showOsd("▶  Playing")
                "paused" -> showOsd("❚❚  Paused")
                else -> onCursorClick(cursor.width / 2f, cursor.height / 2f)
            }
        }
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

        // TV view's grid is ordinary Android views: arrows move between posters by themselves.
        if (grid.isShowing && customView == null) {
            if (code == KeyEvent.KEYCODE_BACK) { if (!down) gridBack(); return true }
            if (code in MEDIA_KEYS) return true
            return super.dispatchKeyEvent(e)
        }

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

        // Player view: the remote drives the video, as in a TV app.
        if (playerMode && customView == null && !cursor.isShowing && code in DPAD_KEYS) {
            if (down && e.repeatCount == 0) when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT -> videoCommand("-10")
                KeyEvent.KEYCODE_DPAD_RIGHT -> videoCommand("10")
                KeyEvent.KEYCODE_DPAD_UP -> enterPlayerMode(auto = false, index = playerIndex + 1)
                KeyEvent.KEYCODE_DPAD_DOWN -> cursor.show()
                else -> playerToggle()
            }
            return true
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
            playerMode && cursor.isShowing -> cursor.hideNow()
            // In TV view, Back from a film goes straight back to the list it came from.
            playerMode && web.canGoBack() && siteRoot(currentUrl) in tvSites -> {
                exitPlayerMode(); gridWanted = true; grid.showLoading(); web.goBack()
            }
            playerMode -> { exitPlayerMode(); focusPage() }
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
                "frame" -> showOsd(if (arg == "'pp'") "▶ ❚❚" else if (arg.startsWith("-")) "⟲  10 s" else "10 s  ⟳")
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

    /** Where and when the last click went, so a click an ad grabbed can be passed on (see [clickThrough]). */
    private var lastClick: Triple<Float, Float, Long>? = null
    private var lastClickThrough = 0L

    /**
     * Pop-under ads lay an invisible layer over the page, or catch clicks in their own handler,
     * so a click opens their window instead of the poster under the pointer. With that window
     * blocked, the click did nothing. If the page stayed put, click the same spot once more:
     * the layer is gone by then, so it reaches what you pointed at. Once per click, at most
     * every 2 s, so a site that keeps doing it can't make the browser click on its own.
     */
    private fun clickThrough() {
        val (x, y, at) = lastClick ?: return
        val now = SystemClock.uptimeMillis()
        if (now - at > 1500 || now - lastClickThrough < 2000) return
        lastClick = null
        lastClickThrough = now
        val before = web.url
        handler.postDelayed({
            if (!loading && web.url == before && customView == null) {
                onCursorClick(x, y)
                lastClick = null
            }
        }, 400)
    }

    override fun onCursorClick(x: Float, y: Float) {
        lastClick = Triple(x, y, SystemClock.uptimeMillis())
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
            if (isAdRedirect(request)) { showOsd("Blocked an ad redirect"); return true }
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
            // Ads also leave by posting a form, which never reaches shouldOverrideUrlLoading.
            // "204 No Content" makes the browser stay on the page.
            if (request.method == "POST" && isAdRedirect(request)) {
                return WebResourceResponse("text/plain", "utf-8", 204, "No Content", emptyMap(), ByteArrayInputStream(ByteArray(0)))
            }
            if (!request.isForMainFrame && adBlock.isBlocked(request.url.host)) {
                return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
            }
            return null
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            exitPlayerMode()
            if (!gridWanted) grid.hide()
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
            if (isVpnSite(url)) view.evaluateJavascript(FORCE_HD_JS + PROFILE_JS, null)
            resumeIfAsked(url)
            maybeScan(url)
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
            // Pages also rewrite their address as they leave (YouTube's "?themeRefresh"); only
            // the page actually on screen goes into History.
            if (!isReload && view.url == url) history.visit(url)
            if (gridWanted) maybeScan(url)
            onNavigated(url)
            view.evaluateJavascript(LITE_JS, null)
            resumeIfAsked(url)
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
            view.url?.let { history.title(it, currentTitle) }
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
                when {
                    adBlock.isBlocked(host) || !sameSite(currentUrl, url) -> {
                        showOsd("Blocked a pop-up to ${host.orEmpty().removePrefix("www.")}")
                        guard(currentUrl)
                        clickThrough()
                    }
                    // The page opening itself again: an ad "tab-under", which then sends this tab
                    // to the ad. Stay, and keep the site's scripts away from link clicks from now on.
                    url.substringBefore('#') == currentUrl.substringBefore('#') -> {
                        showOsd("Blocked an ad redirect")
                        guard(currentUrl)
                    }
                    else -> web.loadUrl(url)
                }
                // Whatever the page does next to leave the site is the ad's half of the trick.
                adRedirectUntil = SystemClock.uptimeMillis() + 3000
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

        /** Frequently visited sites (not already pinned) and the latest pages. */
        @JavascriptInterface
        fun history(): String = if (isHome(currentUrl)) {
            val pinned = runCatching {
                val a = org.json.JSONArray(bookmarks.toJson())
                (0 until a.length()).mapNotNull { History.host(a.getJSONObject(it).getString("url")) }.toSet()
            }.getOrDefault(emptySet())
            history.toJson(pinned)
        } else "null"

        @JavascriptInterface
        fun removeHistory(url: String) { if (isHome(currentUrl)) history.remove(url) }

        @JavascriptInterface
        fun removeSite(host: String) { if (isHome(currentUrl)) history.removeSite(host) }

        @JavascriptInterface
        fun clearHistory() { if (isHome(currentUrl)) history.clear() }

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
        /** Known click hijackers, guarded from the first visit (more are learned: guard()). */
        private val GUARDED_SITES = listOf("tamilgun.now", "arivumani.net")
        /** Sites that open in TV view from the start (more are added when you use it). */
        private val TV_SITES = listOf("tamilgun.now")

        /** The page's picture links (posters), its sections, next page and search, for TV view. */
        private const val POSTERS_JS = """(function(){
  var here = location.href.split('#')[0];
  function abs(u){ try { return new URL(u, location.href).href; } catch (e) { return ''; } }
  function site(h){ return h.split('.').slice(-2).join('.'); }
  var mySite = site(location.hostname);
  function picture(a){
    var im = a.querySelector('img'), src = '';
    if (im) {
      src = im.currentSrc || im.src || '';
      ['data-src','data-lazy-src','data-original','data-srcset','srcset'].forEach(function(k){
        var v = im.getAttribute(k);
        if (v && (!src || /^data:|placeholder|blank|lazy|spacer/i.test(src))) src = v.trim().split(/[\s,]+/)[0];
      });
    }
    if (!src) {
      var els = [a].concat([].slice.call(a.querySelectorAll('[style*="url("],[data-bg],[data-background]')));
      for (var i = 0; i < els.length && !src; i++) {
        var e = els[i], m = ((e.getAttribute('style') || '') + ' url(' + (e.getAttribute('data-bg') || e.getAttribute('data-background') || '') + ')')
          .match(/url\(\s*["']?([^"')\s]+)/);
        if (m && m[1]) src = m[1];
      }
    }
    src = src ? abs(src) : '';
    return /^https?:/.test(src) ? src : '';
  }
  function title(a, im){
    var t = a.getAttribute('title') || a.getAttribute('aria-label') || '';
    if (!t) { var h = a.querySelector('h1,h2,h3,h4,h5,.title,[class*="title"]'); if (h) t = h.innerText; }
    if (!t) t = (a.innerText || '').trim();
    if (!t && im) t = im.alt || im.title || '';
    if (!t) { var c = a.closest('article,li,.item,[class*="item"],[class*="card"],[class*="post"]');
      if (c) { var h2 = c.querySelector('h1,h2,h3,h4,.title,[class*="title"]'); if (h2) t = h2.innerText; } }
    return t.replace(/\s+/g, ' ').trim().slice(0, 90);
  }
  // What the card says besides the title: quality badge, category, year. Decides "is it a film"
  // (not an episode, trailer, live stream or show) and "is it HD" (a CAM copy is not).
  var NOT_FILM = /\b(s\d+\s*e(p)?\s*\d+|episodes?|ep\s*\d+|trailer|teaser|promo|glimpse|making|live|bigg\s*boss|unseen|day[- ]?\d+|\d{1,2}-\d{1,2}-\d{2,4}|serial|web\s*series|tv\s*shows?|cricket|match|highlights|songs?|audio\s*launch|interview|review)\b/i;
  var CAM = /^(cam|camrip|hdcam|ts|hdts|telesync|predvd|pre-dvd|dvdscr|tc)$/i;
  var HD = /^(hd|uhd|fhd|4k|1080p|720p|hdrip|web-?dl|web-?rip|blu-?ray|bdrip|hq)$/i;
  function about(a, t){
    var card = a.closest('article,li,[class*="item"],[class*="card"],[class*="post"],[class*="box"]') || a, tags = [];
    [].forEach.call(card.querySelectorAll('*'), function(e){
      if (e.children.length) return;
      var x = (e.textContent || '').replace(/\s+/g, ' ').trim();
      if (x && x.length <= 24 && x !== t) tags.push(x);
    });
    var q = tags.some(function(x){ return CAM.test(x); }) || /\b(cam|hdcam|predvd)\b/i.test(t) ? 'CAM'
      : tags.some(function(x){ return HD.test(x); }) || /\b(hd|uhd|4k|1080p)\b/i.test(t) ? 'HD' : '';
    var year = ''; tags.some(function(x){ var m = x.match(/^(19|20)\d{2}$/); if (m) year = m[0]; return !!m; });
    var cat = tags.filter(function(x){ return /movie|series|show|serial|dubbed|malayalam|tamil|telugu|hindi|kannada|english|cricket|live/i.test(x); })[0] || '';
    var film = !NOT_FILM.test(t) && !/series|show|serial|cricket|live|episode/i.test(cat);
    return {q: q, y: year, c: cat, f: film};
  }
  var seen = {}, items = [];
  [].forEach.call(document.querySelectorAll('a[href]'), function(a){
    var href = a.href.split('#')[0];
    if (!/^https?:/.test(href) || href === here || seen[href]) return;
    var u; try { u = new URL(href); } catch (e) { return; }
    if (site(u.hostname) !== mySite) return;                   // ads and other sites
    var img = picture(a); if (!img) return;
    var im = a.querySelector('img'), r = (im || a).getBoundingClientRect();
    if (r.width < 70 || r.height < 70 || r.width > r.height * 3.5) return;   // icons, logos, banners
    if (u.pathname === '/' || u.pathname === '') return;
    var cs = getComputedStyle(a); if (cs.display === 'none' || cs.visibility === 'hidden') return;
    seen[href] = 1;
    var t = title(a, im), ab = about(a, t);
    items.push({u: href, i: img, t: t, w: Math.round(r.width), h: Math.round(r.height), q: ab.q, y: ab.y, c: ab.c, f: ab.f});
  });
  var next = document.querySelector('link[rel=next],a[rel=next],a.next.page-numbers,a.nextpostslink,.pagination a.next,.nav-previous a');
  if (!next) next = [].find.call(document.querySelectorAll('a[href]'), function(a){
    return /^(next|next page|older posts|»|›|>|next ›|next »)$/i.test((a.innerText || '').trim()); });
  // The site's sections: button-like links with a short name (Home, HD Movies, Web Series).
  var sections = [], sseen = {};
  [].forEach.call(document.querySelectorAll('a[href]'), function(a){
    var href = a.href.split('#')[0], t = (a.innerText || '').replace(/\s+/g, ' ').trim();
    if (!/^https?:/.test(href) || sseen[href] || seen[href] || t.length < 3 || t.length > 24 || a.querySelector('img')) return;
    var u; try { u = new URL(href); } catch (e) { return; }
    if (site(u.hostname) !== mySite || u.search) return;
    var r = a.getBoundingClientRect();
    if (r.width < 80 || r.height < 30) return;
    sseen[href] = 1; sections.push({u: href, t: t});
  });
  var search = !!document.querySelector('input[type=search],input[name=s],input[name=q],input[name=search]');
  var name = ((document.querySelector('meta[property="og:site_name"]') || {}).content || '').split(/ [-|–—:] /)[0].trim()
    || location.hostname.replace(/^www\./, '');
  return JSON.stringify({items: items, sections: sections.slice(0, 12), next: next ? next.href : '', search: search, site: name, title: document.title});
})()"""

        /** Starts drawing __U__ into a JPEG (no more than __W__ px wide); null until ready, 'x' if it can't. */
        private const val THUMB_JS = """(function(u, w){
            var all = window.__tvThumbs || (window.__tvThumbs = {});
            if (u in all) return all[u];
            all[u] = null;
            var im = new Image();
            im.onload = function(){
              try {
                var c = document.createElement('canvas'), k = Math.min(1, w / im.naturalWidth);
                c.width = Math.round(im.naturalWidth * k); c.height = Math.round(im.naturalHeight * k);
                c.getContext('2d').drawImage(im, 0, 0, c.width, c.height);
                all[u] = c.toDataURL('image/jpeg', 0.85);
              } catch (e) { all[u] = 'x'; }
            };
            im.onerror = function(){ all[u] = 'x'; };
            im.src = u;
            return null;
        })(__U__, __W__)"""

        /** Types __Q__ into the site's own search box and sends it; false when there is none. */
        private const val SEARCH_JS = """(function(q){
            var i = document.querySelector('input[type=search],input[name=s],input[name=q],input[name=search]');
            if (!i) return false;
            var name = i.name || 's', f = i.form;
            if (f && (f.method || 'get').toLowerCase() === 'get') {
              var u = new URL(f.getAttribute('action') || location.href, location.href), p = new URLSearchParams(new FormData(f));
              p.set(name, q); u.search = p.toString(); location.href = u.href; return true;
            }
            if (f) { i.value = q; f.submit(); return true; }
            location.href = location.origin + '/?' + name + '=' + encodeURIComponent(q); return true;
        })(__Q__)"""

        /**
         * Player view: the page's __A__-th big player (a frame or a video, cycling) fixed over the
         * whole page; 'off' puts it back. Returns "2 of 3 · host" or "none".
         */
        private const val PLAYER_JS = """(function(a){
            var old = document.querySelector('[data-tv-player]');
            if (old) { old.setAttribute('style', old.getAttribute('data-tv-style') || ''); old.removeAttribute('data-tv-player'); }
            document.documentElement.classList.remove('tv-player');
            if (a === 'off') return 'off';
            var c = [].filter.call(document.querySelectorAll('iframe,video'), function(e){
              var r = e.getBoundingClientRect(), s = getComputedStyle(e);
              return r.width >= innerWidth * 0.4 && r.height >= 150 && s.display !== 'none' && s.visibility !== 'hidden';
            });
            if (!c.length) return 'none';
            var i = a % c.length, e = c[i];
            e.setAttribute('data-tv-style', e.getAttribute('style') || '');
            e.setAttribute('data-tv-player', '1');
            e.style.cssText += ';position:fixed!important;left:0!important;top:0!important;width:100vw!important;' +
              'height:100vh!important;max-width:none!important;max-height:none!important;margin:0!important;border:0!important;' +
              'transform:none!important;z-index:2147483647!important;background:#000!important';
            if (!document.getElementById('tv-player-css')) {
              var st = document.createElement('style'); st.id = 'tv-player-css';
              st.textContent = 'html.tv-player,html.tv-player body{overflow:hidden!important}';
              (document.head || document.documentElement).appendChild(st);
            }
            document.documentElement.classList.add('tv-player');
            var host = ''; try { host = new URL(e.src || e.currentSrc).hostname.replace(/^www\./, ''); } catch (x) {}
            return (i + 1) + ' of ' + c.length + (host ? ' · ' + host : '');
        })(__A__)"""

        /** OK in player view: 'playing'/'paused', or 'tap' when its player has no video to drive yet. */
        private const val PLAYER_PP_JS = """(function(){
            var e = document.querySelector('[data-tv-player]');
            if (!e) return 'tap';
            if (e.tagName === 'VIDEO') { if (e.paused) { e.play(); return 'playing'; } e.pause(); return 'paused'; }
            var fv = window.__tvFrameVid, src = window.__tvFrameSrc, w = e.contentWindow;
            if (!fv || !src || Date.now() - fv.at > 10000) return 'tap';
            // The reporting player must be inside this frame (or be it).
            for (var s = src, k = 0; k < 5 && s; k++) {
              if (s === w) { src.postMessage({__tvCmd: 'pp'}, '*'); return fv.on ? 'paused' : 'playing'; }
              try { if (s === s.parent) break; s = s.parent; } catch (x) { break; }
            }
            return 'tap';
        })()"""

        private val NEVER_GUARDED = listOf("youtube.com", "google.com", "einthusan.tv", "netflix.com", "primevideo.com")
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
            if(!v){
              // A player in another site's frame that reported lately (LITE_JS): ask it.
              var fv=window.__tvFrameVid, src=window.__tvFrameSrc;
              if(fv && src && Date.now()-fv.at<10000){ src.postMessage({__tvCmd:a},'*'); return 'frame'; }
              return 'none';
            }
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
         * JioHotstar asks "Who's watching?" on every visit, which stops an episode opened from
         * Candy. Its cookie names the profile used last (userPID): that one is chosen, once per
         * visit to the picker. A profile with a PIN still asks for it.
         */
        private const val PROFILE_JS = """(function(){
            if (window.__tvProfile) return; window.__tvProfile = true;
            var last = 0;
            setInterval(function(){
              if (location.pathname.indexOf('/onboarding/profile') < 0 || Date.now() - last < 10000) return;
              var m = document.cookie.match(/(?:^|; )userPID=([^;]+)/);
              var el = m && document.getElementById(decodeURIComponent(m[1]));
              if (el) { last = Date.now(); el.click(); }
            }, 700);
        })();"""

        /**
         * Hotstar over the VPN: every video piece takes ~1 s to start arriving, so the player's
         * speed guess stays tiny and it sits at 240p although the line carries 1080p (2-3 Mbit/s).
         * Its player is Shaka (window.HSPlayer.shaka): catch each player instance and give its
         * quality picker a floor of 1080p. Only a real hold-up mid-play steps the floor down
         * (720p, then none): the empty buffer of a new episode or a skip is ignored for 40 s.
         * The floor climbs back after the buffer stays full for 30 s, and every new episode
         * starts again at 1080p.
         */
        private const val FORCE_HD_JS = """(function(){
            if (window.__tvHd) return; window.__tvHd = true;
            var STEPS = [1080, 720, 0], GRACE = 40000, players = [];
            function hook(){
              var S = window.shaka || (window.HSPlayer && window.HSPlayer.shaka);
              var proto = S && S.Player && S.Player.prototype;
              if (!proto) return false;
              if (proto.__tvHd) return true;
              proto.__tvHd = true;
              Object.getOwnPropertyNames(proto).forEach(function(m){
                var f = proto[m];
                if (typeof f !== 'function' || m === 'constructor') return;
                proto[m] = function(){
                  if (players.indexOf(this) < 0) players.push(this);
                  return f.apply(this, arguments);
                };
              });
              return true;
            }
            function ahead(v){
              for (var i = 0; i < v.buffered.length; i++)
                if (v.buffered.start(i) <= v.currentTime + 0.5 && v.buffered.end(i) > v.currentTime)
                  return v.buffered.end(i) - v.currentTime;
              return 0;
            }
            function set(p, step){
              p.__tvStep = step; p.__tvFull = 0; p.__tvSince = Date.now();
              try { p.configure({abr: {restrictions: {minHeight: STEPS[step]}}}); } catch (e) {}
            }
            setInterval(function(){
              if (!hook()) return;
              var now = Date.now();
              players = players.filter(function(p){ try { return !!p.getMediaElement(); } catch (e) { return false; } });
              players.forEach(function(p){
                var v = p.getMediaElement(), uri = null;
                try { uri = p.getAssetUri(); } catch (e) {}
                if (uri !== p.__tvUri) { p.__tvUri = uri; set(p, 0); }
                if (v.seeking || Math.abs(v.currentTime - (p.__tvT || 0)) > 15) p.__tvSince = now;
                p.__tvT = v.currentTime;
                if (v.paused || now - p.__tvSince < GRACE) return;
                var b = ahead(v), stalled = v.readyState < 3 || b < 3;
                try { stalled = stalled || p.isBuffering(); } catch (e) {}
                if (stalled) { if (p.__tvStep < STEPS.length - 1) set(p, p.__tvStep + 1); return; }
                p.__tvFull = b >= 25 ? p.__tvFull + 1 : 0;
                if (p.__tvFull >= 10 && p.__tvStep > 0) set(p, p.__tvStep - 1);
              });
            }, 3000);
        })();"""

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
              // The programme itself: long, or on a watch page. Players often start it muted while
              // they load, well after the click that opened it, so it must not be taken for a trailer.
              if (isFinite(v.duration) && v.duration > 300) return false;
              if (/\/watch\b/.test(location.pathname)) return false;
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

            // Sites caught hijacking clicks (see guard() in Kotlin) get window.__tvGuard: a click on
            // a real link then goes to the link alone. Ad scripts listening for clicks (they open
            // the page again in a "new tab" and send this one to an ad) never hear of it.
            function realLink(t){
              var a = t && t.closest && t.closest('a[href]');
              return !!a && /^https?:/.test(a.href) && a.href.split('#')[0] !== location.href.split('#')[0];
            }
            ['pointerdown','mousedown','pointerup','mouseup','touchstart','touchend','click','auxclick'].forEach(function(type){
              window.addEventListener(type, function(e){
                if (window.__tvGuard && e.isTrusted && realLink(e.target)) e.stopImmediatePropagation();
              }, true);
            });

            // Players inside other sites' frames (TamilGun and the like embed theirs): every frame
            // with a programme-length video tells the page about it every few seconds, for keeping
            // the screen on, the stats and Candy's Continue watching. The page can answer with a
            // time to continue from (window.__tvResume, set by the browser), once.
            function longest(){
              var best = null;
              [].forEach.call(document.querySelectorAll('video'), function(v){
                if (isFinite(v.duration) && v.duration > 300 && (!best || v.duration > best.duration)) best = v; });
              return best;
            }
            // Players reset the time when they load the stream, so the jump waits until it plays.
            var seekTo = 0;
            function report(){
              var v = longest();
              if (v && seekTo && !v.paused && v.readyState > 2) {
                if (v.currentTime < seekTo - 30) v.currentTime = seekTo;
                seekTo = 0;
              }
              if (v) try { top.postMessage({__tvVid: {pos: v.currentTime, dur: v.duration,
                on: !v.paused && !v.ended && !v.muted && v.volume > 0}}, '*'); } catch (e) {}
            }
            setInterval(report, 3000);
            window.addEventListener('message', function(e){
              var d = e.data;
              if (!d || typeof d !== 'object') return;
              if (d.__tvVid && window === top) {
                // Several players (servers) report: the one playing counts, else the latest.
                var all = window.__tvFrames || (window.__tvFrames = new Map()), now = Date.now(), best = null;
                d.__tvVid.at = now; all.set(e.source, d.__tvVid);
                var bestSrc = null;
                all.forEach(function(v, src){ if (now - v.at < 20000 && (!best || (v.on && !best.on) || (v.on === best.on && v.at > best.at))) { best = v; bestSrc = src; } });
                window.__tvFrameVid = best; window.__tvFrameSrc = bestSrc;
                // Pages often carry several players (servers): each gets the time once, and the
                // one you play jumps there. Done once one plays past it.
                var t = window.__tvResume, told = window.__tvTold || (window.__tvTold = new Set());
                if (t && d.__tvVid.on && d.__tvVid.pos >= t - 30) window.__tvResume = 0;
                else if (t && e.source && !told.has(e.source)) { told.add(e.source); e.source.postMessage({__tvSeek: t}, '*'); }
              }
              if (typeof d.__tvSeek === 'number') seekTo = d.__tvSeek;
              // The remote, from the browser (play/pause or a skip in seconds), for this frame's player.
              if (d.__tvCmd !== undefined && window !== top) {
                var v = longest() || [].find.call(document.querySelectorAll('video'), function(x){ return x.readyState > 0; });
                if (v) {
                  if (d.__tvCmd === 'pp') { if (v.paused) v.play(); else v.pause(); }
                  else if (typeof d.__tvCmd === 'number') v.currentTime = Math.max(0, v.currentTime + d.__tvCmd);
                  setTimeout(report, 300);
                } else [].forEach.call(document.querySelectorAll('iframe'), function(f){
                  try { f.contentWindow.postMessage(d, '*'); } catch (x) {} });
              }
            });

            // Google's and YouTube's cookie window (EU, so whenever the VPN is off) covers the
            // page with its buttons below the screen: answer it with "Reject all", as you'd pick.
            // Only on their own sites, only that exact button, and only in the first seconds.
            if (/(^|\.)(google\.[a-z.]+|youtube\.com)$/.test(location.hostname)) {
              var REJECT = /^(reject all|alle ablehnen|tout refuser|rechazar todo|rifiuta tutto|alles afwijzen)$/i;
              var tries = 0, timer = setInterval(function(){
                if (++tries > 20) return clearInterval(timer);
                var b = [].find.call(document.querySelectorAll('button,[role=button]'), function(x){
                  return REJECT.test((x.innerText || x.getAttribute('aria-label') || '').trim());
                });
                if (b) { clearInterval(timer); b.click(); }
              }, 750);
            }
        })()"""

        /**
         * null unless a video with sound is playing; then what the page says about it, from its
         * schema.org data (JioHotstar has series/season/episode, language, genre) and og:image.
         */
        private const val WATCHING_JS = """(function(){
            // A player in another site's frame reports itself (LITE_JS); recent reports only.
            var fv = window.__tvFrameVid;
            if (fv && Date.now() - fv.at > 20000) fv = null;
            if (![].some.call(document.querySelectorAll('video'), function(v){
              return !v.paused && !v.ended && !v.muted && v.volume > 0; }) && !(fv && fv.on)) return null;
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
            else if (fv) { m.pos = fv.pos; m.dur = fv.dur; }
            var img = document.querySelector('meta[property="og:image"],meta[name="twitter:image"]');
            // Small poster for the start page (JioHotstar's image CDN resizes on request).
            if (img) m.img = img.content.replace('/upload/f_auto/', '/upload/f_auto,w_240/');
            // Sites without one usually show the film's poster (TamilGun: from TMDB).
            if (!m.img) { var p = document.querySelector('.tmdb-poster img,img[alt="Poster" i],[class*="poster" i] img');
              if (p && /^https:/.test(p.src)) m.img = p.src; }
            return m;
        })()"""
    }
}
