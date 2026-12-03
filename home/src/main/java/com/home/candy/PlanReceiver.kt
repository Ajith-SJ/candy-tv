package com.home.candy

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import java.time.Instant
import kotlin.concurrent.thread

/**
 * A reminder is due. Candy checks the live times first (a late train moves the reminder, a
 * cancelled one gets an alert with the next option), then asks over whatever is playing:
 *  - 5 min before: "Leave in 5 min" · [OK] [Stop reminders]
 *  - leave time: "Time to leave" · [I'm leaving] [Stop reminders]
 *  - when it departs: did you go? Yes if your phone has left the Wi-Fi, you pressed "I'm
 *    leaving", or the TV is off. Otherwise: "Your S11 already left at 16:12" with the next one you
 *    can still make · [Catch next one] [OK], and the plan shows as missed on Candy.
 * Already gone (your phone left the Wi-Fi early): no more pop-ups.
 */
class PlanReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        val stage = intent.getIntExtra("stage", 0)
        val done = goAsync()
        thread {
            try { remind(c.applicationContext, stage) } finally { done.finish() }
        }
    }

    private fun remind(c: Context, stage: Int) {
        DepartureRows.town = Place.town(c)
        val t = Plan.get(c)
        Debug.log(TAG, "stage $stage, plan=${t?.line} ${t?.planned} leaving=${t?.leaving}")
        if (t == null) return
        if (t.leaving) { if (stage == Plan.STAGE_CHECK) Plan.clear(c); return }
        // One retry: right after the TV wakes for the alarm the network can still be coming up.
        val deps = Departures.next(t.stopId, limit = 30) ?: run { Thread.sleep(4000); Departures.next(t.stopId, limit = 30) }
        Debug.log(TAG, "live departures: ${deps?.size ?: "unavailable"}")
        deps?.firstOrNull { t.matches(it) }?.let { t.expected = it.expected?.epochSecond; t.cancelled = it.cancelled; Plan.update(c, t) }
        val now = Instant.now().epochSecond
        val what = "${t.noun} ${t.line} to ${DepartureRows.place(t.destination)}"
        val where = "Pl. ${t.platform} · ${t.walkMin} min walk to ${t.stopName}"
        val stop = Departures.Stop(t.stopId, t.stopName, t.metres)
        val stopReminders = Overlay.Action("Stop reminders") { Plan.clear(c) }

        // Left already (your phone is off the home Wi-Fi): stop reminding, it counts as caught.
        if (!t.leaving && stage != Plan.STAGE_CHECK && phoneGone(c) == true) { t.leaving = true; Plan.update(c, t) }
        if (t.leaving && stage != Plan.STAGE_CHECK) return
        when {
            t.cancelled -> {
                Plan.clear(c)
                val next = nextCatchable(deps, t, now)
                if (next != null) offer(c, Overlay.Kind.CANCELLED, "Your $what is cancelled", stop, next, t)
                else Overlay.show(c, Overlay.Kind.CANCELLED, "Your $what is cancelled", "No other departure you can make right now", icon = t.icon)
            }
            // Running late: the reminder moves with the train.
            stage != Plan.STAGE_CHECK && now < (if (stage == Plan.STAGE_HEADS_UP) t.leaveAt - (Plan.HEADS_UP_MIN + 1) * 60 else t.leaveAt - 60) ->
                Plan.schedule(c, t)
            stage == Plan.STAGE_HEADS_UP -> {
                val min = Math.ceil((t.leaveAt - now) / 60.0).toLong().coerceAtLeast(1)
                Overlay.show(c, Overlay.Kind.HEADS_UP, "Leave in $min min for the $what",
                    "Departs ${time(t.departs)}${delay(t)} · $where",
                    listOf(Overlay.Action("OK") {}, stopReminders), timeoutMs = 45_000)
            }
            stage == Plan.STAGE_LEAVE -> Overlay.show(c, Overlay.Kind.LEAVE, "Time to leave for the $what",
                "Departs ${time(t.departs)}${delay(t)} · $where",
                listOf(Overlay.Action("I'm leaving") { t.leaving = true; Plan.update(c, t) }, stopReminders), timeoutMs = 90_000)
            // Departing later than planned (a delay came in): check again when it really goes.
            now < t.departs - 60 -> Plan.schedule(c, t)
            else -> {
                val on = c.getSystemService(PowerManager::class.java).isInteractive
                val gone = phoneGone(c)
                Debug.log(TAG, "departure check: TV on=$on, phone gone=$gone")
                if (!on || gone == true) { Plan.clear(c); return }   // you went: have a good trip
                // Still home: it left without you. Candy shows it as missed until it's long gone.
                t.missed = true
                Plan.update(c, t)
                val next = nextCatchable(deps, t, now)
                val headline = "Your $what already left at ${time(t.departs)}"
                if (next != null) offer(c, Overlay.Kind.MISSED, headline, stop, next, t)
                else Overlay.show(c, Overlay.Kind.MISSED, headline, "Nothing else you can still walk to right now",
                    listOf(Overlay.Action("OK") {}), icon = t.icon)
            }
        }
    }

    /** Suggests the next departure you can still walk to, same direction first. */
    private fun offer(c: Context, kind: Overlay.Kind, headline: String, stop: Departures.Stop, d: Departures.Dep, old: Plan.Trip) {
        val next = Plan.from(stop, d)
        Overlay.show(c, kind, headline,
            "Next: ${next.noun} ${d.line} to ${DepartureRows.place(d.destination)} at ${time(next.departs)} · leave home at ${time(next.leaveAt)}",
            listOf(Overlay.Action("Catch next one") { Plan.set(c, next) }, Overlay.Action("OK") {}),
            timeoutMs = 60_000, icon = old.icon)
    }

    /** true: your marked phone is off the home Wi-Fi; false: still home; null: no phone marked or no router. */
    private fun phoneGone(c: Context): Boolean? {
        val mac = Devices.myPhone(c) ?: return null
        return HomeNetwork.isActive(mac)?.not()
    }

    private fun nextCatchable(deps: List<Departures.Dep>?, t: Plan.Trip, now: Long): Departures.Dep? {
        val walk = (t.walkMin + Plan.SPARE_MIN) * 60L
        val ok = deps.orEmpty().filter { !it.cancelled && it.time.epochSecond - walk > now + 60 && !t.matches(it) }
        return ok.firstOrNull { it.destination == t.destination } ?: ok.firstOrNull()
    }

    private companion object { const val TAG = "CandyPlan" }

    private fun time(epoch: Long) = DepartureRows.HHMM.format(Instant.ofEpochSecond(epoch))

    private fun delay(t: Plan.Trip): String {
        val d = ((t.expected ?: return "") - t.planned) / 60
        return if (d > 0) " (+$d)" else ""
    }
}
