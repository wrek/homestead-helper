package com.homesteadhelper

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock

/**
 * The self-resurrection watchdog (v3.38, the 2026-12-23
 * silence): the tracking service stopped at about 11:25
 * and nothing revived it until the app was opened at
 * 12:40 — seventy-two minutes with every phone feed
 * dark while the sensors broadcast the whole time. The
 * resume receiver covers updates and reboots; this
 * covers everything else. An alarm fires every fifteen
 * minutes; the receiver judges the service by its
 * heartbeat, exactly as the Sensor face does, and when
 * tracking is desired but the heartbeat is over five
 * minutes old it starts the service again. Every firing
 * and every attempt is recorded in the stats prefs and
 * rides the phone-diag row, so the next silence explains
 * itself from the server instead of arriving mute. The
 * receiver re-arms its own alarm on every firing, so
 * the chain survives the service's death; the service
 * and the app arm it too whenever they run.
 */
class WatchdogReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val now = System.currentTimeMillis()
        val sp = context.getSharedPreferences("stats", Context.MODE_PRIVATE)
        try {
            val desired = Store(context).trackingDesired()
            val aliveMs = sp.getLong("alive_ms", 0)
            val on = sp.getBoolean("tracking_on", false)
            val alive = on && now - aliveMs < 300_000L
            when {
                !desired -> record(sp, now, "not desired", false)
                alive -> record(sp, now, "alive", false)
                else -> {
                    try {
                        val svc = Intent(context, BleService::class.java)
                        if (Build.VERSION.SDK_INT >= 26) {
                            context.startForegroundService(svc)
                        } else {
                            context.startService(svc)
                        }
                        record(sp, now, "start sent", true)
                    } catch (e: Exception) {
                        record(
                            sp, now,
                            "start refused: " +
                                (e.message ?: e.javaClass.simpleName),
                            true
                        )
                    }
                }
            }
        } catch (e: Exception) {
            try {
                record(
                    sp, now,
                    "watchdog error: " +
                        (e.message ?: e.javaClass.simpleName),
                    false
                )
            } catch (e2: Exception) {
                // Even the record can fail; nothing more to do.
            }
        } finally {
            arm(context)
        }
    }

    private fun record(
        sp: android.content.SharedPreferences,
        now: Long,
        result: String,
        attempt: Boolean
    ) {
        val e = sp.edit()
            .putLong("watchdog_last_ms", now)
            .putString("watchdog_last_result", result)
        if (attempt) {
            e.putLong(
                "watchdog_attempts",
                sp.getLong("watchdog_attempts", 0) + 1
            )
        }
        e.apply()
    }

    companion object {
        private const val REQUEST = 77
        private const val INTERVAL_MS = 900_000L

        /** Arm (or re-arm) the fifteen-minute chain. Safe
         *  to call from anywhere, any number of times: the
         *  same PendingIntent is replaced, never stacked. */
        fun arm(context: Context) {
            try {
                val am = context.getSystemService(
                    Context.ALARM_SERVICE
                ) as AlarmManager
                val pi = PendingIntent.getBroadcast(
                    context, REQUEST,
                    Intent(context, WatchdogReceiver::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or
                        PendingIntent.FLAG_IMMUTABLE
                )
                am.setAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + INTERVAL_MS,
                    pi
                )
            } catch (e: Exception) {
                // Arming is best-effort; the app-open resume
                // remains the backstop.
            }
        }
    }
}
