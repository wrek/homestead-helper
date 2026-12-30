package com.homesteadhelper

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelUuid
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Foreground service that duty-cycles a BLE scan: 15 seconds of
 * scanning every 60 seconds (low-power mode), which keeps the
 * battery cost modest. A reading is logged at most once a minute,
 * matching the house pipeline's 60-second rhythm, then uploaded;
 * failures stay queued on the phone and retry next cycle.
 */
class BleService : Service() {

    companion object {
        val MAC: String get() = Config.homeVictronMac()
        const val VICTRON_COMPANY_ID = 0x02E1
        // The diesel heater (identified firsthand 2026-12-19):
        // advertises as Heater5831 under company 0x0110 and
        // service 0xBD39 (Hcalory MVP2 family).
        val HEATER_MAC: String get() = Config.heaterMac()
        const val HEATER_COMPANY_ID = 0x0110
        const val HEATER_SERVICE_UUID = "0000bd39-0000-1000-8000-00805f9b34fb"
        const val SCAN_MS = 15_000L
        const val CYCLE_MS = 60_000L
        const val CHANNEL = "tracker"
        // The brain-wake poke (v3.51): BrainWakeReceiver
        // starts the service with this action when Doze has
        // frozen the Handler cycle chain.
        const val ACTION_BRAIN_WAKE = "com.homesteadhelper.BRAIN_WAKE"
        // Battery wake-up alert (v3.7, the user's decision 2026-12-21):
        // trigger and clear match the server-side email alert's
        // hysteresis exactly, so the two never disagree.
        const val ALERT_CHANNEL = "battery-alert"
        const val ALERT_NOTIFICATION_ID = 2
        const val ALERT_TRIGGER_V = 24.5
        const val ALERT_CLEAR_V = 24.7
        const val ALERT_REPEAT_MS = 15 * 60_000L
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var store: Store
    private lateinit var stats: Stats
    private var scanner: BluetoothLeScanner? = null
    private var lastLoggedMs = 0L
    private var lastUploadAttemptMs = 0L
    private var lastIv = -1
    private var pending: VictronDecoder.Reading? = null
    @Volatile private var running = false
    // The phone heater brain's tick (v3.33) runs on its own
    // thread off the minute cycle; this flag keeps sessions
    // from ever overlapping on the heater's single connection.
    private val heaterTickRunning =
        java.util.concurrent.atomic.AtomicBoolean(false)

    private var heaterCount = -1L
    private val heaterFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")

    // BLE sighting cadence state (v3.30): when each advertiser
    // was last heard, and when its last sighting row was
    // queued. In-memory only — a service restart is a new
    // watch, and in-range devices simply post as first
    // sightings again.
    private val sightingSeenMs =
        java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val sightingPostMs =
        java.util.concurrent.ConcurrentHashMap<String, Long>()

    private var tempProCount = -1L
    private var cabinCount = -1L
    private var truckCount = -1L
    private var lastCabinIv = -1

    private fun toHex(b: ByteArray): String =
        b.joinToString("") { "%02x".format(it) }

    /** Logs one raw heater advertisement (v3.5, the user's order:
     *  log first, decode later). Every packet heard is written
     *  whole: timestamp, name, MAC, RSSI, the complete raw
     *  advertisement bytes, and the parsed manufacturer/service
     *  maps. Nothing is filtered, gated, or pre-decoded. */
    private fun logHeater(result: ScanResult) {
        val rec = result.scanRecord ?: return
        if (heaterCount < 0) heaterCount = store.heaterTotal()
        val mfr = JSONObject()
        val md = rec.manufacturerSpecificData
        if (md != null) {
            for (i in 0 until md.size()) {
                val v = md.valueAt(i)
                if (v != null) mfr.put(md.keyAt(i).toString(), toHex(v))
            }
        }
        val svc = JSONObject()
        rec.serviceData?.forEach { (u, b) -> svc.put(u.toString(), toHex(b)) }
        val uuids = JSONArray()
        rec.serviceUuids?.forEach { uuids.put(it.toString()) }
        val now = System.currentTimeMillis()
        val row = JSONObject()
            .put("kind", "heater")
            .put("t", now)
            .put("ts", LocalDateTime.now().format(heaterFmt))
            .put("mac", result.device?.address ?: HEATER_MAC)
            .put("name", rec.deviceName ?: JSONObject.NULL)
            .put("rssi", result.rssi)
            .put("raw", rec.bytes?.let { toHex(it) } ?: "")
            .put("mfr", mfr)
            .put("svc", svc)
            .put("uuids", uuids)
        store.logHeater(row.toString())
        heaterCount++
        store.heaterNote(heaterCount, now)
    }

    /** TempPro candidate test. Name arms as shipped in the v3.6
     *  capture phase, plus (v3.10) an "IBC" name arm and the
     *  raw-structure marker arm in TempProDecoder. Deliberately
     *  broad while the IBC tote unit is unidentified; once both
     *  MACs are known, this narrows to exact address matches like
     *  the heater's. */
    private fun isTempPro(result: ScanResult): Boolean {
        val rec = result.scanRecord ?: return false
        val name = rec.deviceName ?: result.device?.name
        if (name != null) {
            val n = name.trim()
            if (n.startsWith("TP", ignoreCase = true) ||
                n.contains("thermopro", ignoreCase = true) ||
                n.contains("temppro", ignoreCase = true) ||
                n.contains("ibc", ignoreCase = true)
            ) return true
        }
        // Raw-structure arm (v3.10 widening, for the IBC tote unit):
        // the 0xC2 family marker tested where it actually lives, in
        // the raw AD structure. The Android-value test that stood
        // here up to v3.8 could never fire — Android eats the first
        // two payload bytes as the company id, so the value's first
        // byte is payload byte 2 (always 0x00 in this family). See
        // TempProDecoder's header for the full trap.
        val raw = rec.bytes
        if (raw != null && TempProDecoder.looksLikeTempPro(raw)) return true
        return false
    }

    /** Logs one raw TempPro advertisement, same row shape as the
     *  heater log with kind "temppro": whole packet, undecoded. */
    private fun logTempPro(result: ScanResult) {
        val rec = result.scanRecord ?: return
        if (tempProCount < 0) tempProCount = store.tempProTotal()
        val mfr = JSONObject()
        val md = rec.manufacturerSpecificData
        if (md != null) {
            for (i in 0 until md.size()) {
                val v = md.valueAt(i)
                if (v != null) mfr.put(md.keyAt(i).toString(), toHex(v))
            }
        }
        val svc = JSONObject()
        rec.serviceData?.forEach { (u, b) -> svc.put(u.toString(), toHex(b)) }
        val uuids = JSONArray()
        rec.serviceUuids?.forEach { uuids.put(it.toString()) }
        val now = System.currentTimeMillis()
        val mac = result.device?.address ?: ""
        val row = JSONObject()
            .put("kind", "temppro")
            .put("t", now)
            .put("ts", LocalDateTime.now().format(heaterFmt))
            .put("mac", mac)
            .put("name", rec.deviceName ?: JSONObject.NULL)
            .put("rssi", result.rssi)
            .put("raw", rec.bytes?.let { toHex(it) } ?: "")
            .put("mfr", mfr)
            .put("svc", svc)
            .put("uuids", uuids)
        // Decode on the spot (v3.10): decoded fields ride the row
        // into the house store, and the latest reading per sensor
        // is kept on the phone for the Sensors screen. Layout
        // CONFIRMED 2026-12-21 by the app-pair pin (see
        // TempProDecoder).
        val rawBytes = rec.bytes
        val decoded = if (rawBytes != null) {
            TempProDecoder.decodeRaw(rawBytes)
        } else {
            null
        }
        if (decoded == null) {
            // Bounds rejection (2026-12-30 safety batch,
            // Everyman item 3): the decoder dropped this
            // packet as implausible. The row already carries
            // the whole raw packet; mark WHY it was dropped
            // so the store shows a rejection, not a silence.
            val rej = TempProDecoder.lastReject
            if (rej != null) {
                row.put("decode", "rejected")
                row.put("reject", rej)
            }
        }
        // Zero-crossing watch (2026-12-30 safety batch):
        // the outdoor unit's negative-temperature encoding
        // is unpinned. Every packet it sends near or below
        // freezing — and every rejected packet, whose raw
        // bytes ride this row — is flagged so the encoding
        // can be pinned from real packets, not guessed.
        if (mac.equals(Config.outdoorMac(), ignoreCase = true) &&
            ((decoded != null && decoded.tempC <= 2.0) ||
                (decoded == null && TempProDecoder.lastReject != null))
        ) {
            row.put("zero_watch", true)
        }
        if (decoded != null) {
            row.put("temp_c", decoded.tempC)
            row.put("temp_f", decoded.tempF)
            row.put("humidity", decoded.humidity)
            row.put("tail", decoded.tailHex)
            row.put("decode", "confirmed")
            store.saveTempProLatest(
                mac,
                JSONObject()
                    .put("name", rec.deviceName ?: JSONObject.NULL)
                    .put("temp_c", decoded.tempC)
                    .put("temp_f", decoded.tempF)
                    .put("humidity", decoded.humidity)
                    .put("tail", decoded.tailHex)
                    .put("t", now)
            )
        }
        store.logTempPro(row.toString())
        tempProCount++
        store.tempProNote(tempProCount, now)
    }

    /** Second bank capture (v3.14): the cabin bank's Smart Battery
     *  Sense, heard only when the phone is in range — walk-past
     *  capture. Every new advertisement (deduped on the readout
     *  counter, like the home path) is logged raw with its
     *  timestamp, and decoded on the phone when the cabin key is
     *  seated. Rows are tagged second bank and ride their own queue;
     *  nothing here touches the home bank's history, chart, or
     *  battery alert. Stored-trends history on the device itself is
     *  VictronConnect-only (no third-party pull exists), so these
     *  in-range live readings are what the house gets. */
    /** Byte-reverses a colon-form MAC (VictronConnect's display
     *  convention versus the radio's address). */
    private fun reverseMac(mac: String): String =
        mac.split(":").reversed().joinToString(":")

    private fun logCabin(result: ScanResult) {
        if (cabinCount < 0) cabinCount = store.cabinTotal()
        val now = System.currentTimeMillis()
        val mac = result.device?.address ?: return
        // Self-healing seating (v3.20): if the match came through
        // the byte-reversal hedge, the radio has just proven the
        // true address — rewrite the stored entry to it, so the
        // seating stands on evidence from here on.
        val stored = store.cabinMac()
        if (stored.isNotEmpty() && !mac.equals(stored, ignoreCase = true)) {
            store.setCabinMac(mac)
        }
        val data = result.scanRecord
            ?.getManufacturerSpecificData(VICTRON_COMPANY_ID)
        val iv = if (data != null && data.size > 6) {
            data[5].toInt() and 0xFF or ((data[6].toInt() and 0xFF) shl 8)
        } else {
            -1
        }
        if (iv != -1 && iv == lastCabinIv) return
        lastCabinIv = iv
        val row = JSONObject()
            .put("kind", "victron-cabin")
            .put("ts", LocalDateTime.now().format(heaterFmt))
            .put("mac", mac)
            .put("tag", "second bank")
            .put("rssi", result.rssi)
            .put("src", "phone-ble")
        if (data != null) row.put("data_hex", toHex(data))
        val key = store.cabinKeyBytes()
        if (key != null && data != null) {
            val (reading, _) = VictronDecoder.decodeWithReason(data, key)
            if (reading != null) {
                row.put("volts", reading.volts)
                row.put("temp_c", reading.tempC)
                row.put("decode", "confirmed")
                store.saveCabinLatest(
                    JSONObject()
                        .put("volts", reading.volts)
                        .put("temp_c", reading.tempC)
                        .put("t", now)
                )
            }
        }
        store.logCabin(row.toString())
        cabinCount++
        store.cabinNote(cabinCount, now)
    }

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            // Family isolation (v3.21): each family's handling is
            // wrapped on its own, so a failure inside one can never
            // abort the families behind it in this callback. The
            // 2026-12-21 defect — TempPro and Victron streams dead
            // from 10:25 while the heater stream ran on — is the
            // shape this removes whatever its inner cause was; the
            // error is counted and named on the Inner workings
            // screen instead of vanishing.
            try {
                stats.advSeen()
            } catch (e: Exception) {
                return
            }
            // The Tracker tab's table (v3.29): every advertiser
            // the always-on scan hears is noted into the shared
            // registry, in its own wrap so the tracker can never
            // disturb the families below.
            try {
                val rec = result.scanRecord
                val nm = try {
                    rec?.deviceName ?: result.device?.name
                } catch (e: Exception) {
                    null
                }
                var comp = -1
                val msd = rec?.manufacturerSpecificData
                if (msd != null && msd.size() > 0) comp = msd.keyAt(0)
                val hex = rec?.bytes?.let {
                    TrafficRegistry.toHex(it)
                } ?: ""
                val whenText = java.text.SimpleDateFormat(
                    "HH:mm:ss", java.util.Locale.US
                ).format(java.util.Date())
                TrafficRegistry.note(
                    result.device.address, result.rssi, nm,
                    comp, hex, whenText
                )
                // The sightings upload (v3.30): a device's first
                // sighting queues a row at once; while it stays
                // in range its row refreshes every 10 minutes
                // rather than per advertisement; a device silent
                // over 2 minutes has left, and its return queues
                // as a fresh sighting.
                val addr = result.device.address
                val nowMs = System.currentTimeMillis()
                val lastSeen = sightingSeenMs[addr] ?: 0L
                val lastPost = sightingPostMs[addr] ?: 0L
                val returned = lastSeen > 0 && nowMs - lastSeen > 120_000
                if (lastPost == 0L || returned ||
                    nowMs - lastPost >= 600_000
                ) {
                    val row = org.json.JSONObject()
                    row.put("kind", "ble-sighting")
                    row.put(
                        "ts",
                        heaterFmt.format(java.time.LocalDateTime.now())
                    )
                    row.put("src", "phone-" + store.phoneId())
                    row.put("mac", addr)
                    row.put("name", nm ?: org.json.JSONObject.NULL)
                    row.put("rssi", result.rssi)
                    store.logSighting(row.toString())
                    // The local store holds the row from the
                    // same moment (v3.31): the phone reads its
                    // own sightings by default, upload or no
                    // upload.
                    store.mergeSightings(listOf(row.toString()))
                    stats.sightingQueued()
                    sightingPostMs[addr] = nowMs
                }
                sightingSeenMs[addr] = nowMs
                if (sightingSeenMs.size > 500) {
                    val cutoff = nowMs - 3_600_000
                    for (k in sightingSeenMs.keys) {
                        if ((sightingSeenMs[k] ?: 0L) < cutoff) {
                            sightingSeenMs.remove(k)
                            sightingPostMs.remove(k)
                        }
                    }
                }
            } catch (e: Exception) {
                // The tracker is a passenger; the scan rides on.
            }
            val heard = result.device?.address
            if (heard != null && heard.equals(HEATER_MAC, ignoreCase = true)) {
                try {
                    logHeater(result)
                } catch (e: Exception) {
                    stats.callbackError("heater", e)
                }
                return
            }
            try {
                dispatchRest(result, heard)
            } catch (e: Exception) {
                stats.callbackError("scan", e)
            }
        }
    }

    /** Everything after the heater branch: TempPro, cabin, and
     *  the home Victron decode, in that order. Split out of the
     *  callback in v3.21 so the callback itself can isolate it. */
    private fun dispatchRest(result: ScanResult, heard: String?) {
            if (isTempPro(result)) {
                logTempPro(result)
                return
            }
            // The truck's presence signature (v3.29): a sighting
            // of its Bluetooth address is counted like a sensor
            // family's and nothing more is read from it — heard
            // reads as truck present, beside the Android Auto
            // link state the ACL receiver keeps.
            val truckMac = store.truckMac()
            if (truckMac.isNotEmpty() && heard != null &&
                heard.equals(truckMac, ignoreCase = true)
            ) {
                if (truckCount < 0) truckCount = store.truckTotal()
                truckCount++
                store.truckNote(
                    truckCount, System.currentTimeMillis()
                )
                return
            }
            val cabinMac = store.cabinMac()
            if (cabinMac.isNotEmpty() && heard != null &&
                (heard.equals(cabinMac, ignoreCase = true) ||
                    heard.equals(reverseMac(cabinMac), ignoreCase = true))
            ) {
                // The stored address is radio order (the save
                // converts VictronConnect's byte-reversed display).
                // The reversal is matched too, as a hedge: if this
                // unit's convention ever differed, capture proceeds
                // either way and the row records the address the
                // radio actually presented.
                logCabin(result)
                return
            }
            val data = result.scanRecord?.getManufacturerSpecificData(VICTRON_COMPANY_ID)
            if (data != null) stats.advVictron(result.rssi)
            val address = result.device?.address ?: return
            if (!address.equals(store.homeMac(), ignoreCase = true)) return
            if (data == null) return
            val key = store.keyBytes()
            if (key == null) {
                stats.decodeFail("no key saved on this phone")
                return
            }
            val iv = if (data.size > 6) data[5].toInt() and 0xFF or
                ((data[6].toInt() and 0xFF) shl 8) else -1
            if (iv == lastIv) return
            val (reading, reason) = VictronDecoder.decodeWithReason(data, key)
            if (reading == null) {
                // The sensor also broadcasts a second packet family
                // (seen firsthand 2026-12-19: lengths 27 and 16,
                // prefix byte 0x99, readout byte 53) that is not an
                // instant readout at all. Its byte 7 is not a key
                // check byte, so counting it as a decode failure
                // buried the real failure count. Decode is still
                // attempted on every packet, exactly as before;
                // only the bookkeeping splits.
                if (isReadoutEnvelope(data)) {
                    stats.decodeFail(reason ?: "decode failed")
                } else {
                    stats.otherPacket()
                }
                return
            }
            stats.decodeOk(reading)
            lastIv = iv
            pending = reading
    }

    /**
     * The Smart Battery Sense instant-readout envelope, from the
     * reference parser's container layout and the 2026-12-19
     * capture: model 0xA3A4 or 0xA3A5, readout type 2. Used only to
     * classify failures for the counters, never to gate a decode.
     */
    private fun isReadoutEnvelope(data: ByteArray): Boolean {
        if (data.size < 8) return false
        val model = (data[2].toInt() and 0xFF) or ((data[3].toInt() and 0xFF) shl 8)
        val readout = data[4].toInt() and 0xFF
        return (model == 0xA3A4 || model == 0xA3A5) && readout == 2
    }

    /** Android Auto link watch (v3.29): the framework's ACL
     *  connection broadcasts are what Android lets a plain app
     *  read of a Bluetooth link's state — no car library needed.
     *  Only the truck's address is recorded; every other device
     *  is ignored. */
    private val aclReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            try {
                val dev = intent.getParcelableExtra<BluetoothDevice>(
                    BluetoothDevice.EXTRA_DEVICE
                ) ?: return
                val addr = dev.address ?: return
                val tm = store.truckMac()
                if (tm.isEmpty() || !addr.equals(tm, true)) return
                val up = intent.action ==
                    BluetoothDevice.ACTION_ACL_CONNECTED
                store.setTruckLink(up, System.currentTimeMillis())
            } catch (e: Exception) {
                // A missed link change leaves the last state
                // standing; the sightings carry the signature.
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        Config.init(this)
        store = Store(this)
        stats = Stats(this)
        try {
            val filter = IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            }
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                registerReceiver(
                    aclReceiver, filter, Context.RECEIVER_NOT_EXPORTED
                )
            } else {
                registerReceiver(aclReceiver, filter)
            }
        } catch (e: Exception) {
            // The link watch is corroboration; the sightings stand
            // without it.
        }
        val bt = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        scanner = bt.adapter?.bluetoothLeScanner
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Battery tracker", NotificationManager.IMPORTANCE_LOW)
        )
        // Wake-up grade, not a quiet notification: high importance,
        // the alarm sound on the alarm stream, vibration. Created
        // once; Android keeps the first-created channel settings.
        val alertChannel = NotificationChannel(
            ALERT_CHANNEL, "Battery low alert",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 800, 400, 800, 400, 800)
        }
        nm.createNotificationChannel(alertChannel)
    }

    /** Runs the low-battery alert state machine on a fresh reading.
     *  At or below the trigger: sound at once on the crossing, then
     *  re-sound on the repeat cadence while readings stay at or
     *  below the trigger. At or above the clear line: cancel and
     *  disarm. Between the two (the hysteresis band): nothing
     *  changes, exactly like the server-side email alert. */
    private fun evaluateBatteryAlert(volts: Double, now: Long) {
        val nm = getSystemService(NotificationManager::class.java)
        if (volts <= ALERT_TRIGGER_V) {
            val due = !store.batteryAlertActive() ||
                now - store.batteryAlertLastMs() >= ALERT_REPEAT_MS
            if (due) {
                fireBatteryAlert(volts)
                store.setBatteryAlert(true, now)
            }
        } else if (volts >= ALERT_CLEAR_V) {
            if (store.batteryAlertActive()) {
                nm.cancel(ALERT_NOTIFICATION_ID)
                store.setBatteryAlert(false, store.batteryAlertLastMs())
            }
        }
    }

    private fun fireBatteryAlert(volts: Double) {
        val intent = Intent(this, AlertActivity::class.java).apply {
            putExtra(AlertActivity.EXTRA_VOLTS, volts)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        val pending = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        // FLAG_INSISTENT loops the alarm sound until the user dismisses
        // it; the full-screen intent turns the screen on and shows
        // the alert over the lock screen where Android permits it.
        val alert = Notification.Builder(this, ALERT_CHANNEL)
            .setContentTitle("Battery low: %.2f V".format(volts))
            .setContentText(
                "At or below the 24.5 V alert line. Clears at 24.7 V."
            )
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setCategory(Notification.CATEGORY_ALARM)
            .setContentIntent(pending)
            .setFullScreenIntent(pending, true)
            .setAutoCancel(true)
            .build()
        alert.flags = alert.flags or Notification.FLAG_INSISTENT
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(ALERT_NOTIFICATION_ID, alert)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // First-run guard (v3.41, the 2026-12-23 crash):
        // the manifest declares the connectedDevice
        // foreground type, and on Android 14+ the system
        // enforces that type's prerequisite permission —
        // BLUETOOTH_CONNECT — at startForeground, throwing
        // SecurityException when it is not granted. Under
        // the old package the permission had been granted
        // long ago, so this never fired; on a fresh install
        // under com.homesteadhelper nothing is granted yet, the
        // throw landed on this first line uncaught, and the
        // process died on every open. A refused foreground
        // start is now a recorded refusal, never a crash:
        // the Sensor tab's state line already renders the
        // start_error keys as CANNOT START with the reason.
        try {
            startForeground(1, notification(shadeText()))
        } catch (e: Exception) {
            val why = "start refused: " +
                (e.message ?: e.javaClass.simpleName)
            getSharedPreferences("stats", Context.MODE_PRIVATE)
                .edit()
                .putString("start_error", why)
                .putLong("start_error_ms", System.currentTimeMillis())
                .apply()
            stopSelf()
            return START_NOT_STICKY
        }
        store.setTrackingDesired(true)
        // Arm the resurrection watchdog (v3.38): while the
        // service lives it re-arms the chain, and the chain
        // is what brings the service back when it dies.
        WatchdogReceiver.arm(this)
        // Arm the brain-wake chain (v3.51): an
        // allow-while-idle alarm that pokes a cycle when
        // Doze has frozen the Handler chain, so the heater
        // brain keeps its cadence while the phone sleeps.
        BrainWakeReceiver.arm(this)
        // A brain-wake poke on a live service whose chain
        // has gone stale: run one cycle now. (On a stopped
        // service the start below posts the first cycle
        // anyway; on a healthy chain the receiver never
        // sends this.)
        if (intent?.action == ACTION_BRAIN_WAKE && running) {
            handler.post(cycle)
        }
        // Heartbeat at life, not at readings (v3.28): the stamp
        // lands the moment the service starts and again every
        // cycle, so the Sensor tab's state line can tell STARTING
        // from ON from STOPPED within seconds. Under v3.25 the
        // stamp waited for a completed home reading, and a
        // successful Start tap read as TRACKING STOPPED for
        // minutes — a button that appeared to do nothing.
        stats.stampAlive(System.currentTimeMillis())
        // House seat fetch (v3.23): pull the cabin sensor's seat
        // from the house config route, best effort, every start.
        Thread { Uploader.fetchHouseSeat(store) }.start()
        if (!running) {
            running = true
            stats.setTracking(true)
            handler.post(cycle)
        }
        return START_STICKY
    }

    private fun notification(text: String): Notification =
        Notification.Builder(this, CHANNEL)
            .setContentTitle("Homestead Helper")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(true)
            .build()

    private fun shadeAgeText(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return when {
            s < 90 -> "$s s"
            s < 5400 -> "${s / 60} min"
            else -> "${s / 3600} h"
        }
    }

    /** The heater's compact shade code (the user's spec,
     *  2026-12-23): 0 when off; the level number itself when
     *  on at a set level (the unit's own read-back number,
     *  1–10 — no rescaling); A+ in automatic (temperature
     *  mode) while running, A− in automatic while off; V in
     *  ventilation; the fault code (E02) in error. Null when
     *  no read fresh enough to state exists — the card then
     *  carries no heater segment rather than a stale one.
     *  Sources: this phone's own GATT read (≤5 min), else
     *  the house feed as parsed by the brain's tick
     *  (≤10 min). */
    private fun heaterShadeCode(): String? {
        var state: String? = null
        var mode: String? = null
        var set = -1
        val gMs = store.heaterGattLatestMs()
        val gJson = store.heaterGattLatest()
        if (gJson != null && gMs > 0 &&
            System.currentTimeMillis() - gMs <= 300_000L
        ) {
            try {
                val o = org.json.JSONObject(gJson)
                state = o.optString("state", "")
                mode = o.optString("mode", "")
                set = o.optInt("setpoint", -1)
            } catch (e: Exception) {
                // Unreadable saved read; the feed stands in.
            }
        }
        if (state == null) {
            val fMs = store.heaterFeedMs()
            if (fMs > 0 && System.currentTimeMillis() - fMs <= 600_000L) {
                state = store.heaterFeedState()
                mode = store.heaterFeedMode()
                set = store.heaterFeedSetpoint()
            }
        }
        val st = state ?: return null
        val md = mode ?: return null
        return when {
            st.startsWith("error") ->
                Regex("E\\d+").find(st)?.value ?: "E"
            md == "off" || st.startsWith("off") ||
                st.startsWith("turning off") -> "0"
            md == "level" -> if (set in 1..10) set.toString() else "0"
            md == "temperature" ->
                if (st.startsWith("heating")) "A+" else "A−"
            md == "ventilation" -> "V"
            else -> null
        }
    }

    /** The shade card's one line (the user's spec, 2026-12-23):
     *  the main bank's latest valid reading — voltage and
     *  temperature in Fahrenheit — plus the heater code.
     *  The reading is the newest decoded history entry; its
     *  age rides the line when it is over two minutes old,
     *  and past ten minutes the line leads with STALE, so
     *  an old read never poses as the current one. */
    private fun shadeText(): String {
        val now = System.currentTimeMillis()
        val sb = StringBuilder()
        val last = store.history().lastOrNull()
        if (last == null) {
            sb.append("No battery reading yet")
        } else {
            var ageMs = -1L
            try {
                val parsed = java.text.SimpleDateFormat(
                    "yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US
                ).parse(last.first)
                if (parsed != null) ageMs = now - parsed.time
            } catch (e: Exception) {
                // Age unknown; the value still shows, unaged
                // claims are avoided by the STALE rule below
                // only when the age is known.
            }
            if (ageMs > 600_000L) sb.append("STALE · ")
            sb.append(
                String.format(
                    "%.2f V · %.0f°F",
                    last.second, last.third * 9.0 / 5.0 + 32.0
                )
            )
            if (ageMs > 120_000L) {
                sb.append(" · read " + shadeAgeText(ageMs) + " ago")
            }
        }
        val code = heaterShadeCode()
        if (code != null) sb.append(" · Heater $code")
        return sb.toString()
    }

    // The cycle's wake lock (v3.51): held from a cycle's
    // start through its scan window, its uploads, and the
    // heater brain tick that ends it, so work that starts
    // while the phone sleeps finishes instead of freezing
    // mid-step — a GATT session suspended mid-poll was one
    // face of the sleep failure. Acquired with a timeout
    // so a missed release can never hold the phone awake.
    @Volatile
    private var cycleWakeLock: android.os.PowerManager.WakeLock? = null

    private fun acquireCycleWake() {
        try {
            val pm = getSystemService(
                android.os.PowerManager::class.java
            )
            val lock = pm.newWakeLock(
                android.os.PowerManager.PARTIAL_WAKE_LOCK,
                "homestead:cycle"
            )
            lock.setReferenceCounted(false)
            lock.acquire(180_000L)
            cycleWakeLock = lock
        } catch (e: Exception) {
            // No lock is a degraded cycle, not a dead one.
        }
    }

    private fun releaseCycleWake() {
        try {
            cycleWakeLock?.let { if (it.isHeld) it.release() }
        } catch (e: Exception) {
            // Release is best-effort; the acquire timeout
            // is the backstop.
        }
        cycleWakeLock = null
    }

    private val cycle = object : Runnable {
        override fun run() {
            if (!running) return
            acquireCycleWake()
            stats.stampAlive(System.currentTimeMillis())
            startScan()
            handler.postDelayed({
                stopScan()
                finishCycle()
                if (running) handler.postDelayed(this, CYCLE_MS - SCAN_MS)
            }, SCAN_MS)
        }
    }

    private fun startScan() {
        pending = null
        try {
            // NO scan filters (v3.20, the 2026-12-21 background
            // defect): with a filter list attached, the Bluetooth
            // controller offloads matching and — with the screen
            // off — delivered ONLY the heater's packets (its UUID
            // and company filters) for six hours, while the Victron
            // sensors and both TempPros, advertising in the same
            // room, never reached the callback at all. The streams
            // had run fine all morning in active use and stopped
            // together at 10:25; the heater stream never paused.
            // An unfiltered scan leaves nothing for the controller
            // to select by: every advertisement reaches the
            // callback, which already ignores everything it does
            // not log. The cost is more scan wakeups while
            // tracking runs — accepted, as it was in the capture
            // phase; a sensor that cannot be heard is costlier.
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
                .build()
            scanner?.startScan(null, settings, callback)
        } catch (e: SecurityException) {
            store.setStatus("Bluetooth permission missing.")
        }
    }

    private fun stopScan() {
        try {
            scanner?.stopScan(callback)
        } catch (e: Exception) {
            // Scanner already stopped or Bluetooth off; next cycle retries.
        }
    }

    private fun finishCycle() {
        val reading = pending
        val now = System.currentTimeMillis()
        // Service heartbeat (v3.25): stamped every cycle, so the
        // Sensor screen's state line can tell a live service from
        // a stale tracking flag. The 2026-12-21 defect's last
        // disguise was exactly that flag: an update killed the
        // service at 10:25, onDestroy never ran, and the flag
        // went on saying ON for six hours while the phone heard
        // nothing at all.
        stats.stampAlive(now)
        if (reading != null && now - lastLoggedMs >= CYCLE_MS - 5_000) {
            store.enqueue(reading.volts, reading.tempC)
            store.addHistory(reading.volts, reading.tempC)
            lastLoggedMs = now
            store.setStatus(
                String.format(
                    "Last reading %.2f V, %.0f °F; %d queued.",
                    reading.volts, reading.tempC * 9.0 / 5.0 + 32.0,
                    store.queueSize()
                )
            )
        }
        // The wake-up alert judges every fresh reading, not only
        // the ones the once-a-minute log cadence keeps.
        if (reading != null) evaluateBatteryAlert(reading.volts, now)
        // Uploads batch on a 5-minute cadence (the user's order,
        // 2026-12-18): readings keep queueing every cycle, but the
        // send fires only when 5 minutes have passed since the last
        // attempt. A failed send leaves the queue untouched, so the
        // next attempt carries the whole backlog.
        drainUploads(now, false)
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(1, notification(shadeText()))
        // The home-screen widget (v3.62): a fresh render
        // rides the collection cycle, throttled inside.
        WidgetUpdater.maybeUpdate(applicationContext, store)
        // The phone heater brain (v3.33): one tick per cycle,
        // on its own thread. It executes any manual command
        // queued from the Heater tab, and — when the house
        // feed's heater state has gone stale, the the desktop logger
        // asleep — reads the heater itself and runs the user's
        // control rules from this phone.
        if (heaterTickRunning.compareAndSet(false, true)) {
            val appCtx = applicationContext
            Thread {
                try {
                    val acted = HeaterBrain.tick(appCtx, store)
                    // A tick that sent frames posts control
                    // and lease rows the other controller
                    // arbitrates by (v3.52): drain them now,
                    // not at the next five-minute cadence, so
                    // a claim reaches the server in seconds.
                    if (acted) {
                        drainUploads(
                            System.currentTimeMillis(), true
                        )
                    }
                } catch (e: Exception) {
                    // The tick guards itself; this is the belt
                    // over its suspenders.
                } finally {
                    heaterTickRunning.set(false)
                    releaseCycleWake()
                }
            }.start()
        } else {
            releaseCycleWake()
        }
    }

    /** The upload drain, extracted from finishCycle
     *  (v3.52) so a heater-brain tick that acted can flush
     *  its rows immediately. The cadence gate applies only
     *  to the unforced road; a forced drain still respects
     *  the queues-clear-only-on-acceptance rule inside
     *  every Uploader call. */
    private fun drainUploads(now: Long, force: Boolean) {
        if (!force && now - lastUploadAttemptMs < 300_000L) return
        val lines = store.queued()
        if (lines.isEmpty() && store.heaterQueueSize() == 0 &&
            store.tempProQueueSize() == 0
        ) {
            return
        }
        lastUploadAttemptMs = now
        Thread {
            var note = ""
            if (lines.isNotEmpty()) {
                stats.uploadAttempt()
                val ok = Uploader.upload(lines)
                stats.uploadResult(ok, lines.size)
                if (ok) {
                    // Drop exactly what was sent (2026-12-30
                    // safety batch): readings appended during
                    // the upload stay queued for the next drain.
                    store.dropQueued(lines.size)
                    note = "Uploaded ${lines.size} reading(s)."
                }
            }
            val heaterSent = Uploader.uploadHeater(store)
            if (heaterSent > 0) {
                note = (note + " Sent $heaterSent heater packet(s); " +
                    "${store.heaterQueueSize()} still queued.").trim()
            }
            Uploader.uploadPolicy(store)
            Uploader.uploadCabin(store)
            Uploader.uploadHeaterStatus(store)
            Uploader.uploadHeaterControl(store)
            Uploader.uploadHeaterLoopState(store)
            val sightingSent = Uploader.uploadSightings(store)
            if (sightingSent > 0) stats.sightingSent(sightingSent)
            Uploader.pullSightings(store, stats)
            Uploader.uploadDiag(store, stats)
            val tempProSent = Uploader.uploadTempPro(store)
            if (tempProSent > 0) {
                note = (note + " Sent $tempProSent TempPro packet(s); " +
                    "${store.tempProQueueSize()} still queued.").trim()
            }
            if (note.isNotEmpty()) store.setStatus(note)
        }.start()
    }

    override fun onDestroy() {
        running = false
        if (::stats.isInitialized) stats.setTracking(false)
        try {
            unregisterReceiver(aclReceiver)
        } catch (e: Exception) {
            // Already unregistered; nothing to undo.
        }
        handler.removeCallbacksAndMessages(null)
        stopScan()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
