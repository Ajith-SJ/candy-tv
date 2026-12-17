package com.home.candy

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Names a device from adb, e.g. while setting up a home (only the shell holds DUMP):
 * adb shell am broadcast -n com.home.candy/.DeviceNameReceiver --es mac AA:BB:CC:DD:EE:FF --es name "Kitchen light 1"
 * An empty name goes back to the device's own name.
 * With --es things '[...]' it sets the smart-home devices and rooms instead (see SmartHome.things),
 * with --es birthdays '[...]' the screensaver's birthday countdowns (see Birthdays),
 * with --es married yyyy-MM-dd the wedding day counted up on the home screen (see Married).
 */
class DeviceNameReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        intent.getStringExtra("things")?.let { runCatching { SmartHome.setThings(c, it) }; return }
        intent.getStringExtra("birthdays")?.let { runCatching { Birthdays.set(c, it) }; return }
        intent.getStringExtra("married")?.let { runCatching { Married.set(c, it) }; return }
        // --es timer_label Pizza: names the running kitchen timer.
        intent.getStringExtra("timer_label")?.let { Timers.setLabel(c, Timers.TIMER, it); return }
        // --es remote_sync auto: the same as "Set up the remote for this TV" in Candy's settings;
        // or a brand as Google names it ("LG") for a TV that doesn't say what it is.
        intent.getStringExtra("remote_sync")?.let { b ->
            RemoteSync.start(c, b.takeIf { it != "auto" })?.let { android.util.Log.w("CandyRemote", it) }; return
        }
        val mac = intent.getStringExtra("mac")?.uppercase() ?: return
        Devices.rename(c, mac, intent.getStringExtra("name"))
    }
}
