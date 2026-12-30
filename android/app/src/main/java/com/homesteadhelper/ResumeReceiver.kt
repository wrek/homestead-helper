package com.homesteadhelper

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * Brings tracking back after the two events that kill the
 * service without asking: an app update (MY_PACKAGE_REPLACED)
 * and a phone restart (BOOT_COMPLETED). It starts the service
 * only when tracking was on — the tracking-desired flag in Store
 * is set by the service itself on every start and cleared only
 * by the Stop tracking button, so a stopped-by-choice app stays
 * stopped, and an interrupted one resumes itself. (v3.21, the
 * 2026-12-21 logging defect: three builds installed in a day,
 * each one a chance for tracking to end silently.)
 */
class ResumeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        // Every attempt is recorded (v3.38): until now a
        // refused restart left no trace anywhere, which is
        // why the 2026-12-23 silence could not be attributed
        // from the record. The diag row carries the record.
        val sp = context.getSharedPreferences("stats", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        try {
            if (!Store(context).trackingDesired()) {
                sp.edit().putLong("resume_last_ms", now)
                    .putString("resume_last_result", "not desired")
                    .apply()
                return
            }
            val svc = Intent(context, BleService::class.java)
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(svc)
            } else {
                context.startService(svc)
            }
            sp.edit().putLong("resume_last_ms", now)
                .putString("resume_last_result", "start sent")
                .apply()
        } catch (e: Exception) {
            // If the system refuses (background-start limits), the
            // app's own opening performs the same resume check.
            try {
                sp.edit().putLong("resume_last_ms", now)
                    .putString(
                        "resume_last_result",
                        "start refused: " +
                            (e.message ?: e.javaClass.simpleName)
                    )
                    .apply()
            } catch (e2: Exception) {
                // Nothing more to do.
            }
        }
    }
}
