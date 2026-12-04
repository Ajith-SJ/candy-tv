package com.home.candy

import android.content.Context
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Time each app played sound today (Spotify keeps playing while you're on the home screen, which
 * Android's screen time doesn't count). Runs inside MediaListener, which Android keeps connected.
 */
object Listening {
    private val main = Handler(Looper.getMainLooper())
    private val tracked = HashMap<MediaController, MediaController.Callback>()
    private var sessionsListener: MediaSessionManager.OnActiveSessionsChangedListener? = null

    private fun prefs(c: Context) = c.getSharedPreferences("listening", Context.MODE_PRIVATE)
    private fun day(t: Long) = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date(t))
    private fun midnight() = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    fun start(c0: Context) {
        val c = c0.applicationContext
        // Whatever was "playing since" before (a restart, the TV off) can't be trusted: start fresh.
        prefs(c).edit().apply { prefs(c).all.keys.filter { it.startsWith("since:") }.forEach { remove(it) } }.apply()
        val msm = c.getSystemService(MediaSessionManager::class.java)
        val l = MediaSessionManager.OnActiveSessionsChangedListener { follow(c, it.orEmpty()) }
        sessionsListener = l
        runCatching {
            msm.addOnActiveSessionsChangedListener(l, NowPlaying.listener(c), main)
            follow(c, msm.getActiveSessions(NowPlaying.listener(c)))
        }
    }

    fun stop(c0: Context) {
        val c = c0.applicationContext
        sessionsListener?.let { runCatching { c.getSystemService(MediaSessionManager::class.java).removeOnActiveSessionsChangedListener(it) } }
        sessionsListener = null
        tracked.forEach { (m, cb) -> m.unregisterCallback(cb); update(c, m.packageName, false) }
        tracked.clear()
    }

    private fun follow(c: Context, sessions: List<MediaController>) {
        val tokens = sessions.map { it.sessionToken }.toSet()
        tracked.keys.filter { it.sessionToken !in tokens }.forEach { m ->
            tracked.remove(m)?.let { m.unregisterCallback(it) }
            update(c, m.packageName, false)
        }
        sessions.filter { s -> tracked.keys.none { it.sessionToken == s.sessionToken } && s.packageName != c.packageName }.forEach { m ->
            val cb = object : MediaController.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackState?) = update(c, m.packageName, state?.state == PlaybackState.STATE_PLAYING)
                override fun onSessionDestroyed() = update(c, m.packageName, false)
            }
            m.registerCallback(cb, main)
            tracked[m] = cb
            update(c, m.packageName, m.playbackState?.state == PlaybackState.STATE_PLAYING)
        }
    }

    @Synchronized
    private fun update(c: Context, pkg: String, playing: Boolean) {
        val p = prefs(c)
        val since = p.getLong("since:$pkg", 0)
        val now = System.currentTimeMillis()
        if (playing && since == 0L) p.edit().putLong("since:$pkg", now).apply()
        else if (!playing && since > 0) {
            val today = day(now)
            val e = p.edit().remove("since:$pkg")
            if (p.getString("day", "") != today) {
                p.all.keys.filter { it.startsWith("ms:") }.forEach { e.remove(it) }
                e.putString("day", today)
                e.putLong("ms:$pkg", now - maxOf(since, midnight()))
            } else e.putLong("ms:$pkg", p.getLong("ms:$pkg", 0) + now - maxOf(since, midnight()))
            e.apply()
        }
    }

    /** Sound played per app today, including what's playing right now. */
    fun today(c: Context): Map<String, Long> {
        val p = prefs(c)
        val now = System.currentTimeMillis()
        val out = HashMap<String, Long>()
        if (p.getString("day", "") == day(now)) p.all.forEach { (k, v) -> if (k.startsWith("ms:")) out[k.removePrefix("ms:")] = v as Long }
        p.all.forEach { (k, v) ->
            if (k.startsWith("since:")) { val pkg = k.removePrefix("since:"); out[pkg] = (out[pkg] ?: 0) + now - maxOf(v as Long, midnight()) }
        }
        return out
    }
}
