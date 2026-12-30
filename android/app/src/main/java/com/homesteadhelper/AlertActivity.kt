package com.homesteadhelper

import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The battery wake-up alert's full-screen face (v3.7). Launched by
 * the alert notification's full-screen intent: it turns the screen
 * on and shows over the lock screen. The alarm sound and vibration
 * ride on the notification itself (insistent until dismissed);
 * Dismiss here cancels that notification, which stops the sound,
 * and closes this screen. It never touches the alert's armed state:
 * clearing is decided only by a reading at or above the clear
 * threshold in BleService, so dismissing the noise does not disarm
 * the alert while the bank is still low.
 */
class AlertActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)

        val volts = intent?.getDoubleExtra(EXTRA_VOLTS, 0.0) ?: 0.0
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 96, 48, 48)
        }
        col.addView(TextView(this).apply {
            text = "BATTERY LOW"
            textSize = 32f
        })
        col.addView(TextView(this).apply {
            text = "The bank is at %.2f V, at or below the 24.5 V alert line. " +
                "It clears at 24.7 V.".format(volts)
            textSize = 20f
        })
        col.addView(Button(this).apply {
            text = "Dismiss (alert stays armed)"
            setOnClickListener {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE)
                    as NotificationManager
                nm.cancel(BleService.ALERT_NOTIFICATION_ID)
                finish()
            }
        })
        setContentView(col)
    }

    companion object {
        const val EXTRA_VOLTS = "volts"
    }
}
