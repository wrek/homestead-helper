package com.homesteadhelper

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock

/**
 * The heater brain's wake chain (v3.51, the user's order
 * 2026-12-25: automatic heater control from the phone
 * "even if the phone is asleep").
 *
 * Why this exists: the collection service schedules its
 * 60-second cycle on the main Handler. Under Doze the
 * Handler freezes with the process — the service stays
 * alive (the watchdog's heartbeat judgment proves it
 * rarely dies) but its timers, scans, and with them the
 * heater brain's ticks are deferred to maintenance
 * windows. The record that named it: cadence collapsing
 * to ~5% when the phone sat idle (2026-12-24 11:45-12:30),
 * a ~9.5-hour overnight silence with contacts only at
 * 02:40 and 05:44, instant recovery when the phone was
 * picked up, full-rate cycling whenever it was in use.
 *
 * This chain is an allow-while-idle WAKEUP alarm every
 * ten minutes — the same road the watchdog's resurrection
 * alarm already rides — whose only job is to poke the
 * service into running one cycle now when the Handler
 * chain has gone stale. The cycle it triggers holds a
 * wake lock across its scan, its uploads, and the brain
 * tick, so work that starts finishes. Arbitration is
 * untouched: the tick itself still stands down while the
 * house feed is fresh, so the the desktop logger keeps the heater
 * whenever it is awake and polling.
 *
 * The chain does not defeat battery optimization on its
 * own — an optimized app's alarms still get batched by
 * the platform. It narrows the windows; the Unrestricted
 * battery setting (the one step the Heater tab names for
 * the user) is what removes them.
 */
class BrainWakeReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        arm(context)
        try {
            if (!Store(context).trackingDesired()) return
            val sp = context.getSharedPreferences(
                "stats", Context.MODE_PRIVATE
            )
            val aliveMs = sp.getLong("alive_ms", 0)
            // The Handler chain stamps alive at every cycle
            // start (60 s cadence). If the last stamp is
            // older than two cycles, the chain is frozen or
            // the service is down: poke a cycle. When the
            // chain is healthy this receiver is a no-op, so
            // it can never double-drive a cycle.
            if (System.currentTimeMillis() - aliveMs <= 130_000L) {
                return
            }
            val svc = Intent(context, BleService::class.java)
            svc.action = BleService.ACTION_BRAIN_WAKE
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(svc)
            } else {
                context.startService(svc)
            }
        } catch (e: Exception) {
            // Best-effort: the watchdog's resurrection and
            // the next alarm in this chain both remain.
        }
    }

    companion object {
        private const val REQUEST = 78
        private const val INTERVAL_MS = 600_000L

        /** Arm (or re-arm) the ten-minute chain. Same
         *  PendingIntent every time: replaced, never
         *  stacked. */
        fun arm(context: Context) {
            try {
                val am = context.getSystemService(
                    Context.ALARM_SERVICE
                ) as AlarmManager
                val pi = PendingIntent.getBroadcast(
                    context, REQUEST,
                    Intent(context, BrainWakeReceiver::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or
                        PendingIntent.FLAG_IMMUTABLE
                )
                am.setAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + INTERVAL_MS,
                    pi
                )
            } catch (e: Exception) {
                // Arming is best-effort; the Handler chain
                // and the watchdog remain the backstops.
            }
        }
    }
}
