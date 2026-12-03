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
    private lateinit var depSection: View
    private lateinit var depTitle: TextView
    private lateinit var depRows: LinearLayout
    @Volatile private var depStops: List<Departures.Stop> = emptyList()
    private val depBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    private val netBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    /** Place.version when the stops were found: a new home or walk distance means finding them again. */
    private var depVersion = -1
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
        hero.clipToOutline = true
        hero.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        hero.setOnFocusChangeListener { v, has ->
            val sc = if (has) 1.025f else 1f
            v.animate().scaleX(sc).scaleY(sc).setInterpolator(LIFT).setDuration(240).start()
        }
        continueSection = findViewById(R.id.continue_section)
        continueRow = findViewById(R.id.continue_row)
        appsRow = findViewById(R.id.apps_row)
        timeSection = findViewById(R.id.time_section)
        timeSub = findViewById(R.id.time_sub)
        timeRow = findViewById(R.id.time_row)
        depSection = findViewById(R.id.dep_section)
        depTitle = findViewById(R.id.dep_title)
        depRows = findViewById(R.id.dep_rows)
        findViewById<View>(R.id.dep_panel).apply {
            setOnClickListener { startActivity(Intent(this@HomeActivity, DeparturesActivity::class.java)) }
            setOnFocusChangeListener { v, has ->
                val sc = if (has) 1.02f else 1f
                v.animate().scaleX(sc).scaleY(sc).setInterpolator(LIFT).setDuration(200).start()
            }
        }
        netSection = findViewById(R.id.net_section)
        netSub = findViewById(R.id.net_sub)
        netRow = findViewById(R.id.net_row)
        shelf.viewTreeObserver.addOnGlobalFocusChangeListener { _, now -> if (now != null) follow(now) }

        vpnChip.setOnClickListener { openVpn(reconnect = !vpnOn) }
        findViewById<View>(R.id.settings).setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        vpnChip.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_shield, 0, 0, 0)
        weatherChip.setOnClickListener { chooseHome() }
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
    }

    override fun onStop() {
        runCatching { connectivity.unregisterNetworkCallback(vpnCallback) }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        CandyService.ownScreen(true)
        tick.run()
        refreshVpn()
        refreshApps()
        refreshContinue()
        refreshScreenTime()
        network.run()
        departures.run()
        // Android drops reminders when the TV restarts: put back any for a planned train.
        Plan.get(this)?.let { Plan.schedule(this, it) }
        Bedtime.schedule(this)
        DepartureRows.town = Place.town(this)
        if (Place.version(this) != weatherVersion) { weatherVersion = Place.version(this); weather.invalidate() }
        if (weather.isStale) thread { weather.fetch(); handler.post { showWeather() } }
        if (currentFocus == null) focusFirst()
    }

    override fun onPause() {
        CandyService.ownScreen(false)
        handler.removeCallbacks(tick)
        handler.removeCallbacks(network)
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
            greeting.text = DateFormat.format("EEEE, d MMMM", now)
            // India time for family, as a quiet second line: "India" muted, the time in white.
            val india = java.time.ZonedDateTime.now(java.time.ZoneId.of("Asia/Kolkata"))
            date.text = android.text.SpannableStringBuilder("India   ").apply {
                val start = length
                append(String.format(Locale.ROOT, "%02d:%02d", india.hour, india.minute))
                setSpan(android.text.style.ForegroundColorSpan(TEXT), start, length, 0)
            }
            handler.postDelayed(this, 60_000L - now.get(Calendar.SECOND) * 1000L)
        }
    }

    private fun showWeather() {
        val text = weather.text
        weatherChip.visibility = if (text == null) View.GONE else View.VISIBLE
        weatherChip.text = text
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

    private fun renderVpn() {
        vpnChip.text = when {
            // Just on/off: the colour says whether it's in the expected country.
            !vpnOn -> "VPN off · Reconnect"
            else -> "VPN on"
        }
        // Mint in the expected country, lemon anywhere else, pink when off.
        // Dark text on the white focused chip.
        val color = when {
            !vpnOn -> PINK_TEXT
            vpnCountry.isNotEmpty() && !vpnInPlace -> LEMON_TEXT
            else -> MINT_TEXT
        }
        val colors = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(PLUM, color))
        vpnChip.setTextColor(colors)
        vpnChip.compoundDrawableTintList = colors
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
            showPills()
        }
    }

    private fun showContinue(items: List<Resume>) {
        val key = items.joinToString("|") { "${it.pkg}/${it.title}/${it.episode}/${it.at}/${it.progress}" }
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
        findViewById<TextView>(R.id.hero_sub).text = listOf(r.episode, r.meta).filter { it.isNotEmpty() }.joinToString("  ·  ")
        val img = findViewById<ImageView>(R.id.hero_img)
        img.setImageDrawable(null)
        if (r.picture.isNotEmpty()) Images.load(r.picture, img)
        val bar = findViewById<View>(R.id.hero_progress)
        bar.visibility = if (r.progress >= 0) View.VISIBLE else View.GONE
        findViewById<View>(R.id.hero_progress_fill).layoutParams.width = (dp(150) * r.progress.coerceAtLeast(0f)).toInt()
        hero.setOnClickListener { launch(r.intent) }
    }

    private fun continueCard(r: Resume, index: Int): View {
        val card = tile(CARD_W, CARD_H, GLASS)
        // Without a picture (or if it won't load): the app's icon on glass.
        val appIcon = {
            runCatching { packageManager.getApplicationIcon(r.pkg) }.getOrNull()?.let { icon ->
                card.addView(ImageView(this).apply { setImageDrawable(icon); alpha = 0.9f },
                    0, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply { topMargin = dp(18) })
            }
            Unit
        }
        if (r.picture.isNotEmpty()) {
            val img = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            card.addView(img, FrameLayout.LayoutParams(-1, -1))
            Images.load(r.picture, img) { card.removeView(img); appIcon() }
        } else appIcon()
        card.addView(View(this).apply { setBackgroundResource(R.drawable.scrim) },
            FrameLayout.LayoutParams(-1, dp(88), Gravity.BOTTOM))

        val text = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(12), dp(10))
        }
        text.addView(label(r.title, 16f, TEXT, bold = true))
        if (r.episode.isNotEmpty()) text.addView(label(r.episode, 12f, TEXT))
        text.addView(label(listOf(r.app, r.meta).filter { it.isNotEmpty() }.joinToString(" · "), 12f, MUTED))
        card.addView(text, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        if (r.progress >= 0) {
            card.addView(View(this).apply { setBackgroundResource(R.drawable.progress_fill) },
                FrameLayout.LayoutParams((dp(CARD_W) * r.progress).toInt(), dp(4), Gravity.BOTTOM))
        }
        card.contentDescription = r.title
        card.setOnClickListener { launch(r.intent) }
        return card
    }

    private data class Pill(val icon: Int, val tint: Int, val value: String, val what: String)

    /** The headline stats under the featured card. */
    private fun showPills() {
        val st = screenTime
        val s = browserStats
        val pm = packageManager
        val pills = listOfNotNull(
            st?.let { Pill(R.drawable.ic_film, PINK_TEXT, hours(it.todayMs), "watching today") },
            st?.takeIf { it.idleTodayMs >= 60_000 }?.let { Pill(R.drawable.ic_clock, MUTED, hours(it.idleTodayMs), "idle") },
            st?.top?.firstOrNull()?.let { (pkg, ms) ->
                val name = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
                Pill(R.drawable.ic_award, LEMON_TEXT, name, "${hours(ms)} this week")
            },
            s?.optString("topLang")?.takeIf { it.isNotEmpty() }?.let { Pill(R.drawable.ic_globe, MINT_TEXT, it, "mostly") },
        )
        val box = findViewById<LinearLayout>(R.id.pills)
        box.removeAllViews()
        pills.take(3).forEach { (icon, tint, value, what) ->
            val text = android.text.SpannableStringBuilder().apply {
                val start = length
                append(value)
                setSpan(android.text.style.StyleSpan(Typeface.BOLD), start, length, 0)
                append("  ")
                val mutedStart = length
                append(what)
                setSpan(android.text.style.ForegroundColorSpan(MUTED), mutedStart, length, 0)
            }
            box.addView(TextView(this).apply {
                this.text = text
                textSize = 15f
                setTextColor(TEXT)
                setBackgroundResource(R.drawable.pill)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), 0, dp(18), 0)
                setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0)
                compoundDrawableTintList = ColorStateList.valueOf(tint)
                compoundDrawablePadding = dp(10)
                isSingleLine = true
            }, LinearLayout.LayoutParams(-2, dp(38)).apply { marginEnd = dp(12) })
        }
    }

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
            handler.post { screenTime = st; showScreenTime(); showPills() }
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
        card.background = getDrawable(R.drawable.summary_bg)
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
        card.addView(label("#${rank + 1}   ${hours(ms)}", 13f, TEXT, bold = true),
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

    private fun showDepartures(stop: Departures.Stop?, deps: List<Departures.Dep>?) {
        if (stop == null || deps == null) { depSection.visibility = View.GONE; depShown = ""; return }
        val plan0 = Plan.get(this)
        val key = "${stop.id}|${System.currentTimeMillis() / 60_000}|${plan0?.toJson()}|" +
            deps.take(8).joinToString { "${it.line}${it.planned}${it.expected}${it.cancelled}" }
        if (key == depShown) return
        depShown = key
        depSection.visibility = View.VISIBLE
        depTitle.text = "Departures · ${stop.name}"
        depRows.removeAllViews()
        val plan = Plan.get(this)
        if (plan != null) {
            val inMin = Math.ceil((plan.leaveAt - System.currentTimeMillis() / 1000) / 60.0).toInt()
            val when_ = when {
                plan.missed -> "already left at " + DepartureRows.HHMM.format(java.time.Instant.ofEpochSecond(plan.departs))
                plan.leaving -> "· on your way"
                plan.cancelled -> "is cancelled"
                DepartureRows.urgency(plan.leaveAt) == DepartureRows.Urgency.MISSED -> "· too late to walk there now"
                inMin > 0 -> "· leave home at " + DepartureRows.HHMM.format(java.time.Instant.ofEpochSecond(plan.leaveAt)) + " (in $inMin min)"
                else -> "· leave now!"
            }
            depRows.addView(label("Your ${plan.noun} ${plan.line} to ${DepartureRows.place(plan.destination)} $when_", 16f,
                if (plan.cancelled || plan.missed) PINK_TEXT else MINT_TEXT, bold = true).apply {
                setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_bell, 0, 0, 0)
                compoundDrawableTintList = ColorStateList.valueOf(if (plan.cancelled || plan.missed) PINK_TEXT else MINT_TEXT)
                compoundDrawablePadding = dp(10); setPadding(dp(10), dp(4), 0, dp(6))
            })
        }
        if (deps.isEmpty()) depRows.addView(label("No departures in the next while", 15f, MUTED))
        // Only what you can still make on foot, soonest first.
        val walk = Plan.walkMin(stop.metres)
        depRows.addView(DepartureRows.header(this, 1f))
        deps.filter { DepartureRows.urgency(it.time.epochSecond - (walk + Plan.SPARE_MIN) * 60L) != DepartureRows.Urgency.MISSED }
            .take(4).forEach { depRows.addView(DepartureRows.row(this, it, scale = 1f, walkMin = walk,
                planned = plan != null && plan.stopId == stop.id && plan.matches(it)),
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) }) }
    }

    // ---------------------------------------------------------------- home network

    /** Speed every 30 s while Candy is on screen; the device count every few minutes (it's ~100 calls). */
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

    // ---------------------------------------------------------------- shared bits

    /** A rounded, focusable card that grows a little and gets a white ring when focused. */
    private fun tile(wDp: Int, hDp: Int, color: Int) = FrameLayout(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(wDp), dp(hDp)).apply { marginEnd = dp(18) }
        background = ColorDrawable(color)
        foreground = getDrawable(R.drawable.tile_ring)
        isFocusable = true
        isClickable = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) =
                outline.setRoundRect(0, 0, view.width, view.height, dp(16).toFloat())
        }
        clipToOutline = true
        // Drawn once into a cached texture: scrolling then moves finished cards instead of
        // re-drawing poster, scrim and text on the weak GPU every frame (measured).
        setLayerType(View.LAYER_TYPE_HARDWARE, null)
        setOnFocusChangeListener { v, has ->
            val s = if (has) FOCUS_SCALE else 1f
            // Scale only: shadows and offscreen layers cost too much on this GPU (measured).
            v.animate().scaleX(s).scaleY(s).setInterpolator(LIFT).setDuration(if (has) 220 else 160).start()
        }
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
        private const val APP_W = 176
        private const val APP_H = 99
        private const val SUMMARY_W = 230
        private const val TOP_APPS = 5
        private const val FOCUS_SCALE = 1.1f
        private val LIFT = android.view.animation.DecelerateInterpolator(2f)
        private const val MINT = 0xFF5CF2C8.toInt()

        private const val TEXT = 0xFFFFF6FB.toInt()
        private const val MUTED = 0xFFCDB8E6.toInt()
        private const val PLUM = 0xFF1C0A33.toInt()
        private const val MINT_TEXT = 0xFF5CF2C8.toInt()
        private const val PINK_TEXT = 0xFFFF7DBA.toInt()
        private const val LEMON_TEXT = 0xFFFFE45C.toInt()
        private const val SKY_TEXT = 0xFF5CC8FF.toInt()
        private const val GLASS = 0x26FFFFFF
        private const val DEVICES_REFRESH_MS = 3 * 60 * 1000L
        /** Tile colours behind posters while they load, and behind apps without a banner. */
        private val PALETTE = intArrayOf(
            0xFFFF5CA8.toInt(), 0xFF9B5CFF.toInt(), 0xFF5CC8FF.toInt(), 0xFF39C9A0.toInt(), 0xFFFF9F5A.toInt(),
        )
    }
}
