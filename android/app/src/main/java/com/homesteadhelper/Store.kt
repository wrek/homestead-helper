package com.homesteadhelper

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** The advertisement key (phone-only storage) and the offline
 *  reading queue. The key never leaves the phone: it is used only
 *  to decrypt advertisements locally. */
class Store(context: Context) {
    private companion object {
        // The home bank sensor's address (the same value as
        // BleService.MAC; kept here so the key store can route it).
        val HOME_MAC: String get() = Config.homeVictronMac()
    }

    private val prefs = context.getSharedPreferences("cfg", Context.MODE_PRIVATE)
    private val queueFile = File(context.filesDir, "queue.jsonl")
    private val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")

    fun keyHex(): String = prefs.getString("key_hex", "") ?: ""

    fun setKeyHex(hex: String) {
        prefs.edit().putString("key_hex", hex.trim()).apply()
    }

    fun keyBytes(): ByteArray? = VictronDecoder.hexToBytes(keyHex())

    @Synchronized
    fun enqueue(volts: Double, tempC: Double) {
        val row = JSONObject()
            .put("ts", LocalDateTime.now().format(fmt))
            .put("v", volts)
            .put("tc", tempC)
        queueFile.appendText(row.toString() + "\n")
    }

    @Synchronized
    fun queued(): List<String> =
        if (queueFile.exists()) queueFile.readLines().filter { it.isNotBlank() }
        else emptyList()

    @Synchronized
    fun clearQueue() {
        queueFile.delete()
    }

    /** Drop exactly the first n queued readings (2026-12-30,
     *  the user's safety batch, Everyman item 4): the battery
     *  queue's drain used to delete the whole file on a
     *  successful upload, losing readings appended while
     *  the upload was in flight. This is the drop-exactly-n
     *  pattern the heater/TempPro/cabin queues already use:
     *  what was sent is dropped, what arrived since stays. */
    @Synchronized
    fun dropQueued(n: Int) {
        if (!queueFile.exists()) return
        val rest = queueFile.readLines().filter { it.isNotBlank() }.drop(n)
        if (rest.isEmpty()) queueFile.delete()
        else queueFile.writeText(rest.joinToString("\n") + "\n")
    }

    @Synchronized
    fun queueSize(): Int = queued().size

    private val historyFile = File(context.filesDir, "history.jsonl")

    /** The app's own reading history for the Sensor chart. Written
     *  by the service beside each enqueue; capped at 240 rows. */
    @Synchronized
    fun addHistory(volts: Double, tempC: Double) {
        val row = JSONObject()
            .put("ts", LocalDateTime.now().format(fmt))
            .put("v", volts)
            .put("tc", tempC)
        historyFile.appendText(row.toString() + "\n")
        val lines = historyFile.readLines().filter { it.isNotBlank() }
        if (lines.size > 240) {
            historyFile.writeText(lines.takeLast(240).joinToString("\n") + "\n")
        }
    }

    @Synchronized
    fun history(): List<Triple<String, Double, Double>> {
        if (!historyFile.exists()) return emptyList()
        return historyFile.readLines().filter { it.isNotBlank() }.mapNotNull { line ->
            try {
                val o = JSONObject(line)
                Triple(o.getString("ts"), o.getDouble("v"), o.getDouble("tc"))
            } catch (e: Exception) {
                null
            }
        }
    }

    private val heaterFile = File(context.filesDir, "heater.jsonl")

    /** Raw diesel-heater advertisement log (v3.5): every packet the
     *  service hears from the heater, unfiltered and undecoded, one
     *  JSON object per line. Drained to the house on the same upload
     *  road as the battery readings, in chunks, dropped only after
     *  the house accepts them. */
    @Synchronized
    fun logHeater(line: String) {
        heaterFile.appendText(line + "\n")
    }

    @Synchronized
    fun heaterQueued(limit: Int): List<String> =
        if (heaterFile.exists()) heaterFile.readLines()
            .filter { it.isNotBlank() }.take(limit)
        else emptyList()

    @Synchronized
    fun heaterDrop(n: Int) {
        if (!heaterFile.exists()) return
        val rest = heaterFile.readLines().filter { it.isNotBlank() }.drop(n)
        if (rest.isEmpty()) heaterFile.delete()
        else heaterFile.writeText(rest.joinToString("\n") + "\n")
    }

    @Synchronized
    fun heaterQueueSize(): Int =
        if (heaterFile.exists()) heaterFile.readLines().count { it.isNotBlank() }
        else 0

    fun heaterNote(total: Long, lastMs: Long) {
        prefs.edit().putLong("heater_total", total)
            .putLong("heater_last_ms", lastMs).apply()
    }

    fun heaterTotal(): Long = prefs.getLong("heater_total", 0)

    fun heaterLastMs(): Long = prefs.getLong("heater_last_ms", 0)

    /** Brain GATT session outcomes (v3.79): the
     *  morning's session failures left no server-side
     *  trace — the error strings lived only in the
     *  seat's overwritten row — so the brain now
     *  counts its sessions here and the diag row
     *  carries the counters and the last error,
     *  making the next failure provable from the
     *  logs instead of reconstructed. */
    fun noteGattOutcome(ok: Boolean, error: String?, nowMs: Long) {
        val e = prefs.edit()
        if (ok) {
            e.putLong("gatt_ok", prefs.getLong("gatt_ok", 0) + 1)
        } else {
            e.putLong("gatt_fail", prefs.getLong("gatt_fail", 0) + 1)
        }
        e.putString("gatt_last_error", error ?: "")
        e.putLong("gatt_last_ms", nowMs)
        e.apply()
    }

    fun gattOk(): Long = prefs.getLong("gatt_ok", 0)
    fun gattFail(): Long = prefs.getLong("gatt_fail", 0)
    fun gattLastError(): String = prefs.getString("gatt_last_error", "") ?: ""
    fun gattLastMs(): Long = prefs.getLong("gatt_last_ms", 0)

    private val tempProFile = File(context.filesDir, "temppro.jsonl")

    /** Raw TempPro sensor advertisement log (v3.6, capture phase):
     *  every candidate packet whole and undecoded, one JSON object
     *  per line, on the same upload road as the heater log. The
     *  decoder is built later from what these bytes do across
     *  changing readings; nothing is pre-decoded here. */
    @Synchronized
    fun logTempPro(line: String) {
        tempProFile.appendText(line + "\n")
    }

    @Synchronized
    fun tempProQueued(limit: Int): List<String> =
        if (tempProFile.exists()) tempProFile.readLines()
            .filter { it.isNotBlank() }.take(limit)
        else emptyList()

    @Synchronized
    fun tempProDrop(n: Int) {
        if (!tempProFile.exists()) return
        val rest = tempProFile.readLines().filter { it.isNotBlank() }.drop(n)
        if (rest.isEmpty()) tempProFile.delete()
        else tempProFile.writeText(rest.joinToString("\n") + "\n")
    }

    @Synchronized
    fun tempProQueueSize(): Int =
        if (tempProFile.exists()) tempProFile.readLines().count { it.isNotBlank() }
        else 0

    fun tempProNote(total: Long, lastMs: Long) {
        prefs.edit().putLong("temppro_total", total)
            .putLong("temppro_last_ms", lastMs).apply()
    }

    fun tempProTotal(): Long = prefs.getLong("temppro_total", 0)

    fun tempProLastMs(): Long = prefs.getLong("temppro_last_ms", 0)

    /** Latest decoded TempPro reading per sensor MAC (v3.10), as a
     *  JSON object keyed by MAC: {name, temp_c, temp_f, humidity,
     *  tail, t}. This is the phone-side decoded store the Sensors
     *  screen reads; the same decoded values ride the uploaded
     *  rows into the house store on the server. */
    fun saveTempProLatest(mac: String, entry: JSONObject) {
        val all = try {
            JSONObject(prefs.getString("temppro_latest", "{}") ?: "{}")
        } catch (e: Exception) {
            JSONObject()
        }
        all.put(mac, entry)
        prefs.edit().putString("temppro_latest", all.toString()).apply()
    }

    fun tempProLatest(): JSONObject = try {
        JSONObject(prefs.getString("temppro_latest", "{}") ?: "{}")
    } catch (e: Exception) {
        JSONObject()
    }

    // Second bank battery sensor (v3.14): a second Victron Smart
    // Battery Sense on the cabin bank, captured opportunistically —
    // its advertisements are logged whenever the phone is in range
    // (walk-past capture), decoded on the phone when its key is
    // seated, held in its own queue while offline, and pushed on
    // the normal upload cadence, tagged second bank. The home bank's
    // handling is untouched: separate MAC, separate key, separate
    // queue, and none of its readings enter the home history,
    // chart, or battery alert.
    private val cabinFile = File(context.filesDir, "cabin.jsonl")

    fun cabinMac(): String = prefs.getString("cabin_mac", "") ?: ""

    fun setCabinMac(mac: String) {
        prefs.edit().putString("cabin_mac", mac.trim().uppercase()).apply()
    }

    /** The truck's presence signature (v3.29, the user's ruling
     *  2026-12-21: the truck joins the fingerprint work). Its
     *  Bluetooth identity — address and name — is seated from
     *  the house config (the user's Bluetooth-tab screenshot is the
     *  source of record), never typed. Sightings are counted
     *  like a sensor family's, and the Android Auto link state
     *  (the framework's ACL connection broadcasts for this
     *  address) is kept beside them: heard or Auto-connected
     *  reads as truck present. */
    fun truckMac(): String = prefs.getString("truck_mac", "") ?: ""

    fun setTruckMac(mac: String) {
        prefs.edit().putString("truck_mac", mac.trim().uppercase()).apply()
    }

    fun truckName(): String = prefs.getString("truck_name", "") ?: ""

    fun setTruckName(name: String) {
        prefs.edit().putString("truck_name", name.trim()).apply()
    }

    fun truckNote(total: Long, lastMs: Long) {
        prefs.edit().putLong("truck_total", total)
            .putLong("truck_last_ms", lastMs).apply()
    }

    fun truckTotal(): Long = prefs.getLong("truck_total", 0)

    fun truckLastMs(): Long = prefs.getLong("truck_last_ms", 0)

    fun setTruckLink(up: Boolean, ms: Long) {
        prefs.edit().putBoolean("truck_link_up", up)
            .putLong("truck_link_ms", ms).apply()
    }

    fun truckLinkUp(): Boolean = prefs.getBoolean("truck_link_up", false)

    fun truckLinkMs(): Long = prefs.getLong("truck_link_ms", 0)

    /** The home sensor's address (v3.26): seated by the house
     *  config, defaulting to the standing address of record.
     *  The decode matcher and the key router both read this, so
     *  the house can re-seat the home identity without a build. */
    fun homeMac(): String =
        prefs.getString("home_mac", HOME_MAC) ?: HOME_MAC

    fun setHomeMac(mac: String) {
        prefs.edit().putString("home_mac", mac.trim().uppercase()).apply()
    }

    /** TempPro placement labels by MAC (v3.26), seated by the
     *  house config: {"MAC": "label"}. Empty until seated; the
     *  screens fall back to their standing labels. */
    fun tempProLabels(): Map<String, String> {
        val raw = prefs.getString("temppro_labels", "") ?: ""
        if (raw.isEmpty()) return emptyMap()
        return try {
            val o = org.json.JSONObject(raw)
            val out = mutableMapOf<String, String>()
            val keys = o.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                out[k] = o.getString(k)
            }
            out
        } catch (e: Exception) {
            emptyMap()
        }
    }

    fun setTempProLabels(labels: Map<String, String>) {
        val o = org.json.JSONObject()
        for ((k, v) in labels) o.put(k.uppercase(), v)
        prefs.edit().putString("temppro_labels", o.toString()).apply()
    }

    /** Whether tracking-desired was ever set (v3.26): a fresh
     *  install has never set it, and the first open treats that
     *  as desire — the app starts tracking on its own. An
     *  explicit Stop writes false, which is respected forever. */
    fun trackingDesiredEverSet(): Boolean =
        prefs.contains("tracking_desired")

    /** Tracking-desired (v3.21): set by the service every time it
     *  starts, cleared ONLY by the Stop tracking button. An app
     *  update kills the service without asking anyone; this flag
     *  is what lets the app bring tracking back on its own (the
     *  package-replaced receiver and the app's own opening both
     *  consult it), so a build install can never silently end
     *  tracking again. */
    fun trackingDesired(): Boolean =
        prefs.getBoolean("tracking_desired", false)

    fun setTrackingDesired(on: Boolean) {
        prefs.edit().putBoolean("tracking_desired", on).apply()
    }

    // Per-sensor key store (the user's storage ruling, 2026-12-21):
    // one key per sensor, matched by MAC address, each entry
    // stored beside the others and never overwriting one. The
    // home bank's original key_hex entry above is its home and is
    // never moved or rewritten by this store; keyFor routes the
    // home MAC to it.
    private fun sensorKeyMap(): JSONObject = try {
        JSONObject(prefs.getString("sensor_keys", "{}") ?: "{}")
    } catch (e: Exception) {
        JSONObject()
    }

    fun keyFor(mac: String): ByteArray? {
        if (mac.equals(homeMac(), ignoreCase = true)) return keyBytes()
        val hex = sensorKeyMap().optString(mac.uppercase(), "")
        return VictronDecoder.hexToBytes(hex)
    }

    fun setKeyFor(mac: String, hex: String) {
        if (mac.equals(homeMac(), ignoreCase = true)) {
            setKeyHex(hex)
            return
        }
        val map = sensorKeyMap()
        map.put(mac.uppercase(), hex.trim())
        prefs.edit().putString("sensor_keys", map.toString()).apply()
    }

    fun cabinKeyHex(): String {
        val mac = cabinMac()
        if (mac.isNotEmpty()) {
            val hex = sensorKeyMap().optString(mac.uppercase(), "")
            if (hex.isNotEmpty()) return hex
        }
        return prefs.getString("second_key_hex", "") ?: ""
    }

    fun setCabinKeyHex(hex: String) {
        val mac = cabinMac()
        if (mac.isNotEmpty()) {
            setKeyFor(mac, hex)
        } else {
            prefs.edit().putString("second_key_hex", hex.trim()).apply()
        }
    }

    fun cabinKeyBytes(): ByteArray? = VictronDecoder.hexToBytes(cabinKeyHex())

    // Scope note (the user, settled 2026-12-21 16:15 EST): no key
    // rides in the build. the user adds each sensor himself in
    // Settings, pasting its key from VictronConnect; the key seats
    // only in this on-device store. (An earlier build baked the
    // cabin key under a broader authorization; the settled scope
    // superseded it and the baking path is removed, not dormant.)

    @Synchronized
    fun logCabin(line: String) {
        cabinFile.appendText(line + "\n")
    }

    @Synchronized
    fun cabinQueued(limit: Int): List<String> =
        if (cabinFile.exists()) cabinFile.readLines()
            .filter { it.isNotBlank() }.take(limit)
        else emptyList()

    @Synchronized
    fun cabinDrop(n: Int) {
        if (!cabinFile.exists()) return
        val rest = cabinFile.readLines().filter { it.isNotBlank() }.drop(n)
        if (rest.isEmpty()) cabinFile.delete()
        else cabinFile.writeText(rest.joinToString("\n") + "\n")
    }

    @Synchronized
    fun cabinQueueSize(): Int =
        if (cabinFile.exists()) cabinFile.readLines().count { it.isNotBlank() }
        else 0

    // The heater GATT queues (v3.33, the phone heater brain):
    // decoded status rows the phone read off the heater itself
    // (kind "heater-state", src "phone-gatt"), control rows for
    // every frame the phone sends (kind "heater-control"), and
    // the phone brain's loop-state rows (kind "heater-loop-
    // state", src "phone-brain"). Same contract as every queue
    // here: lines leave only after the house accepts them.
    private val heaterStatusFile = File(context.filesDir, "heaterstatus.jsonl")
    private val heaterControlFile = File(context.filesDir, "heatercontrol.jsonl")
    private val heaterLoopStateFile = File(context.filesDir, "heaterloopstate.jsonl")

    private fun queueLog(file: File, line: String) {
        file.appendText(line + "\n")
    }

    private fun queueTake(file: File, limit: Int): List<String> =
        if (file.exists()) file.readLines()
            .filter { it.isNotBlank() }.take(limit)
        else emptyList()

    private fun queueDrop(file: File, n: Int) {
        if (!file.exists()) return
        val rest = file.readLines().filter { it.isNotBlank() }.drop(n)
        if (rest.isEmpty()) file.delete()
        else file.writeText(rest.joinToString("\n") + "\n")
    }

    private fun queueSize(file: File): Int =
        if (file.exists()) file.readLines().count { it.isNotBlank() } else 0

    @Synchronized fun logHeaterStatus(line: String) = queueLog(heaterStatusFile, line)
    @Synchronized fun heaterStatusQueued(limit: Int): List<String> = queueTake(heaterStatusFile, limit)
    @Synchronized fun heaterStatusDrop(n: Int) = queueDrop(heaterStatusFile, n)
    @Synchronized fun heaterStatusQueueSize(): Int = queueSize(heaterStatusFile)

    @Synchronized fun logHeaterControl(line: String) = queueLog(heaterControlFile, line)
    @Synchronized fun heaterControlQueued(limit: Int): List<String> = queueTake(heaterControlFile, limit)
    @Synchronized fun heaterControlDrop(n: Int) = queueDrop(heaterControlFile, n)
    @Synchronized fun heaterControlQueueSize(): Int = queueSize(heaterControlFile)

    @Synchronized fun logHeaterLoopState(line: String) = queueLog(heaterLoopStateFile, line)
    @Synchronized fun heaterLoopStateQueued(limit: Int): List<String> = queueTake(heaterLoopStateFile, limit)
    @Synchronized fun heaterLoopStateDrop(n: Int) = queueDrop(heaterLoopStateFile, n)
    @Synchronized fun heaterLoopStateQueueSize(): Int = queueSize(heaterLoopStateFile)

    /** The newest status this phone read off the heater itself
     *  over GATT (a JSON object in the poller's row shape). */
    fun saveHeaterGattLatest(json: String, ms: Long) {
        prefs.edit()
            .putString("heater_gatt_latest", json)
            .putLong("heater_gatt_latest_ms", ms)
            .apply()
    }

    fun heaterGattLatest(): String? = prefs.getString("heater_gatt_latest", null)
    fun heaterGattLatestMs(): Long = prefs.getLong("heater_gatt_latest_ms", 0)

    // The house feed's heater block as last parsed by the
    // brain's tick (v3.35): the shade notification's heater
    // code reads it when this phone has no fresh GATT read
    // of its own (the the desktop logger awake case).
    fun setHeaterFeedView(state: String, mode: String, setpoint: Int, ms: Long) {
        setHeaterFeedView(state, mode, setpoint, Double.NaN, ms)
    }

    /** v3.40: the seat also carries the case temperature
     *  and ms is the READ's own time (fetch time minus the
     *  feed's stated age), so a card reading the seat can
     *  show the read's true age. */
    fun setHeaterFeedView(state: String, mode: String, setpoint: Int,
                          caseF: Double, ms: Long) {
        prefs.edit()
            .putString("heater_feed_state", state)
            .putString("heater_feed_mode", mode)
            .putInt("heater_feed_setpoint", setpoint)
            .putFloat("heater_feed_case_f", caseF.toFloat())
            .putLong("heater_feed_ms", ms)
            .apply()
    }

    fun heaterFeedCaseF(): Double =
        prefs.getFloat("heater_feed_case_f", Float.NaN).toDouble()

    // House-feed seats for the Sensor face fallbacks
    // (v3.42): when this phone has not heard a sensor
    // itself, its card falls back to the house feed's
    // value with the read's own time, the way the heater
    // card already does — a card shows NO READING YET
    // only when neither the phone nor the house has one.
    // The policy seat carries the house's current policy
    // row whole; MainActivity also seats it as the
    // current policy when it is the newest, so the band
    // block, the editor, and the phone brain all run the
    // live band instead of this phone's last post.
    fun setFeedPolicy(json: String, ms: Long) {
        prefs.edit().putString("feed_policy", json)
            .putLong("feed_policy_ms", ms).apply()
    }
    fun feedPolicyJson(): String? = prefs.getString("feed_policy", null)
    fun feedPolicyMs(): Long = prefs.getLong("feed_policy_ms", 0)

    fun setFeedCabinAir(f: Double, ms: Long) {
        prefs.edit().putFloat("feed_cabin_air_f", f.toFloat())
            .putLong("feed_cabin_air_ms", ms).apply()
    }
    fun feedCabinAirF(): Double =
        prefs.getFloat("feed_cabin_air_f", Float.NaN).toDouble()
    fun feedCabinAirMs(): Long = prefs.getLong("feed_cabin_air_ms", 0)

    fun setFeedIbc(f: Double, ms: Long) {
        prefs.edit().putFloat("feed_ibc_f", f.toFloat())
            .putLong("feed_ibc_ms", ms).apply()
    }
    fun feedIbcF(): Double =
        prefs.getFloat("feed_ibc_f", Float.NaN).toDouble()
    fun feedIbcMs(): Long = prefs.getLong("feed_ibc_ms", 0)

    fun setFeedCabinBank(v: Double, f: Double, ms: Long) {
        prefs.edit().putFloat("feed_cabin_bank_v", v.toFloat())
            .putFloat("feed_cabin_bank_f", f.toFloat())
            .putLong("feed_cabin_bank_ms", ms).apply()
    }
    fun feedCabinBankV(): Double =
        prefs.getFloat("feed_cabin_bank_v", Float.NaN).toDouble()
    fun feedCabinBankF(): Double =
        prefs.getFloat("feed_cabin_bank_f", Float.NaN).toDouble()
    fun feedCabinBankMs(): Long = prefs.getLong("feed_cabin_bank_ms", 0)

    // Short per-series rings for the Sensor detail views
    // (v3.40): the phone holds no history for the cabin
    // bank, the TempPro placements, or the heater, so the
    // detail graphs chart what the phone itself has heard,
    // accumulated from install forward, capped at 180,
    // deduped by the reading's own timestamp.
    fun ringPush(key: String, tsMs: Long, value: Double) {
        if (tsMs <= 0 || value.isNaN()) return
        val arr = try {
            org.json.JSONArray(prefs.getString("ring_$key", "[]"))
        } catch (e: Exception) {
            org.json.JSONArray()
        }
        if (arr.length() > 0) {
            val last = arr.optJSONObject(arr.length() - 1)
            if (last != null && last.optLong("t") == tsMs) return
        }
        val o = org.json.JSONObject()
        o.put("t", tsMs)
        o.put("v", value)
        arr.put(o)
        while (arr.length() > 180) arr.remove(0)
        prefs.edit().putString("ring_$key", arr.toString()).apply()
    }

    fun ring(key: String): List<Pair<Long, Double>> {
        val out = mutableListOf<Pair<Long, Double>>()
        try {
            val arr = org.json.JSONArray(prefs.getString("ring_$key", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(o.optLong("t") to o.optDouble("v"))
            }
        } catch (e: Exception) {
        }
        return out
    }

    // The chosen face (v3.37): "cabin" (default) or
    // "daylight" — Design.kt holds the token sets.
    fun face(): String = prefs.getString("face", "cabin") ?: "cabin"

    fun setFace(face: String) {
        prefs.edit().putString("face", face).apply()
    }

    fun heaterFeedState(): String? = prefs.getString("heater_feed_state", null)
    fun heaterFeedMode(): String? = prefs.getString("heater_feed_mode", null)
    fun heaterFeedSetpoint(): Int = prefs.getInt("heater_feed_setpoint", -1)
    fun heaterFeedMs(): Long = prefs.getLong("heater_feed_ms", 0)

    /** A manual heater command queued from the Heater tab:
     *  {"action":"on"|"off"|"level","value":n,"ts":ms}. The
     *  service's heater tick executes it and clears the slot. */
    fun setHeaterCmdPending(json: String) {
        prefs.edit().putString("heater_cmd_pending", json).apply()
    }

    fun heaterCmdPending(): String? = prefs.getString("heater_cmd_pending", null)

    fun clearHeaterCmdPending() {
        prefs.edit().remove("heater_cmd_pending").apply()
    }

    /** The outcome line of the last manual command, written by
     *  the heater tick for the Heater tab to show verbatim. */
    fun setHeaterCmdResult(text: String, ms: Long) {
        prefs.edit()
            .putString("heater_cmd_result", text)
            .putLong("heater_cmd_result_ms", ms)
            .apply()
    }

    fun heaterCmdResult(): String? = prefs.getString("heater_cmd_result", null)
    fun heaterCmdResultMs(): Long = prefs.getLong("heater_cmd_result_ms", 0)

    /** The phone brain's working state (one JSON object): the
     *  last commanded setpoint and power, suspension, nudge and
     *  start-attempt bookkeeping, the pending ask. */
    fun brainState(): String? = prefs.getString("brain_state", null)

    fun setBrainState(json: String) {
        prefs.edit().putString("brain_state", json).apply()
    }

    /** Whether the phone brain stands suspended (v3.61):
     *  the Heater tab reads it to show the Resume button. */
    fun brainSuspended(): Boolean {
        val raw = brainState() ?: return false
        return try {
            org.json.JSONObject(raw).optBoolean("suspended", false)
        } catch (e: Exception) {
            false
        }
    }

    /** the user's one-tap road back to automatic (v3.61, his
     *  ruling 2026-12-25: "If the brain is enabled, it's
     *  in control. If I set a manual temp I am but I need
     *  an easy way to put it back on auto."): clears the
     *  suspension and sets the rebaseline flag, so on its
     *  next cycle the brain adopts the heater's standing
     *  state instead of judging the hand change again.
     *  The same clearing the policy-cycle release
     *  performs, from one tap on the Heater tab. The case
     *  ceiling is untouched by this: it is a standing law
     *  checked on every cycle, and a hot case re-trips
     *  and re-suspends on the spot. */
    fun resumeAutomaticControl() {
        val raw = brainState() ?: return
        try {
            val b = org.json.JSONObject(raw)
            b.put("suspended", false)
            b.remove("suspended_policy_ts")
            b.put("ceiling_notified", false)
            b.put("gave_up", false)
            b.put("start_attempts", 0)
            b.put("pending_restart", false)
            b.put("rebaseline", true)
            setBrainState(b.toString())
        } catch (e: Exception) {
            // Unreadable brain state; the brain's own
            // release roads remain.
        }
    }

    // The BLE sightings queue (v3.30): one row per sighting
    // event from the advertiser registry, drained to the house
    // store on the standing cadence. Same shape as the cabin
    // queue: lines leave only after the house accepts them.
    private val sightingFile = File(context.filesDir, "sightings.jsonl")

    @Synchronized
    fun logSighting(line: String) {
        sightingFile.appendText(line + "\n")
    }

    @Synchronized
    fun sightingQueued(limit: Int): List<String> =
        if (sightingFile.exists()) sightingFile.readLines()
            .filter { it.isNotBlank() }.take(limit)
        else emptyList()

    @Synchronized
    fun sightingDrop(n: Int) {
        if (!sightingFile.exists()) return
        val rest = sightingFile.readLines().filter { it.isNotBlank() }.drop(n)
        if (rest.isEmpty()) sightingFile.delete()
        else sightingFile.writeText(rest.joinToString("\n") + "\n")
    }

    @Synchronized
    fun sightingQueueSize(): Int =
        if (sightingFile.exists()) sightingFile.readLines().count { it.isNotBlank() }
        else 0

    // The durable local sightings store (v3.31): every sighting
    // row this phone knows — its own and, after sync, the other
    // phone's — persisted across restarts. Rows are immutable
    // events keyed by (src, mac, ts); the merge is a union, so
    // sync can never overwrite, only add. The Tracker tab reads
    // this store by default. Bounded: past 6000 rows the oldest
    // fall off, keeping the newest 5000.
    private val sightingStoreFile =
        File(context.filesDir, "sightings-store.jsonl")
    private var sightingKeys: MutableSet<String>? = null
    private var sightingCache: List<JSONObject>? = null

    private fun sightingKeyOf(o: JSONObject): String =
        o.optString("src") + "|" + o.optString("mac") + "|" +
            o.optString("ts")

    @Synchronized
    private fun sightingKeySet(): MutableSet<String> {
        sightingKeys?.let { return it }
        val s = HashSet<String>()
        if (sightingStoreFile.exists()) {
            for (line in sightingStoreFile.readLines()) {
                if (line.isBlank()) continue
                try {
                    s.add(sightingKeyOf(JSONObject(line)))
                } catch (e: Exception) {
                    // A torn line never blocks the store.
                }
            }
        }
        sightingKeys = s
        return s
    }

    /** Merge rows into the local store; returns how many were
     *  new. Own rows merge at queue time, pulled rows at sync. */
    @Synchronized
    fun mergeSightings(lines: List<String>): Int {
        val keys = sightingKeySet()
        val fresh = StringBuilder()
        var added = 0
        for (line in lines) {
            if (line.isBlank()) continue
            val o = try {
                JSONObject(line)
            } catch (e: Exception) {
                continue
            }
            if (keys.add(sightingKeyOf(o))) {
                fresh.append(line).append("\n")
                added++
            }
        }
        if (added > 0) {
            sightingStoreFile.appendText(fresh.toString())
            sightingCache = null
            pruneSightingStore()
        }
        return added
    }

    @Synchronized
    private fun pruneSightingStore() {
        if (!sightingStoreFile.exists()) return
        val lines = sightingStoreFile.readLines().filter { it.isNotBlank() }
        if (lines.size <= 6000) return
        val sorted = lines.sortedBy { line ->
            try {
                JSONObject(line).optString("ts")
            } catch (e: Exception) {
                ""
            }
        }
        val keep = sorted.takeLast(5000)
        sightingStoreFile.writeText(keep.joinToString("\n") + "\n")
        val s = HashSet<String>()
        for (line in keep) {
            try {
                s.add(sightingKeyOf(JSONObject(line)))
            } catch (e: Exception) {
                // A torn line never blocks the store.
            }
        }
        sightingKeys = s
        sightingCache = null
    }

    /** Every row in the local store, parsed once and cached
     *  until the next merge — the Tracker tab's default read. */
    @Synchronized
    fun localSightings(): List<JSONObject> {
        sightingCache?.let { return it }
        val out = mutableListOf<JSONObject>()
        if (sightingStoreFile.exists()) {
            for (line in sightingStoreFile.readLines()) {
                if (line.isBlank()) continue
                try {
                    out.add(JSONObject(line))
                } catch (e: Exception) {
                    // A torn line never blocks the store.
                }
            }
        }
        sightingCache = out
        return out
    }

    @Synchronized
    fun sightingStoreSize(): Int = localSightings().size

    /** The sync watermark: the newest timestamp this phone has
     *  merged from the server. Pulls ask for rows after it (with
     *  an overlap; the union merge makes re-reads harmless). */
    fun sightingWatermark(): String =
        prefs.getString("sighting_watermark", "") ?: ""

    fun setSightingWatermark(ts: String) {
        if (ts > sightingWatermark()) {
            prefs.edit().putString("sighting_watermark", ts).apply()
        }
    }

    /** The cursor-route position (v3.32): how many rows of
     *  the server's append-only sightings store this phone has
     *  merged. A cursor can never skip a late row stamped
     *  older than a timestamp watermark, which is why the
     *  house route is cursor-keyed. */
    fun sightingCursor(): Long = prefs.getLong("sighting_cursor", 0)

    fun setSightingCursor(n: Long) {
        prefs.edit().putLong("sighting_cursor", n).apply()
    }

    /** This phone's stable store identity (v3.30): generated
     *  once per install, so the user's and the second phone's phones post
     *  sightings under different sources with no setup on
     *  either. */
    fun phoneId(): String {
        var id = prefs.getString("phone_id", null)
        if (id.isNullOrEmpty()) {
            id = java.util.UUID.randomUUID().toString()
                .replace("-", "").substring(0, 8)
            prefs.edit().putString("phone_id", id).apply()
        }
        return id
    }

    fun cabinNote(total: Long, lastMs: Long) {
        prefs.edit().putLong("cabin_total", total)
            .putLong("cabin_last_ms", lastMs).apply()
    }

    fun cabinTotal(): Long = prefs.getLong("cabin_total", 0)

    fun cabinLastMs(): Long = prefs.getLong("cabin_last_ms", 0)

    fun saveCabinLatest(entry: JSONObject) {
        prefs.edit().putString("cabin_latest", entry.toString()).apply()
    }

    fun cabinLatest(): JSONObject? = try {
        prefs.getString("cabin_latest", null)?.let { JSONObject(it) }
    } catch (e: Exception) {
        null
    }

    /** Battery wake-up alert state (v3.7): whether the low-voltage
     *  alert is currently in its triggered state, and when it last
     *  sounded, for the re-alert cadence. Persisted so a service
     *  restart does not re-fire or forget an active alert. */
    // Heater policy (v3.13): the phone sets policy only; the loop
    // on the the desktop logger actuates. A policy is last-row-wins on the
    // server, so the phone keeps ONE pending row, retried until the
    // house accepts it, and remembers the last saved policy to
    // prefill the editor.
    fun savePolicyPending(json: String) {
        prefs.edit().putString("policy_pending", json).apply()
    }

    fun policyPending(): String? = prefs.getString("policy_pending", null)

    fun clearPolicyPending() {
        prefs.edit().remove("policy_pending").apply()
    }

    fun savePolicyCurrent(json: String) {
        prefs.edit().putString("policy_current", json).apply()
    }

    fun policyCurrent(): String? = prefs.getString("policy_current", null)

    fun batteryAlertActive(): Boolean = prefs.getBoolean("alert_active", false)

    fun batteryAlertLastMs(): Long = prefs.getLong("alert_last_ms", 0)

    fun setBatteryAlert(active: Boolean, lastMs: Long) {
        prefs.edit().putBoolean("alert_active", active)
            .putLong("alert_last_ms", lastMs).apply()
    }

    fun setStatus(text: String) {
        prefs.edit().putString("status", text).apply()
    }

    fun status(): String = prefs.getString("status", "No readings yet.") ?: ""
}
