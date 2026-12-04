package com.home.candy

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import android.view.KeyEvent

/** What's playing in other apps (Spotify, YouTube Music…), from Android's media sessions. */
object NowPlaying {
    fun listener(c: Context) = ComponentName(c, MediaListener::class.java)

    /** All sessions, or null while Candy isn't allowed to see them (MediaListener not granted). */
    fun sessions(c: Context): List<MediaController>? = runCatching {
        c.getSystemService(MediaSessionManager::class.java).getActiveSessions(listener(c))
    }.getOrNull()

    /** The one worth showing: playing first, else a paused one that still has a song. */
    fun pick(c: Context): MediaController? {
        val usable = sessions(c).orEmpty().filter {
            it.packageName != c.packageName && title(it).isNotEmpty() &&
                it.playbackState?.state !in setOf(null, PlaybackState.STATE_NONE, PlaybackState.STATE_STOPPED, PlaybackState.STATE_ERROR)
        }
        return usable.firstOrNull { isPlaying(it) } ?: usable.firstOrNull()
    }

    fun isPlaying(m: MediaController) = m.playbackState?.state.let {
        it == PlaybackState.STATE_PLAYING || it == PlaybackState.STATE_BUFFERING
    }

    fun title(m: MediaController): String = m.metadata?.let {
        it.getString(MediaMetadata.METADATA_KEY_TITLE) ?: it.description?.title?.toString()
    }.orEmpty()

    fun artist(m: MediaController): String = m.metadata?.let {
        it.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: it.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: it.description?.subtitle?.toString()
    }.orEmpty()

    fun art(m: MediaController): Bitmap? = m.metadata?.let {
        it.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: it.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: it.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
    }

    fun artUri(m: MediaController): String? = m.metadata?.let {
        it.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI) ?: it.getString(MediaMetadata.METADATA_KEY_ART_URI)
            ?: it.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI)
    }?.takeIf { it.isNotEmpty() }

    fun durationMs(m: MediaController) = m.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L

    /** Where the song is now: the app reports a position and when, Candy carries it forward. */
    fun positionMs(m: MediaController): Long {
        val s = m.playbackState ?: return 0
        if (s.state != PlaybackState.STATE_PLAYING || s.lastPositionUpdateTime <= 0) return s.position
        return s.position + ((SystemClock.elapsedRealtime() - s.lastPositionUpdateTime) * s.playbackSpeed).toLong()
    }

    /** Pauses whatever plays: through the sessions when allowed, otherwise the remote's pause key. */
    fun pauseAll(c: Context) {
        val playing = sessions(c)?.filter { isPlaying(it) }
        if (!playing.isNullOrEmpty()) { playing.forEach { it.transportControls.pause() }; return }
        val am = c.getSystemService(AudioManager::class.java)
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
    }
}
