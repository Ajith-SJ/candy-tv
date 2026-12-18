package com.home.candy

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.res.ColorStateList
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.text.format.DateFormat
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Candy: a calm, ad-free home screen. Continue watching (from the Internet browser's stats),
 * the TV's apps, the time, weather and VPN status. Native views and D-pad focus only, so it
 * opens instantly and stays light on memory.
 */
class HomeActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("candy", MODE_PRIVATE) }
    private val weather by lazy { Weather(this, prefs) }
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }

    private lateinit var greeting: TextView
    private lateinit var clock: TextView
    private lateinit var date: TextView
    private lateinit var weatherChip: TextView
    private lateinit var vpnChip: TextView
    private lateinit var shelf: Shelf
    private lateinit var hero: View
    private lateinit var continueSection: View
    private lateinit var continueRow: LinearLayout
    private lateinit var appsRow: LinearLayout
    private lateinit var timeSection: View
    private lateinit var timeSub: TextView
    private lateinit var timeRow: LinearLayout
    private lateinit var depSlot: FrameLayout
    @Volatile private var depStops: List<Departures.Stop> = emptyList()
    private val depBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    private val netBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    /** Place.version when the stops were found: a new home or walk distance means finding them again. */
    private var depVersion = -1
    private lateinit var smartSection: View
    private lateinit var smartSummary: LinearLayout
    private val smartBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    private lateinit var netSection: View
    private lateinit var netSub: TextView
    private lateinit var netRow: LinearLayout

    private var appsKey = ""
    private var weatherVersion = -1
    private var resumeKey = ""
    private var browserStats: JSONObject? = null
    private var vpnOn = false
    /** "India · Chennai" (country · city websites see) while the VPN is on and known. */
    private var vpnCountry = ""
    private var countryAt = 0L
    /** The VPN puts us in [VPN_COUNTRY]. */
    private var vpnInPlace = false
    private var firstLoad = true
    private var screenTime: ScreenTime? = null
    private var appPackages = emptySet<String>()
    private var traffic: NetInfo? = null
    private var devices: List<HomeNetwork.Device>? = null
    private var devicesAt = 0L
    private lateinit var now: View
    private lateinit var nowPlay: ImageView
    private lateinit var timerBtn: TextView
    private lateinit var sleepBtn: TextView
    /** The music app's session the Now playing card follows. */
    private var media: android.media.session.MediaController? = null
    private var mediaArt = ""
    private var resumed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_home)
        greeting = findViewById(R.id.greeting)
        clock = findViewById(R.id.clock)
        date = findViewById(R.id.date)
        weatherChip = findViewById(R.id.weather)
        vpnChip = findViewById(R.id.vpn)
        shelf = findViewById(R.id.shelf)
        hero = findViewById(R.id.hero)
        // Content cached as one texture; the focus ring is drawn outside it (see Card.kt).
        findViewById<View>(R.id.hero_inner).apply {
            clipToOutline = true
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }
        hero.setOnFocusChangeListener { v, has -> Card.grow(v, has, 1.03f) }
        continueSection = findViewById(R.id.continue_section)
        continueRow = findViewById(R.id.continue_row)
        appsRow = findViewById(R.id.apps_row)
        timeSection = findViewById(R.id.time_section)
        timeSub = findViewById(R.id.time_sub)
        timeRow = findViewById(R.id.time_row)
        depSlot = findViewById(R.id.dep_slot)
        smartSection = findViewById(R.id.smart_section)
        smartSummary = findViewById(R.id.smart_summary)
        findViewById<View>(R.id.smart_panel).setOnClickListener { startActivity(Intent(this, SmartHomeActivity::class.java)) }
        netSection = findViewById(R.id.net_section)
        netSub = findViewById(R.id.net_sub)
        netRow = findViewById(R.id.net_row)
        now = findViewById(R.id.now)
        now.clipToOutline = true
        nowPlay = findViewById(R.id.now_play)
        timerBtn = findViewById(R.id.timer_btn)
        sleepBtn = findViewById(R.id.sleep_btn)
        timerBtn.setOnClickListener { timerPressed(Timers.TIMER) }
        sleepBtn.setOnClickListener { timerPressed(Timers.SLEEP) }
        findViewById<View>(R.id.power_btn).setOnClickListener { CandyService.sleep() }
        findViewById<View>(R.id.now_open).setOnClickListener {
            media?.packageName?.let { pkg -> packageManager.getLeanbackLaunchIntentForPackage(pkg)?.let { launch(it) } }
        }
        findViewById<View>(R.id.now_prev).setOnClickListener { media?.transportControls?.skipToPrevious() }
        findViewById<View>(R.id.now_next).setOnClickListener { media?.transportControls?.skipToNext() }
        nowPlay.setOnClickListener {
            val m = media ?: return@setOnClickListener
            if (NowPlaying.isPlaying(m)) m.transportControls.pause() else m.transportControls.play()
        }
        shelf.viewTreeObserver.addOnGlobalFocusChangeListener { _, now -> if (now != null) follow(now) }

        vpnChip.setOnClickListener { openVpn(reconnect = !vpnOn) }
        findViewById<View>(R.id.settings).setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        vpnChip.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_shield, 0, 0, 0)
        showWeather()
        NetJob.schedule(this)
    }

    override fun onStart() {
        super.onStart()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        runCatching { connectivity.registerNetworkCallback(request, vpnCallback) }
        runCatching {
            getSystemService(android.media.session.MediaSessionManager::class.java)
                .addOnActiveSessionsChangedListener(sessionsChanged, NowPlaying.listener(this), handler)
        }
        followMedia(NowPlaying.pick(this))
    }

    override fun onStop() {
        runCatching { connectivity.unregisterNetworkCallback(vpnCallback) }
        runCatching { getSystemService(android.media.session.MediaSessionManager::class.java).removeOnActiveSessionsChangedListener(sessionsChanged) }
        followMedia(null)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        CandyService.ownScreen(true)
        tick.run()
        refreshVpn()
        refreshApps()
        refreshContinue()
        refreshScreenTime()
        network.run()
        smartHome.run()
        departures.run()
        // Android drops reminders when the TV restarts: put back any for a planned train.
        Plan.get(this)?.let { Plan.schedule(this, it) }
        Bedtime.schedule(this)
        Timers.restore(this)
        showTimers()
        followMedia(NowPlaying.pick(this))
        DepartureRows.town = Place.town(this)
        if (Place.version(this) != weatherVersion) { weatherVersion = Place.version(this); weather.invalidate() }
        if (weather.isStale) thread { weather.fetch(); handler.post { showWeather() } }
        if (currentFocus == null) focusFirst()
    }

    override fun onPause() {
        resumed = false
        CandyService.ownScreen(false)
        handler.removeCallbacks(tick)
        handler.removeCallbacks(nowTick)
        handler.removeCallbacks(network)
        handler.removeCallbacks(smartHome)
        handler.removeCallbacks(departures)
        super.onPause()
    }

    /** Home pressed while already home: back to the start of the rows. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.hasCategory(Intent.CATEGORY_HOME)) {
            listOf(continueRow, appsRow, timeRow).forEach { glide(it.parent as View, 0, 0) }
            glide(shelf, 0, 0)
            focusFirst()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // As the home screen, Back has nowhere to go. Opened from the app list, it closes Candy.
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP && !isDefaultHome()) finish()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    // ---------------------------------------------------------------- top bar

    private val tick = object : Runnable {
        override fun run() {
            val now = Calendar.getInstance()
            clock.text = DateFormat.format("HH:mm", now)
            greeting.text = DateFormat.format("EEE d MMM", now)
            // India time for family, as a quiet second line: "India" muted, the time in white.
            val india = java.time.ZonedDateTime.now(java.time.ZoneId.of("Asia/Kolkata"))
            date.text = android.text.SpannableStringBuilder("India   ").apply {
                val start = length
                append(String.format(Locale.ROOT, "%02d:%02d", india.hour, india.minute))
                setSpan(android.text.style.ForegroundColorSpan(TEXT), start, length, 0)
            }
            showTimers()
            showMarried()
            handler.postDelayed(this, 60_000L - now.get(Calendar.SECOND) * 1000L)
        }
    }

    private fun showWeather() {
        val text = weather.text
        weatherChip.visibility = if (text == null) View.GONE else View.VISIBLE
        // Just the temperature and town up here: the day's high and low crowded the top bar.
        weatherChip.text = text?.replace(Regex("\\s*↑\\S+\\s*↓\\S+"), "")
        weatherChip.setCompoundDrawablesRelativeWithIntrinsicBounds(weather.icon, 0, 0, 0)
    }

    private fun chooseHome() = HomeLocation.choose(this) { homeChanged() }

    private fun homeChanged() {
        weather.invalidate()
        thread { weather.fetch(); handler.post { showWeather() } }
        departures.run()
    }

    private val vpnCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = refreshVpn()
        override fun onLost(network: Network) = refreshVpn()
    }

    private fun refreshVpn() {
        handler.post {
            val was = vpnOn
            vpnOn = connectivity.allNetworks.any {
                connectivity.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            }
            val now = System.currentTimeMillis()
            if (!vpnOn) vpnCountry = ""
            // Just connected: give the tunnel a moment before asking where we appear to be.
            else if (vpnOn != was) fetchCountry(delayMs = 2000)
            else if (now - countryAt > COUNTRY_REFRESH_MS) fetchCountry(delayMs = 0)
            renderVpn()
        }
    }

    /**
     * Which country websites see us in, from GeoJS (free, no key). Some VPN servers are registered
     * in one country but sit in another; GeoJS follows the registration, like streaming sites do.
     */
    private fun fetchCountry(delayMs: Long) {
        handler.postDelayed({
            thread {
                val geo = runCatching {
                    val c = java.net.URL("https://get.geojs.io/v1/ip/geo.json").openConnection() as java.net.HttpURLConnection
                    c.connectTimeout = 6000; c.readTimeout = 6000
                    JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                }.getOrNull()
                val code = geo?.optString("country_code")?.uppercase(Locale.ROOT)?.takeIf { it.length == 2 && it.all { ch -> ch in 'A'..'Z' } }
                handler.post {
                    if (code != null && vpnOn) {
                        val city = geo.optString("city").takeIf { it.isNotEmpty() }?.let { " · $it" } ?: ""
                        vpnCountry = Locale("", code).getDisplayCountry(Locale.ENGLISH) + city
                        vpnInPlace = code == VPN_COUNTRY
                        countryAt = System.currentTimeMillis()
                        renderVpn()
                    }
                }
            }
        }, delayMs)
    }

    /** A shield and a switch: mint and on to the right while connected, pink and off when not. */
    private fun renderVpn() {
        // Mint in the expected country, lemon anywhere else, pink when off.
        val color = when {
            !vpnOn -> PINK_TEXT
            vpnCountry.isNotEmpty() && !vpnInPlace -> LEMON_TEXT
            else -> MINT_TEXT
        }
        vpnChip.text = ""
        vpnChip.contentDescription = if (vpnOn) "VPN on" else "VPN off, press to reconnect"
        val shield = getDrawable(R.drawable.ic_shield)!!.mutate().apply {
            setTintList(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(PLUM, color)))
            setBounds(0, 0, dp(22), dp(22))
        }
        val track = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(10).toFloat(); setColor(if (vpnOn) color else 0xFF8E7AA8.toInt())
        }
        val thumb = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(0xFFFFFFFF.toInt()) }
        val toggle = android.graphics.drawable.LayerDrawable(arrayOf(track, thumb)).apply {
            val w = dp(34); val h = dp(20); val k = dp(16); val pad = dp(2)
            setLayerInset(1, if (vpnOn) w - k - pad else pad, pad, if (vpnOn) pad else w - k - pad, pad)
            setBounds(0, 0, w, h)
        }
        vpnChip.compoundDrawableTintList = null
        vpnChip.setCompoundDrawablesRelative(shield, null, toggle, null)
        vpnChip.isSelected = vpnOn
    }

    private fun openVpn(reconnect: Boolean) {
        if (reconnect && launch(Intent(VPN_ACTION_RECENT).setPackage(VPN_PACKAGE), quiet = true)) return
        packageManager.getLeanbackLaunchIntentForPackage(VPN_PACKAGE)?.let { launch(it) }
    }

    // ---------------------------------------------------------------- featured and continue watching

    /** Other apps' Watch Next entries and the browser's titles, newest first. */
    private fun refreshContinue() = thread {
        val json = runCatching {
            contentResolver.query(STATS_URI, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
        val s = json?.let { runCatching { JSONObject(it) }.getOrNull() }
        val items = (WatchNext.load(this) + WatchNext.fromBrowser(s?.optJSONArray("recent") ?: JSONArray()))
            .sortedByDescending { it.at }
        handler.post {
            browserStats = s
            showContinue(items)
            showToday()
        }
    }

    private fun showContinue(items: List<Resume>) {
        val key = items.joinToString("|") { "${it.pkg}/${it.title}/${it.episode}/${it.at}/${it.progress}/${it.next}" }
        if (key == resumeKey) return
        resumeKey = key
        val hadFocus = hero.hasFocus() || continueRow.hasFocus()
        // Featured: the newest title that has a picture (a bare card looks empty that big).
        val featured = items.firstOrNull { it.picture.isNotEmpty() } ?: items.firstOrNull()
        showHero(featured)
        continueRow.removeAllViews()
        items.filter { it !== featured }.forEachIndexed { i, r -> continueRow.addView(continueCard(r, i)) }
        continueSection.visibility = if (continueRow.childCount > 0) View.VISIBLE else View.GONE
        // First load arrives after the apps row took focus: start on the featured card instead.
        if (hadFocus || currentFocus == null || firstLoad) focusFirst()
        firstLoad = false
    }

    private fun showHero(r: Resume?) {
        if (r == null) { hero.visibility = View.GONE; return }
        hero.visibility = View.VISIBLE
        findViewById<TextView>(R.id.hero_kicker).text = "CONTINUE ON ${r.app.uppercase(Locale.getDefault())}"
        findViewById<TextView>(R.id.hero_title).text = r.title
        // Resume only when we know where you were; otherwise the app or site picks up (and knows if it's finished).
        findViewById<TextView>(R.id.hero_action).text = when {
            r.next -> "Next episode"
            r.progress in 0f..0.92f -> "Resume"
            else -> "Continue"
        }
        findViewById<TextView>(R.id.hero_sub).text = listOf(r.episode, r.meta).filter { it.isNotEmpty() }.joinToString("  ·  ")
        val img = findViewById<ImageView>(R.id.hero_img)
        img.setImageDrawable(null)
        if (r.picture.isNotEmpty()) Images.load(r.picture, img, maxW = 940)
        val bar = findViewById<View>(R.id.hero_progress)
        bar.visibility = if (r.progress >= 0) View.VISIBLE else View.GONE
        findViewById<View>(R.id.hero_progress_fill).layoutParams.width = (dp(110) * r.progress.coerceAtLeast(0f)).toInt()
        hero.setOnClickListener { launch(r.intent) }
    }

    /**
     * The poster alone (posters already carry the title in their artwork), with the progress bar;
     * title and episode sit underneath, outside the cached card, brightening when focused.
     */
    private fun continueCard(r: Resume, index: Int): View {
        val card = tile(CARD_W, CARD_H, GLASS)
        (card.layoutParams as LinearLayout.LayoutParams).marginEnd = 0
        // Without a picture (or if it won't load): the app's icon.
        val appIcon = {
            runCatching { packageManager.getApplicationIcon(r.pkg) }.getOrNull()?.let { icon ->
                card.addView(ImageView(this).apply { setImageDrawable(icon); alpha = 0.9f },
                    0, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER))
            }
            Unit
        }
        if (r.picture.isNotEmpty()) {
            val img = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            card.addView(img, FrameLayout.LayoutParams(-1, -1))
            Images.load(r.picture, img) { card.inner.removeView(img); appIcon() }
        } else appIcon()
        if (r.progress >= 0) {
            card.addView(View(this).apply { setBackgroundColor(0x66000000) }, FrameLayout.LayoutParams(-1, dp(4), Gravity.BOTTOM))
            card.addView(View(this).apply { setBackgroundResource(R.drawable.progress_fill) },
                FrameLayout.LayoutParams((dp(CARD_W) * r.progress).toInt(), dp(4), Gravity.BOTTOM))
        }
        card.contentDescription = r.title
        card.setOnClickListener { launch(r.intent) }

        val caption = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), dp(10), dp(2), 0)
            alpha = CAPTION_DIM
        }
        caption.addView(label(r.title, 15f, TEXT).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
        caption.addView(label(listOf(r.episode, r.app).filter { it.isNotEmpty() }.joinToString(" · "), 13f, MUTED))
        card.setOnFocusChangeListener { v, has ->
            Card.grow(v, has, 1.06f)
            caption.animate().alpha(if (has) 1f else CAPTION_DIM).setDuration(180).start()
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            addView(card)
            addView(caption, LinearLayout.LayoutParams(dp(CARD_W), -2))
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(16) }
        }
    }

    /**
     * The Today widget: time on the TV today, idle time, then the apps it went to (music counted
     * by listening time, as Android's screen time misses it in the background).
     */
    private fun showToday() {
        val st = screenTime
        val slot = findViewById<FrameLayout>(R.id.today_slot)
        if (st == null) { slot.visibility = View.GONE; return }
        val listening = Listening.today(this)
        val screen = st.todayTop.toMap()
        val apps = (screen.keys + listening.keys).map { pkg ->
            val heard = listening[pkg] ?: 0L
            val seen = screen[pkg] ?: 0L
            if (heard - seen > 5 * 60_000) Triple(pkg, heard, true) else Triple(pkg, seen, false)
        }.filter { it.second >= 60_000 && packageManager.getLeanbackLaunchIntentForPackage(it.first) != null }
            .sortedByDescending { it.second }.take(2)
        val key = "${hours(st.todayMs)}|${hours(st.idleTodayMs)}|" + apps.joinToString { "${it.first}${hours(it.second)}${it.third}" }
        if (slot.tag == key) return
        slot.tag = key
        val hadFocus = slot.hasFocus()
        slot.removeAllViews()
        slot.visibility = View.VISIBLE
        val card = Card(this, 20f, R.drawable.hero_ring, 1.04f)
        card.inner.background = getDrawable(R.drawable.hero_bg)
        card.contentDescription = "Today: ${hours(st.todayMs)} on the TV"
        card.setOnClickListener { showScreenTimeSection() }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(8), dp(14), dp(6)) }
        box.addView(label("TODAY", 10f, GOLD).apply { letterSpacing = 0.14f; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) })
        box.addView(label(hours(st.todayMs), 21f, TEXT).apply { typeface = Typeface.create("sans-serif-light", Typeface.NORMAL); setPadding(0, dp(2), 0, 0) })
        box.addView(label(if (st.idleTodayMs >= 60_000) "on the TV · ${hours(st.idleTodayMs)} idle" else "on the TV", 11f, MUTED))
        val best = apps.firstOrNull()?.second ?: 1L
        apps.forEach { (pkg, ms, heard) ->
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(5), 0, 0) }
            row.addView(ImageView(this).apply {
                runCatching { setImageDrawable(packageManager.getApplicationIcon(pkg)) }
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, dp(5).toFloat())
                }
                clipToOutline = true
            }, LinearLayout.LayoutParams(dp(18), dp(18)))
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), 0, 0, 0) }
            val line = LinearLayout(this)
            line.addView(label(appLabel(pkg) + if (heard) " ♪" else "", 11f, TEXT), LinearLayout.LayoutParams(0, -2, 1f))
            line.addView(label(hours(ms), 11f, MUTED))
            col.addView(line)
            // A thin bar against the most used app, like a phone's screen-time widget.
            col.addView(View(this).apply { setBackgroundResource(R.drawable.progress_fill) },
                LinearLayout.LayoutParams((dp(110) * (ms.toFloat() / best)).toInt().coerceAtLeast(dp(4)), dp(3)).apply { topMargin = dp(3) })
            row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            box.addView(row)
        }
        card.addView(box, FrameLayout.LayoutParams(-1, -1))
        slot.addView(card, FrameLayout.LayoutParams(-1, -1))
        if (hadFocus) card.requestFocus()
    }

    /** OK on Today: down to the full screen-time row. */
    private fun showScreenTimeSection() {
        (timeRow.getChildAt(0) ?: return).requestFocus()
    }

    private fun appLabel(pkg: String) = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    // ---------------------------------------------------------------- apps

    private fun refreshApps() {
        val pm = packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER), 0)
            .filter { it.activityInfo.packageName !in HIDDEN }
            .sortedWith(compareBy<ResolveInfo>({
                FAVOURITES.indexOf(it.activityInfo.packageName).let { i -> if (i < 0) Int.MAX_VALUE else i }
            }, { it.loadLabel(pm).toString().lowercase(Locale.ROOT) }))
        val key = apps.joinToString(",") { it.activityInfo.packageName + "/" + it.activityInfo.name }
        // Screen time counts only these: the TV's real apps, not Candy, Google's home or Settings.
        appPackages = apps.map { it.activityInfo.packageName }.toSet()
        if (key == appsKey) return
        appsKey = key
        val hadFocus = appsRow.hasFocus()
        appsRow.removeAllViews()
        apps.forEachIndexed { i, ri -> appsRow.addView(appTile(ri, i)) }
        if (hadFocus) focusFirst()
    }

    private fun appTile(ri: ResolveInfo, index: Int): View {
        val pm = packageManager
        val info = ri.activityInfo
        val tile = tile(APP_W, APP_H, PALETTE[index % PALETTE.size])
        val banner = info.loadBanner(pm) ?: info.applicationInfo.loadBanner(pm)
        if (banner != null) {
            tile.addView(ImageView(this).apply {
                setImageDrawable(banner); scaleType = ImageView.ScaleType.FIT_XY
            }, FrameLayout.LayoutParams(-1, -1))
        } else {
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
            box.addView(ImageView(this).apply { setImageDrawable(ri.loadIcon(pm)) }, LinearLayout.LayoutParams(dp(44), dp(44)))
            box.addView(label(ri.loadLabel(pm).toString(), 13f, TEXT, bold = true).apply {
                gravity = Gravity.CENTER; setPadding(dp(8), dp(6), dp(8), 0)
            })
            tile.addView(box, FrameLayout.LayoutParams(-1, -1))
        }
        tile.contentDescription = ri.loadLabel(pm)
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
            .setComponent(ComponentName(info.packageName, info.name))
        tile.setOnClickListener { launch(intent) }
        return tile
    }

    // ---------------------------------------------------------------- screen time

    private fun refreshScreenTime() {
        val apps = appPackages
        thread {
            val st = ScreenTime.load(this, apps)
            handler.post { screenTime = st; showScreenTime(); showToday() }
        }
    }

    private fun showScreenTime() {
        val st = screenTime
        val hadFocus = timeRow.hasFocus()
        timeRow.removeAllViews()
        if (st != null) {
            timeRow.addView(summaryCard(st))
            val best = st.top.firstOrNull()?.second ?: 1L
            st.top.take(TOP_APPS).forEachIndexed { i, (pkg, ms) -> appTime(pkg, ms, ms.toFloat() / best, i)?.let(timeRow::addView) }
        }
        timeSection.visibility = if (timeRow.childCount > 0) View.VISIBLE else View.GONE
        timeSub.text = "Last 7 days, every app"
        if (hadFocus) timeRow.getChildAt(0)?.requestFocus()
    }

    /** First card: today and this week, all apps together. */
    private fun summaryCard(st: ScreenTime): View {
        val card = tile(SUMMARY_W, APP_H, 0)
        card.inner.background = getDrawable(R.drawable.summary_bg)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), 0, dp(18), 0)
        }
        box.addView(label("TODAY", 11f, TEXT, bold = true).apply { letterSpacing = 0.12f; alpha = 0.85f })
        box.addView(label(hours(st.todayMs), 28f, TEXT, bold = true))
        box.addView(label("${hours(st.weekMs)} this week", 13f, TEXT).apply { alpha = 0.9f })
        card.addView(box, FrameLayout.LayoutParams(-1, -1))
        card.isFocusable = true
        return card
    }

    /** A top app: its banner, rank and hours this week, with a bar against the most used one. */
    private fun appTime(pkg: String, ms: Long, share: Float, rank: Int): View? {
        val pm = packageManager
        val intent = pm.getLeanbackLaunchIntentForPackage(pkg) ?: return null
        val ai = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull() ?: return null
        val card = tile(APP_W, APP_H, PALETTE[rank % PALETTE.size])
        val banner = runCatching { pm.getActivityBanner(intent) }.getOrNull() ?: ai.loadBanner(pm)
        if (banner != null) {
            card.addView(ImageView(this).apply { setImageDrawable(banner); scaleType = ImageView.ScaleType.FIT_XY },
                FrameLayout.LayoutParams(-1, -1))
        } else {
            card.addView(ImageView(this).apply { setImageDrawable(ai.loadIcon(pm)) },
                FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER))
        }
        card.addView(View(this).apply { setBackgroundResource(R.drawable.scrim) },
            FrameLayout.LayoutParams(-1, dp(46), Gravity.BOTTOM))
        card.addView(label(hours(ms), 13f, TEXT, bold = true),
            FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
                leftMargin = dp(10); bottomMargin = dp(9)
            })
        card.addView(View(this).apply { setBackgroundColor(MINT) },
            FrameLayout.LayoutParams((dp(APP_W) * share.coerceIn(0.04f, 1f)).toInt(), dp(4), Gravity.BOTTOM))
        card.contentDescription = ai.loadLabel(pm)
        card.setOnClickListener { launch(intent) }
        return card
    }

    // ---------------------------------------------------------------- departures

    /** Next departures from the chosen stop (or the nearest station), every minute while on screen. */
    private val departures = object : Runnable {
        override fun run() {
            handler.removeCallbacks(this)
            handler.postDelayed(this, 60_000)
            // A slow network must not pile up requests.
            if (!depBusy.compareAndSet(false, true)) return
            val version = Place.version(this@HomeActivity)
            thread {
                try {
                    var stops = depStops
                    if (stops.isEmpty() || version != depVersion) {
                        val loc = Place.here(this@HomeActivity)
                        stops = if (loc != null) Departures.nearby(loc.latitude, loc.longitude, Departures.radius(this@HomeActivity)) else emptyList()
                    }
                    val stop = stops.firstOrNull { it.id == Departures.chosen(this@HomeActivity) } ?: stops.firstOrNull()
                    val deps = stop?.let { Departures.next(it.id, limit = 10) }
                    handler.post { depStops = stops; depVersion = version; showDepartures(stop, deps) }
                } finally { depBusy.set(false) }
            }
        }
    }

    private var depShown = ""

    /**
     * The Departures widget answers "do I need to leave now, and for which train?": one large
     * departure (your planned train, else the next you can make) with how long until you must
     * leave, then the next two in compact rows.
     */
    private fun showDepartures(stop: Departures.Stop?, deps: List<Departures.Dep>?) {
        if (stop == null || deps == null) { depSlot.visibility = View.GONE; depShown = ""; return }
        val plan = Plan.get(this)
        val key = "${stop.id}|${System.currentTimeMillis() / 60_000}|${plan?.toJson()}|" +
            deps.take(8).joinToString { "${it.line}${it.planned}${it.expected}${it.cancelled}" }
        if (key == depShown) return
        depShown = key
        val hadFocus = depSlot.hasFocus()
        depSlot.removeAllViews()
        depSlot.visibility = View.VISIBLE
        val card = Card(this, 20f, R.drawable.hero_ring, 1.03f)
        card.inner.background = getDrawable(R.drawable.hero_bg)
        card.contentDescription = "Departures from ${stop.name}"
        card.setOnClickListener { startActivity(Intent(this, DeparturesActivity::class.java)) }

        val walk = Plan.walkMin(stop.metres)
        val usable = deps.filter { DepartureRows.urgency(leaveAt(it, walk)) != DepartureRows.Urgency.MISSED }
        val planned = plan?.let { p -> usable.firstOrNull { p.matches(it) } }
        val hero = planned ?: usable.firstOrNull { !it.cancelled }
        val rest = usable.filter { it !== hero }.take(2)

        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(10), dp(14), dp(10)) }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(label((if (planned != null) "YOUR TRAIN · " else "DEPARTURES · ") + stop.name.uppercase(Locale.getDefault()), 9f, GOLD, bold = true).apply {
            letterSpacing = 0.1f
            if (planned != null) { setCompoundDrawablesRelative(icon(R.drawable.ic_bell, 10, GOLD), null, null, null); compoundDrawablePadding = dp(4) }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(label("$walk min walk", 9f, MUTED).apply {
            setCompoundDrawablesRelative(icon(R.drawable.ic_walk, 10, MUTED), null, null, null); compoundDrawablePadding = dp(3)
        })
        box.addView(head, LinearLayout.LayoutParams(-1, dp(14)))
        if (hero == null) {
            box.addView(label("No departures in the next 60 min", 13f, MUTED).apply { gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(-1, 0, 1f))
        } else {
            box.addView(depHero(hero, walk, planned != null), LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(4) })
            // Only the top train sits on a band; the others are plain rows under it.
            rest.forEachIndexed { i, d ->
                // A faint dotted line between the rows (its pixel comes out of the gap above).
                if (i > 0) box.addView(Dots(this), LinearLayout.LayoutParams(-1, dp(2)).apply { marginStart = dp(10); marginEnd = dp(10) })
                box.addView(depRow(d, walk), LinearLayout.LayoutParams(-1, dp(22)).apply { if (i == 0) topMargin = dp(2) })
            }
        }
        card.addView(box, FrameLayout.LayoutParams(-1, -1))
        depSlot.addView(card, FrameLayout.LayoutParams(-1, -1))
        if (hadFocus) card.requestFocus()
    }

    private fun leaveAt(d: Departures.Dep, walkMin: Int) = d.time.epochSecond - (walkMin + Plan.SPARE_MIN) * 60L
    private fun minutesTo(epochSec: Long) = Math.ceil((epochSec - System.currentTimeMillis() / 1000) / 60.0).toInt()

    private fun urgencyColor(u: DepartureRows.Urgency) = when (u) {
        DepartureRows.Urgency.RELAXED -> MINT_TEXT
        DepartureRows.Urgency.SOON -> LEMON_TEXT
        else -> ORANGE
    }

    private fun icon(res: Int, sizeDp: Int, tint: Int) = getDrawable(res)!!.mutate().apply { setTint(tint); setBounds(0, 0, dp(sizeDp), dp(sizeDp)) }

    /** S6 / S11 / 120 on the line's colour. */
    private fun lineBadge(d: Departures.Dep, wDp: Int, hDp: Int, sp: Float): View {
        val mode = DepartureRows.mode(d.product)
        return label(d.line, sp, if (mode == DepartureRows.Mode.BUS) TEXT else PLUM, bold = true).apply {
            gravity = Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(if (hDp > 16) 6 else 5).toFloat(); setColor(mode.color) }
            layoutParams = LinearLayout.LayoutParams(dp(wDp), dp(hDp)).apply { marginEnd = dp(6) }
        }
    }

    /** The departure time, and the delay small and raised in a fixed slot so times stay in a column. */
    private fun departsView(d: Departures.Dep, sp: Float, delaySp: Float, slotDp: Int): View {
        val box = LinearLayout(this).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        box.addView(label(DepartureRows.HHMM.format(d.planned), sp, TEXT, bold = sp > 14).apply { fontFeatureSettings = "tnum" })
        val delay = d.delayMin?.takeIf { it > 0 }
        box.addView(label(delay?.let { "+$it" } ?: "", delaySp, if ((delay ?: 0) >= 5) ORANGE else LEMON_TEXT, bold = true).apply {
            gravity = Gravity.START or Gravity.TOP; includeFontPadding = false; setPadding(dp(1), 0, 0, 0)
        }, LinearLayout.LayoutParams(dp(slotDp), (sp * 1.35f * resources.displayMetrics.scaledDensity).toInt()))
        return box
    }

    /** The one to act on: "Leave in 4 min" (or GO NOW), line and destination, leave-by time, departure and platform. */
    private fun depHero(d: Departures.Dep, walkMin: Int, planned: Boolean): View {
        val leave = leaveAt(d, walkMin)
        val urgency = DepartureRows.urgency(leave)
        val color = urgencyColor(urgency)
        val goNow = urgency == DepartureRows.Urgency.GO_NOW
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(10), 0)
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(if (goNow) 0x26FF9F5A else 0x14FFFFFF)
            }
        }
        // Your planned train: a thin gold bar on the left.
        if (planned) row.addView(View(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(2).toFloat(); setColor(GOLD) }
        }, LinearLayout.LayoutParams(dp(3), dp(28)).apply { marginEnd = dp(7); marginStart = -dp(4) })
        // A: how long until you must leave.
        val a: View = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(if (goNow) "Leave" else "Leave in", 10f, MUTED).apply { includeFontPadding = false })
            if (goNow) { addView(label("now", 20f, ORANGE, bold = true).apply { includeFontPadding = false }); return@apply }
            val n = minutesTo(leave)
            addView(TextView(this@HomeActivity).apply {
                includeFontPadding = false
                fontFeatureSettings = "tnum"
                setTextColor(color)
                text = android.text.SpannableStringBuilder().apply {
                    append("$n"); setSpan(android.text.style.StyleSpan(Typeface.BOLD), 0, length, 0)
                    setSpan(android.text.style.AbsoluteSizeSpan(20, true), 0, length, 0)
                    val st = length; append(" min"); setSpan(android.text.style.AbsoluteSizeSpan(12, true), st, length, 0)
                }
            })
        }
        row.addView(FrameLayout(this).apply { addView(a) }, LinearLayout.LayoutParams(dp(76), -2).apply { marginEnd = dp(8) })
        // B: line and destination, and the clock time to leave by.
        val b = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(lineBadge(d, 30, 18, 11f))
        top.addView(label(DepartureRows.place(d.destination), 15f, TEXT).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) },
            LinearLayout.LayoutParams(0, -2, 1f))
        b.addView(top)
        b.addView(TextView(this).apply {
            textSize = 10f; setTextColor(MUTED); isSingleLine = true
            text = android.text.SpannableStringBuilder("Leave by ").apply {
                val st = length; append(DepartureRows.HHMM.format(java.time.Instant.ofEpochSecond(leave)))
                setSpan(android.text.style.ForegroundColorSpan(color), st, length, 0)
                if (d.platform.isNotEmpty()) append("  ·  Platform ${d.platform}")
            }
        })
        row.addView(b, LinearLayout.LayoutParams(0, -2, 1f))
        // C: departure time and platform.
        row.addView(departsView(d, 18f, 9f, 18), LinearLayout.LayoutParams(dp(76), -2).apply { marginStart = dp(8) })
        return row
    }

    /** A compact row: "9 min   [S11] Neuss   13:52⁺⁹" (cancelled: dimmed and struck through). */
    private fun depRow(d: Departures.Dep, walkMin: Int): View {
        val leave = leaveAt(d, walkMin)
        val urgency = DepartureRows.urgency(leave)
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), 0, dp(10), 0) }
        val n = minutesTo(leave)
        row.addView(label(when {
            d.cancelled -> "—"
            urgency == DepartureRows.Urgency.GO_NOW || n <= 0 -> "now"
            else -> "$n min"
        }, 13f, if (d.cancelled) MUTED else urgencyColor(urgency), bold = true).apply { fontFeatureSettings = "tnum" },
            LinearLayout.LayoutParams(dp(76), -2).apply { marginEnd = dp(8) })
        row.addView(lineBadge(d, 28, 16, 10f))
        row.addView(label(DepartureRows.place(d.destination), 13f, TEXT).apply {
            if (d.cancelled) paintFlags = paintFlags or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG
        }, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(if (d.cancelled) label("cancelled", 11f, PINK_TEXT).apply { gravity = Gravity.END }
            else departsView(d, 13f, 8f, 18), LinearLayout.LayoutParams(dp(76), -2).apply { marginStart = dp(8) })
        if (d.cancelled) row.alpha = 0.45f
        return row
    }

    // ---------------------------------------------------------------- home network

    /** Speed every 30 s while Candy is on screen; the device count every few minutes (it's ~100 calls). */
    /** Smart-home device states every 2 min while on screen (several network probes). */
    private val smartHome = object : Runnable {
        override fun run() {
            handler.removeCallbacks(this)
            handler.postDelayed(this, 120_000)
            if (!smartBusy.compareAndSet(false, true)) return
            thread {
                try {
                    val states = SmartHome.scan(this@HomeActivity)
                    handler.post { showSmart(states) }
                } finally { smartBusy.set(false) }
            }
        }
    }

    private fun showSmart(states: List<SmartHome.Status>) {
        if (states.isEmpty()) { smartSection.visibility = View.GONE; return }
        smartSection.visibility = View.VISIBLE
        smartSummary.removeAllViews()
        // One chip per room: the room, and how many of its devices are on.
        states.groupBy { it.thing.room }.entries.take(4).forEach { (room, items) ->
            val on = items.count { it.state == SmartHome.State.ON || it.state == SmartHome.State.PLAYING }
            val chip = label("$room  $on/${items.size} on", 15f, if (on > 0) MINT_TEXT else MUTED, bold = true).apply {
                setBackgroundResource(R.drawable.pill)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(8), dp(18), dp(8))
            }
            smartSummary.addView(chip, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(12) })
        }
    }

    private val network = object : Runnable {
        override fun run() {
            handler.removeCallbacks(this)
            handler.postDelayed(this, 30_000)
            if (!netBusy.compareAndSet(false, true)) return
            val countDevices = System.currentTimeMillis() - devicesAt > DEVICES_REFRESH_MS
            // Counted from the start: a failed scan waits its turn instead of running again in 30 s.
            if (countDevices) devicesAt = System.currentTimeMillis()
            thread {
                try {
                    val t = HomeNetwork.traffic()
                    if (t != null) NetLog.record(this@HomeActivity, t)
                    val d = if (t != null && countDevices) HomeNetwork.devices() else null
                    handler.post {
                        traffic = t
                        if (d != null) devices = d
                        showNetwork()
                    }
                } finally { netBusy.set(false) }
            }
        }
    }

    private fun showNetwork() {
        val t = traffic
        // Router not reachable (another network, or the VPN blocks the home network): no section.
        netSection.visibility = if (t == null) View.GONE else View.VISIBLE
        if (t == null) return
        val cards = mutableListOf<NetCard>()
        devices?.let { list ->
            cards += NetCard(R.drawable.ic_wifi, MINT_TEXT, "${list.size} connected", "right now · ${list.count { it.wifi }} on Wi-Fi")
        }
        cards += NetCard(R.drawable.ic_activity, SKY_TEXT, Fmt.mbit(t.downBytesPerSec), "downloading now · ${Fmt.mbit(t.upBytesPerSec)} up")
        NetLog.today(this)?.let { today ->
            val since = NetLog.startedToday(this)?.let { " since " + DateFormat.format("HH:mm", it) } ?: " today"
            cards += NetCard(R.drawable.ic_download, LEMON_TEXT, Fmt.gb(today.down + today.up), "data used$since")
        }
        // Same cards as before: change only the numbers. Rebuilding views every 30 s caused hitches mid-scroll.
        if (netRow.childCount == cards.size && cards.indices.all { netRow.getChildAt(it).tag == cards[it].icon }) {
            cards.forEachIndexed { i, card ->
                val texts = netRow.getChildAt(i).getTag(R.id.texts) as? Pair<*, *> ?: return@forEachIndexed
                (texts.first as TextView).let { if (it.text != card.value) it.text = card.value }
                (texts.second as TextView).let { if (it.text != card.what) it.text = card.what }
            }
            return
        }
        val hadFocus = netRow.hasFocus()
        val focusedIndex = (0 until netRow.childCount).firstOrNull { netRow.getChildAt(it).hasFocus() } ?: 0
        netRow.removeAllViews()
        cards.forEach { netRow.addView(infoCard(it.icon, it.tint, it.value, it.what).apply { tag = it.icon }) }
        for (i in 0 until netRow.childCount) {
            // Same task, on top of Candy: Home then closes it, and it never ends up hidden in a task of its own.
            netRow.getChildAt(i).setOnClickListener { startActivity(Intent(this, NetworkActivity::class.java)) }
        }
        netSub.text = "Live from your FRITZ!Box · press a card for history and devices"
        if (hadFocus) netRow.getChildAt(focusedIndex.coerceAtMost(netRow.childCount - 1))?.requestFocus()
    }

    private data class NetCard(val icon: Int, val tint: Int, val value: String, val what: String)

    /** A glass card with a line icon, a big value and a small label (kept on the card for updates). */
    private fun infoCard(icon: Int, tint: Int, value: String, what: String): View {
        val card = tile(SUMMARY_W, APP_H, GLASS)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), 0, dp(14), 0)
        }
        box.addView(ImageView(this).apply {
            setImageResource(icon); imageTintList = ColorStateList.valueOf(tint)
        }, LinearLayout.LayoutParams(dp(22), dp(22)))
        val valueView = label(value, 22f, TEXT, bold = true).apply { setPadding(0, dp(6), 0, 0) }
        val whatView = label(what, 13f, MUTED)
        box.addView(valueView)
        box.addView(whatView)
        card.addView(box, FrameLayout.LayoutParams(-1, -1))
        card.setTag(R.id.texts, valueView to whatView)
        return card
    }

    // ---------------------------------------------------------------- now playing

    private val sessionsChanged = android.media.session.MediaSessionManager.OnActiveSessionsChangedListener {
        followMedia(NowPlaying.pick(this))
    }

    private val mediaCallback = object : android.media.session.MediaController.Callback() {
        override fun onPlaybackStateChanged(state: android.media.session.PlaybackState?) = showNow()
        override fun onMetadataChanged(metadata: android.media.MediaMetadata?) = showNow()
        override fun onSessionDestroyed() = followMedia(NowPlaying.pick(this@HomeActivity))
    }

    /** Switches the card to another app's session (or none). */
    private fun followMedia(m: android.media.session.MediaController?) {
        if (m?.sessionToken != media?.sessionToken) {
            media?.unregisterCallback(mediaCallback)
            media = m
            m?.registerCallback(mediaCallback, handler)
        }
        showNow()
    }

    private fun showNow() {
        val m = media?.takeIf { NowPlaying.title(it).isNotEmpty() }
        val show = m != null
        if (show != (now.visibility == View.VISIBLE)) {
            val hadFocus = now.hasFocus()
            now.visibility = if (show) View.VISIBLE else View.GONE
            if (hadFocus || currentFocus == null) focusFirst()
        }
        handler.removeCallbacks(nowTick)
        if (m == null) return
        val playing = NowPlaying.isPlaying(m)
        val app = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(m.packageName, 0)).toString() }
            .getOrDefault("")
        setIfChanged(R.id.now_kicker, (if (app.isNotEmpty()) app.uppercase(Locale.getDefault()) + "\n" else "") +
            (if (playing) "PLAYING" else "PAUSED"))
        setIfChanged(R.id.now_title, NowPlaying.title(m))
        setIfChanged(R.id.now_artist, NowPlaying.artist(m))
        nowPlay.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        val art = findViewById<ImageView>(R.id.now_art)
        val bmp = NowPlaying.art(m)
        val key = bmp?.let { "bmp:${it.generationId}:${NowPlaying.title(m)}" } ?: NowPlaying.artUri(m) ?: ""
        if (key != mediaArt) {
            mediaArt = key
            art.tag = null
            art.setImageDrawable(null)
            when {
                bmp != null -> { art.setImageBitmap(bmp); tintNow(bmp) }
                key.isNotEmpty() -> Images.load(key, art, maxW = 200)
                else -> runCatching { art.setImageDrawable(packageManager.getApplicationIcon(m.packageName)) }
            }
        }
        nowTick.run()
    }

    /** The card takes on the cover's colour, darkened so white text stays readable. */
    private fun tintNow(bmp: android.graphics.Bitmap) {
        val avg = runCatching { android.graphics.Bitmap.createScaledBitmap(bmp, 1, 1, true).getPixel(0, 0) }.getOrNull() ?: return
        fun mix(c: Int, base: Int, t: Float) = (c * t + base * (1 - t)).toInt()
        val r = android.graphics.Color.red(avg); val g = android.graphics.Color.green(avg); val b = android.graphics.Color.blue(avg)
        val start = android.graphics.Color.rgb(mix(r, 0x3B, 0.45f), mix(g, 0x14, 0.45f), mix(b, 0x66, 0.45f))
        val end = android.graphics.Color.rgb(mix(r, 0x24, 0.2f), mix(g, 0x10, 0.2f), mix(b, 0x40, 0.2f))
        now.background = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TL_BR, intArrayOf(start, end),
        ).apply { cornerRadius = dp(20).toFloat() }
    }

    /** The progress bar and times, every second while a song plays and Candy is on screen. */
    private val nowTick = object : Runnable {
        override fun run() {
            handler.removeCallbacks(this)
            val m = media ?: return
            val len = NowPlaying.durationMs(m)
            val pos = NowPlaying.positionMs(m).coerceIn(0, if (len > 0) len else Long.MAX_VALUE)
            findViewById<View>(R.id.now_fill).apply { pivotX = 0f; scaleX = if (len > 0) pos.toFloat() / len else 0f }
            setIfChanged(R.id.now_pos, if (len > 0) mmss(pos) else "")
            setIfChanged(R.id.now_len, if (len > 0) mmss(len) else "")
            if (resumed && NowPlaying.isPlaying(m)) handler.postDelayed(this, 1000)
        }
    }

    /** Unchanged text isn't set again: each set can re-measure the whole page. */
    private fun setIfChanged(id: Int, text: CharSequence) {
        val v = findViewById<TextView>(id)
        if (v.text.toString() != text.toString()) v.text = text
    }

    private fun mmss(ms: Long) = String.format(Locale.ROOT, "%d:%02d", ms / 60_000, ms / 1000 % 60)

    // ---------------------------------------------------------------- timers (top-bar buttons)

    /** A round icon; while running, a pill with the time left in its colour. */
    private fun showTimers() {
        if (!::timerBtn.isInitialized) return
        listOf(timerBtn to Timers.TIMER, sleepBtn to Timers.SLEEP).forEach { (btn, kind) ->
            val left = Timers.endsAt(this, kind)?.let { ((it - System.currentTimeMillis() + 59_999) / 60_000).toInt() }
            val emoji = Timers.REASONS.firstOrNull { it.name == Timers.label(this, kind) }?.emoji
            val text = left?.let { (emoji?.let { e -> "$e " } ?: "") + if (it < 60) "$it min" else "${it / 60} h ${it % 60}" } ?: ""
            if (btn.text.toString() == text) return@forEach
            btn.text = text
            btn.compoundDrawablePadding = if (text.isEmpty()) 0 else dp(8)
            btn.setPaddingRelative(dp(12), 0, dp(if (text.isEmpty()) 12 else 16), 0)
            val tint = if (text.isEmpty()) TEXT else if (kind == Timers.SLEEP) LILAC_TEXT else LEMON_TEXT
            val colors = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(PLUM, tint))
            btn.setTextColor(colors)
            btn.compoundDrawableTintList = colors
        }
    }

    private fun timerPressed(kind: Int) {
        if (Timers.endsAt(this, kind) != null) { runningTimer(kind); return }
        if (kind == Timers.TIMER) pickReason()
        else pickMinutes("Sleep timer: pause and turn the TV off in", listOf(15, 30, 45, 60, 90, 120)) { Timers.start(this, kind, it); showTimers() }
    }

    /** What the timer is for: a usual reason (its time comes first in the next list), your own, or none. */
    private fun pickReason() {
        val reasons = Timers.REASONS
        val items = reasons.map { "${it.emoji}   ${it.name}   ·   ${it.minutes} min" } + listOf("✏️   Other…", "⏱   Just a timer")
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Timer for…")
            .setItems(items.toTypedArray()) { _, i ->
                when {
                    i < reasons.size -> reasons[i].let { r -> pickTimerMinutes("${r.emoji} ${r.name}", r.name, r.minutes) }
                    i == reasons.size -> askText("What's the timer for?", "e.g. Oven, Call mum", android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES) { t ->
                        val label = t.trim().take(24)
                        pickTimerMinutes(label.ifEmpty { "Timer" }, label, null)
                    }
                    else -> pickTimerMinutes("Timer", "", null)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** How long: the reason's usual time first, the common ones, or any number of minutes. */
    private fun pickTimerMinutes(title: String, label: String, usual: Int?) {
        val options = (listOfNotNull(usual) + listOf(5, 10, 15, 20, 30, 45, 60)).distinct()
        val names = options.mapIndexed { i, m -> minutesText(m) + if (i == 0 && usual != null) "  (usual)" else "" } + "Custom…"
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(title)
            .setItems(names.toTypedArray()) { _, i ->
                if (i < options.size) { Timers.start(this, Timers.TIMER, options[i], label); showTimers() }
                else askText("$title: how many minutes?", "Minutes, 1 to 600", android.text.InputType.TYPE_CLASS_NUMBER) { t ->
                    val m = t.trim().toIntOrNull()?.takeIf { it in 1..600 }
                    if (m == null) android.widget.Toast.makeText(this, "Type a number from 1 to 600", android.widget.Toast.LENGTH_SHORT).show()
                    else { Timers.start(this, Timers.TIMER, m, label); showTimers() }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun minutesText(m: Int) = if (m < 60 || m % 60 != 0) "$m minutes" else if (m == 60) "1 hour" else "${m / 60} hours"

    /** A one-line text box with the TV keyboard (numbers only for [inputType] number). */
    private fun askText(title: String, hint: String, inputType: Int, done: (String) -> Unit) {
        val field = android.widget.EditText(this).apply {
            this.inputType = inputType; this.hint = hint; isSingleLine = true
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        }
        val box = FrameLayout(this).apply { setPadding(dp(24), dp(8), dp(24), 0); addView(field) }
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(title).setView(box)
            .setPositiveButton("Start") { _, _ -> done(field.text.toString()) }
            .setNegativeButton("Cancel", null)
            .create()
        field.setOnEditorActionListener { _, _, _ -> dialog.dismiss(); done(field.text.toString()); true }
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        dialog.show()
        field.requestFocus()
    }

    private fun pickMinutes(title: String, options: List<Int>, start: (Int) -> Unit) {
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(title)
            .setItems(options.map { minutesText(it) }.toTypedArray()) { _, i -> start(options[i]) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun runningTimer(kind: Int) {
        val more = if (kind == Timers.SLEEP) 15 else 5
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle((if (kind == Timers.SLEEP) "Sleep timer" else Timers.title(this, kind).ifEmpty { "Timer" }) + ": " + Timers.left(this, kind))
            .setItems(arrayOf("$more more minutes", "Stop the timer")) { _, i ->
                if (i == 0) Timers.extend(this, kind, more) else Timers.cancel(this, kind)
                showTimers()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    // ---------------------------------------------------------------- smooth focus

    /**
     * Keeps the focused card in view by gliding, never jumping: the row slides so the card has
     * room on both sides, and the page brings its section up near the top.
     */
    private fun follow(focused: View) {
        var v: View = focused
        var row: Row? = null
        var section: View? = null
        while (true) {
            val p = v.parent as? View ?: break
            if (p is Row && row == null) row = p
            if (p.id == R.id.page) { section = v; break }
            v = p
        }
        if (row != null) {
            val card = generateSequence(focused) { it.parent as? View }.first { it.parent == row.getChildAt(0) }
            val pad = dp(56)
            val inner = row.getChildAt(0)
            val max = (inner.width - row.width).coerceAtLeast(0)
            val target = when {
                card.right + pad > row.scrollX + row.width -> card.right + pad - row.width
                card.left - pad < row.scrollX -> card.left - pad
                else -> row.scrollX
            }.coerceIn(0, max)
            glide(row, target, 0)
        }
        if (section != null) {
            val page = shelf.getChildAt(0)
            val max = (page.height - shelf.height).coerceAtLeast(0)
            // Top bar and the first section: show from the top. Lower sections: lift them up.
            val first = (page as ViewGroup).indexOfChild(section) <= 1
            glide(shelf, 0, if (first) 0 else (section.top - dp(10)).coerceIn(0, max))
        }
    }


    // ---------------------------------------------------------------- together

    /**
     * Together: a wide card counting up from the wedding day (years, months and days, then the
     * days, hours and minutes so far), the next anniversary, and a card that starts the
     * screensaver. Hidden until the date is set on the TV (see Married.kt). Redrawn each minute.
     */
    private fun showMarried() {
        val section = findViewById<View>(R.id.married_section)
        val row = findViewById<LinearLayout>(R.id.married_row)
        val day = Married.date(this)
        if (day == null) { section.visibility = View.GONE; row.removeAllViews(); row.tag = null; return }
        val s = Married.since(day)
        val key = "$day|${s.totalMinutes}"
        if (row.tag == key) return
        row.tag = key
        section.visibility = View.VISIBLE
        val focused = (0 until row.childCount).indexOfFirst { row.getChildAt(it).hasFocus() }
        row.removeAllViews()

        val card = Card(this, 20f, R.drawable.hero_ring, 1.03f).apply {
            layoutParams = LinearLayout.LayoutParams(dp(MARRIED_W), dp(MARRIED_H)).apply { marginEnd = dp(16) }
            inner.background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF5A1430.toInt(), 0xFF3A0E2A.toInt(), 0xFF1C0B1E.toInt()))
            contentDescription = "Married ${s.years} years ${s.months} months ${s.days} days. OK starts the screensaver."
            setOnClickListener { startScreensaver() }
        }
        // A soft golden glow behind the couple.
        card.addView(View(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                gradientType = android.graphics.drawable.GradientDrawable.RADIAL_GRADIENT
                gradientRadius = dp(90).toFloat()
                colors = intArrayOf(0x55F2C14E, 0x00F2C14E)
            }
        }, FrameLayout.LayoutParams(dp(180), dp(180)).apply { leftMargin = -dp(14); topMargin = -dp(14) })
        card.addView(ImageView(this).apply {
            val own = Married.picture(this@HomeActivity, dp(136))
            if (own != null) setImageBitmap(own) else setImageResource(R.drawable.couple)
        }, FrameLayout.LayoutParams(dp(128), dp(136)).apply { leftMargin = dp(12); topMargin = dp(8) })

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL }
        val dateText = day.format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH))
        col.addView(label("MARRIED  ·  ${dateText.uppercase(Locale.ROOT)}", 10f, GOLD).apply {
            letterSpacing = 0.16f; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        // 3 years 3 months 27 days: numbers big and white, units small and muted.
        col.addView(label("", 13f, MUTED).apply {
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            text = android.text.SpannableStringBuilder().apply {
                fun part(n: Int, one: String, many: String) {
                    if (isNotEmpty()) append("  ")
                    val st = length
                    append(n.toString())
                    setSpan(android.text.style.AbsoluteSizeSpan(30, true), st, length, 0)
                    setSpan(android.text.style.ForegroundColorSpan(TEXT), st, length, 0)
                    append(" " + if (n == 1) one else many)
                }
                if (s.years > 0) part(s.years, "year", "years")
                if (s.years > 0 || s.months > 0) part(s.months, "month", "months")
                part(s.days, "day", "days")
            }
            setPadding(0, dp(2), 0, 0)
        })
        val nf = java.text.NumberFormat.getIntegerInstance(Locale.ENGLISH)
        col.addView(label("${nf.format(s.totalDays)} days  ·  ${nf.format(s.totalHours)} hours  ·  ${nf.format(s.totalMinutes)} minutes", 12f, TEXT).apply {
            alpha = 0.85f; setPadding(0, dp(2), 0, 0)
        })
        col.addView(label(when (s.anniversaryIn) {
            0 -> "Happy ${Married.ordinal(s.anniversary)} anniversary! 💐"
            1 -> "${Married.ordinal(s.anniversary)} anniversary tomorrow"
            else -> "${Married.ordinal(s.anniversary)} anniversary in ${s.anniversaryIn} days"
        }, 12f, if (s.anniversaryIn <= 7) PINK_SOFT else MUTED).apply { setPadding(0, dp(6), 0, 0) })
        card.addView(col, FrameLayout.LayoutParams(-1, -1).apply { leftMargin = dp(156); rightMargin = dp(16) })
        row.addView(card)

        // The screensaver, right now (the card above does the same on OK).
        val saver = Card(this, 20f, R.drawable.hero_ring, 1.05f).apply {
            layoutParams = LinearLayout.LayoutParams(dp(MARRIED_H), dp(MARRIED_H)).apply { marginEnd = dp(16) }
            inner.background = getDrawable(R.drawable.hero_bg)
            contentDescription = "Start the screensaver"
            setOnClickListener { startScreensaver() }
        }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        box.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_moon); imageTintList = ColorStateList.valueOf(GOLD)
        }, LinearLayout.LayoutParams(dp(36), dp(36)))
        box.addView(label("Screensaver", 14f, TEXT).apply { gravity = Gravity.CENTER; setPadding(0, dp(10), 0, 0) })
        box.addView(label("Start now", 11f, MUTED).apply { gravity = Gravity.CENTER })
        saver.addView(box, FrameLayout.LayoutParams(-1, -1))
        row.addView(saver)
        if (focused >= 0) row.getChildAt(focused)?.requestFocus()
    }

    /** Candy's screensaver now: Android's own "start now" (as in the screensaver settings), else those settings. */
    private fun startScreensaver() {
        val now = Intent(Intent.ACTION_MAIN).setClassName("com.android.systemui", "com.android.systemui.Somnambulator")
        if (!launch(now, quiet = true)) launch(Intent(android.provider.Settings.ACTION_DREAM_SETTINGS))
    }

    // ---------------------------------------------------------------- shared bits

    /** A rounded, focusable card (see Card.kt): the ring and grow-on-focus never redraw its content. */
    private fun tile(wDp: Int, hDp: Int, color: Int) = Card(this, 12f).apply {
        layoutParams = LinearLayout.LayoutParams(dp(wDp), dp(hDp)).apply { marginEnd = dp(16) }
        inner.background = ColorDrawable(color)
    }

    private fun label(text: String, sp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        this.text = text
        textSize = sp
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun focusFirst() {
        if (hero.visibility == View.VISIBLE) { hero.requestFocus(); return }
        if (now.visibility == View.VISIBLE) { nowPlay.requestFocus(); return }
        val first = (if (continueRow.childCount > 0) continueRow else appsRow).getChildAt(0)
        first?.requestFocus()
    }

    private fun launch(intent: Intent, quiet: Boolean = false): Boolean = try {
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: Exception) {
        if (!quiet) android.widget.Toast.makeText(this, "Couldn't open that", android.widget.Toast.LENGTH_SHORT).show()
        false
    }

    private fun isDefaultHome(): Boolean {
        val home = packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
            PackageManager.MATCH_DEFAULT_ONLY)
        return home?.activityInfo?.packageName == packageName
    }

    private fun hours(ms: Long): String {
        val m = Math.round(ms / 60_000.0)
        if (m < 60) return "$m min"
        val h = ms / 3_600_000.0
        return (if (h < 10) String.format(Locale.ROOT, "%.1f", h) else Math.round(h).toString()) + " h"
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val BROWSER_PACKAGE = "com.home.tvbrowser"
        private val STATS_URI: Uri = Uri.parse("content://com.home.tvbrowser.stats")
        /** The country the VPN is for (ISO code): the chip turns yellow anywhere else. */
        private const val VPN_COUNTRY = "IN"
        /** The VPN app the chip opens; its "connect to recent location" shortcut reconnects. */
        private const val VPN_PACKAGE = "com.expressvpn.vpn"
        private const val COUNTRY_REFRESH_MS = 10 * 60 * 1000L
        private const val VPN_ACTION_RECENT = "com.expressvpn.vpn.home.action_quick_recent_location"

        /** Shown first, in this order; the rest follow alphabetically. */
        private val FAVOURITES = listOf(
            BROWSER_PACKAGE, "com.netflix.ninja", "com.google.android.youtube.tv",
            "com.amazon.amazonvideo.livingroom", "com.spotify.tv.android", VPN_PACKAGE,
        )
        /** Candy itself, Google's home screen and Settings (there's a Settings button). */
        private val HIDDEN = setOf(
            "com.home.candy", "com.google.android.apps.tv.launcherx", "com.android.tv.settings",
        )

        private const val CARD_W = 248
        private const val CARD_H = 140
        private const val CAPTION_DIM = 0.6f
        private const val APP_W = 176
        private const val APP_H = 99
        private const val SUMMARY_W = 230
        private const val TOP_APPS = 5
        private const val MINT = 0xFF5CF2C8.toInt()

        private const val TEXT = 0xFFFFF6FB.toInt()
        private const val MUTED = 0xFFCDB8E6.toInt()
        private const val PLUM = 0xFF1C0A33.toInt()
        private const val MINT_TEXT = 0xFF5CF2C8.toInt()
        private const val PINK_TEXT = 0xFFFF7DBA.toInt()
        private const val LEMON_TEXT = 0xFFFFE45C.toInt()
        private const val SKY_TEXT = 0xFF5CC8FF.toInt()
        private const val LILAC_TEXT = 0xFFB79CFF.toInt()
        private const val GOLD = 0xFFF2C879.toInt()
        private const val PINK_SOFT = 0xFFFF9CCB.toInt()
        private const val MARRIED_W = 560
        private const val MARRIED_H = 152
        private const val ORANGE = 0xFFFF9F5A.toInt()
        /** Opaque surface (see-through glass cost blending on large areas). */
        private const val GLASS = 0xFF2A1745.toInt()
        private const val DEVICES_REFRESH_MS = 3 * 60 * 1000L
        /** Tile colours behind posters while they load, and behind apps without a banner. */
        private val PALETTE = intArrayOf(
            0xFFFF5CA8.toInt(), 0xFF9B5CFF.toInt(), 0xFF5CC8FF.toInt(), 0xFF39C9A0.toInt(), 0xFFFF9F5A.toInt(),
        )
    }
}
