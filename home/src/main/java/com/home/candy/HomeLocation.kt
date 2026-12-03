package com.home.candy

import android.app.Activity
import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import kotlin.concurrent.thread

/** "Home location" dialogs: automatic (the TV's estimate) or an exact address. [done] runs after a change. */
object HomeLocation {
    private val main = Handler(Looper.getMainLooper())

    fun choose(a: Activity, done: () -> Unit) {
        val current = Place.manual(a)?.label ?: "Automatic (the TV's own estimate)"
        AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Home location")
            .setMessage("Now: $current\n\nUsed for the weather, the stops near home and the walk to them.")
            .setPositiveButton("Type my address") { _, _ -> type(a, done) }
            .setNeutralButton("Automatic") { _, _ -> Place.set(a, null); done() }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun type(a: Activity, done: () -> Unit) {
        val px = (24 * a.resources.displayMetrics.density).toInt()
        val input = EditText(a).apply { hint = "Street, number and town"; setSingleLine() }
        AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Your address")
            .setView(FrameLayout(a).apply { setPadding(px, px / 3, px, 0); addView(input) })
            .setPositiveButton("Search") { _, _ ->
                val q = input.text.toString().trim()
                if (q.isEmpty()) return@setPositiveButton
                thread {
                    val found = Place.search(q)
                    main.post { pick(a, found, done) }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun pick(a: Activity, found: List<Place.Address>, done: () -> Unit) {
        if (a.isFinishing) return
        if (found.isEmpty()) {
            Toast.makeText(a, "No address found: try street, number and town", Toast.LENGTH_LONG).show()
            return
        }
        AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Which one is home?")
            .setItems(found.map { it.label }.toTypedArray()) { _, i -> Place.set(a, found[i]); done() }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
