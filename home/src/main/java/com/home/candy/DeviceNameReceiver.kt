package com.home.candy

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Names a device from adb, e.g. while setting up a home (only the shell holds DUMP):
 * adb shell am broadcast -n com.home.candy/.DeviceNameReceiver --es mac AA:BB:CC:DD:EE:FF --es name "Kitchen light 1"
 * An empty name goes back to the device's own name.
 * With --es things '[...]' it sets the smart-home devices and rooms instead (see SmartHome.things).
 */
class DeviceNameReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        intent.getStringExtra("things")?.let { runCatching { SmartHome.setThings(c, it) }; return }
        val mac = intent.getStringExtra("mac")?.uppercase() ?: return
        Devices.rename(c, mac, intent.getStringExtra("name"))
    }
}
