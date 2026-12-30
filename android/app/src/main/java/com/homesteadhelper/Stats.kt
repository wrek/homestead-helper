package com.homesteadhelper

import android.content.Context
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Live inner-workings counters for the v3 dashboard. Everything the
 * screen shows comes from here; the service and decoder bump the
 * counters as events happen, and the reasons are kept in plain
 * words. The key itself is never stored here - only whether one is
 * saved and how long the saved text is (read from Store at render).
 */
class Stats(context: Context) {
    private val prefs = context.getSharedPreferences("stats", Context.MODE_PRIVATE)

    /** Read-only view for the diagnostics upload (v3.24). */
    fun prefsView(): android.content.SharedPreferences = prefs

    /** Service heartbeat (v3.25): the running service stamps
     *  this every scan cycle; the Sensor state line trusts the
     *  heartbeat, not the tracking flag alone. */
    fun stampAlive(now: Long) {
        prefs.edit().putLong("alive_ms", now).apply()
    }
    private val fmt = DateTimeFormatter.ofPattern("HH:mm:ss")

    private fun bump(name: String) {
        prefs.edit().putLong(name, prefs.getLong(name, 0) + 1).apply()
    }

    fun setTracking(on: Boolean) {
        val e = prefs.edit().putBoolean("tracking_on", on)
        if (on && prefs.getLong("tracking_since", 0) == 0L) {
            e.putLong("tracking_since", System.currentTimeMillis())
        }
        if (!on) e.putLong("tracking_since", 0)
        e.apply()
    }

    /** The tracking flag as the user last set it (v3.29, for the
     *  Tracker tab's empty-list line). */
    fun trackingOn(): Boolean = prefs.getBoolean("tracking_on", false)

    /** BLE sighting counters (v3.30), shown on Inner workings. */
    fun sightingQueued() {
        bump("sighting_queued")
    }

    fun sightingSent(n: Int) {
        prefs.edit().putLong(
            "sighting_sent",
            prefs.getLong("sighting_sent", 0) + n
        ).apply()
    }

    /** A completed sightings pull (v3.31): rows merged and the
     *  time, for the Inner workings line. */
    fun sightingSync(pulled: Int) {
        val e = prefs.edit()
        e.putLong(
            "sighting_pulled",
            prefs.getLong("sighting_pulled", 0) + pulled
        )
        e.putLong("sighting_sync_ms", System.currentTimeMillis())
        e.apply()
    }

    fun advSeen() {
        bump("adv_total")
        prefs.edit()
            .putLong("adv_any_ms", System.currentTimeMillis())
            .apply()
    }

    /** Callback family errors (v3.21): counted and the latest one
     *  named, so a family failing inside the scan callback shows
     *  on the Inner workings screen instead of failing silently. */
    fun callbackError(where: String, e: Exception) {
        bump("callback_errors")
        prefs.edit()
            .putString(
                "callback_error_last",
                where + ": " + (e.message ?: e.javaClass.simpleName)
            )
            .putLong("callback_error_ms", System.currentTimeMillis())
            .apply()
    }

    fun advVictron(rssi: Int) {
        bump("adv_victron")
        prefs.edit()
            .putLong("adv_last_ms", System.currentTimeMillis())
            .putInt("adv_last_rssi", rssi)
            .apply()
    }

    fun decodeOk(reading: VictronDecoder.Reading) {
        bump("decode_ok")
        prefs.edit()
            .putLong("reading_ms", System.currentTimeMillis())
            .putString("reading_v", reading.volts.toString())
            .putString("reading_tc", reading.tempC.toString())
            .apply()
    }

    /** Packets from the sensor that are not instant readouts. */
    fun otherPacket() = bump("other_packets")

    fun decodeFail(reason: String) {
        bump("decode_fail")
        prefs.edit()
            .putString("fail_reason", reason)
            .putLong("fail_ms", System.currentTimeMillis())
            .apply()
    }

    fun uploadAttempt() = bump("upload_attempts")

    fun uploadResult(ok: Boolean, count: Int) {
        val e = prefs.edit()
            .putLong("upload_last_ms", System.currentTimeMillis())
            .putString("upload_last_result", if (ok) "accepted ($count sent)" else "failed")
        if (ok) e.putLong("upload_ok_ms", System.currentTimeMillis())
        e.apply()
    }

    private fun when_(ms: Long): String =
        if (ms == 0L) "never"
        else LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), ZoneId.systemDefault()).format(fmt)

    fun render(store: Store, btOn: Boolean, permScan: Boolean): String {
        val sb = StringBuilder()
        sb.appendLine("--- Inner workings (live) ---")
        sb.appendLine("Bluetooth: " + if (btOn) "on" else "OFF")
        val since = prefs.getLong("tracking_since", 0)
        sb.appendLine(
            "Tracking: " + if (prefs.getBoolean("tracking_on", false))
                "on since " + when_(since) else "off"
        )
        sb.appendLine("Nearby devices permission: " + if (permScan) "granted" else "NOT granted")
        val keyHex = store.keyHex()
        sb.appendLine(
            "Key: " + if (keyHex.isEmpty()) "not saved"
            else "saved, " + keyHex.trim().length + " characters"
        )
        val cbErr = prefs.getLong("callback_errors", 0)
        if (cbErr > 0) {
            sb.appendLine(
                "Callback errors: " + cbErr + ", last: " +
                    prefs.getString("callback_error_last", "") +
                    " at " + when_(prefs.getLong("callback_error_ms", 0))
            )
        }
        sb.appendLine("Advertisements heard: " + prefs.getLong("adv_total", 0))
        sb.appendLine(
            "  with Victron ID: " + prefs.getLong("adv_victron", 0) +
                ", last at " + when_(prefs.getLong("adv_last_ms", 0)) +
                ", signal " + prefs.getInt("adv_last_rssi", 0) + " dBm"
        )
        sb.appendLine(
            "Decodes: " + prefs.getLong("decode_ok", 0) + " ok, " +
                prefs.getLong("decode_fail", 0) + " failed"
        )
        sb.appendLine(
            "  other packets from the sensor (not readouts): " +
                prefs.getLong("other_packets", 0)
        )
        val reason = prefs.getString("fail_reason", null)
        if (reason != null) {
            sb.appendLine("  last failure (" + when_(prefs.getLong("fail_ms", 0)) + "): " + reason)
        }
        val rv = prefs.getString("reading_v", null)
        if (rv != null) {
            val tcF = prefs.getString("reading_tc", null)
                ?.toDoubleOrNull()
                ?.let { "%.0f".format(it * 9.0 / 5.0 + 32.0) } ?: "?"
            sb.appendLine(
                "Last reading: " + rv + " V, " + tcF +
                    " °F, at " + when_(prefs.getLong("reading_ms", 0))
            )
        } else {
            sb.appendLine("Last reading: none yet")
        }
        sb.appendLine("Upload queue: " + store.queueSize() + " waiting")
        sb.appendLine(
            "Uploads: " + prefs.getLong("upload_attempts", 0) + " attempts, last " +
                when_(prefs.getLong("upload_last_ms", 0)) + " - " +
                (prefs.getString("upload_last_result", "no attempt yet") ?: "")
        )
        sb.appendLine("Last successful upload: " + when_(prefs.getLong("upload_ok_ms", 0)))
        sb.appendLine(
            "BLE sightings: " + prefs.getLong("sighting_queued", 0) +
                " queued, " + prefs.getLong("sighting_sent", 0) +
                " sent, " + store.sightingQueueSize() + " waiting"
        )
        sb.appendLine(
            "Sightings store: " + store.sightingStoreSize() +
                " rows held, " + prefs.getLong("sighting_pulled", 0) +
                " pulled, last sync " +
                when_(prefs.getLong("sighting_sync_ms", 0))
        )
        return sb.toString()
    }
}
