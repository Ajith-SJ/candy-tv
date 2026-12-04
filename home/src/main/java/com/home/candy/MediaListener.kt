package com.home.candy

import android.service.notification.NotificationListenerService

/**
 * Android only tells an app what's playing (song, artist, cover, controls) while it is an allowed
 * notification listener; granted once over adb:
 * cmd notification allow_listener com.home.candy/com.home.candy.MediaListener
 * Android keeps it connected, so it also counts listening time (Listening).
 */
class MediaListener : NotificationListenerService() {
    override fun onListenerConnected() = Listening.start(this)
    override fun onListenerDisconnected() = Listening.stop(this)
}
