package com.homesteadhelper

import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

/** Posts the queued readings to the server as one JSON array.
 *  Returns true when the server accepted them (queue may clear). */
object Uploader {

    /** House seat fetch (v3.23, generalized v3.26 under the user's
     *  acceptance ruling: on first open, EVERY value the house
     *  holds is seated with zero entry from him — the home
     *  sensor's address and standing key, the cabin sensor's
     *  address and key, the TempPro identities). GETs the config
     *  route — the upload URL with victron-config- in place of
     *  victron-upload-, same unguessable suffix — carrying the
     *  same upload token as a header; the house answers only to
     *  that token. Each field present in the document is seated
     *  (keys validated as hex first); a missing field seats
     *  nothing, and any failure leaves the store untouched. The
     *  Settings forms remain as manual fallbacks, not the road
     *  the user is asked to walk. */
    fun fetchHouseSeat(store: Store): Boolean {
        return try {
            val url = URL(
                Config.configUrl()
            )
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.setRequestProperty(
                "X-Upload-Token", Config.uploadToken()
            )
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            if (conn.responseCode != 200) {
                conn.disconnect()
                return false
            }
            val body = conn.inputStream.bufferedReader().readText()
            conn.disconnect()
            val o = JSONObject(body)
            var seated = false
            val homeMac = o.optString("home_mac", "").trim()
            if (homeMac.isNotEmpty()) {
                store.setHomeMac(homeMac)
                seated = true
            }
            val homeKey = o.optString("bank_key_hex", "").trim()
            if (homeKey.isNotEmpty() &&
                VictronDecoder.hexToBytes(homeKey) != null
            ) {
                store.setKeyHex(homeKey)
                seated = true
            }
            val cabinMac = o.optString("cabin_mac", "").trim()
            val cabinKey = o.optString("second_key_hex", "").trim()
            if (cabinMac.isNotEmpty()) {
                store.setCabinMac(cabinMac)
                seated = true
                if (cabinKey.isNotEmpty() &&
                    VictronDecoder.hexToBytes(cabinKey) != null
                ) {
                    store.setCabinKeyHex(cabinKey)
                }
            }
            val truckMac = o.optString("truck_mac", "").trim()
            if (truckMac.isNotEmpty()) {
                store.setTruckMac(truckMac)
                seated = true
            }
            val truckName = o.optString("truck_name", "").trim()
            if (truckName.isNotEmpty()) {
                store.setTruckName(truckName)
                seated = true
            }
            val tp = o.optJSONArray("temppro")
            if (tp != null && tp.length() > 0) {
                val labels = mutableMapOf<String, String>()
                for (i in 0 until tp.length()) {
                    val e = tp.optJSONObject(i) ?: continue
                    val m = e.optString("mac", "").trim()
                    val l = e.optString("label", "").trim()
                    if (m.isNotEmpty() && l.isNotEmpty()) labels[m] = l
                }
                if (labels.isNotEmpty()) {
                    store.setTempProLabels(labels)
                    seated = true
                }
            }
            seated
        } catch (e: Exception) {
            false
        }
    }

    /** Phone diagnostics (v3.24): once per drain, the app posts
     *  its own counters as one "phone-diag" row on the same road —
     *  the house reads the phone's mouth (advertisements heard,
     *  per-family logged counts and last-heard times, callback
     *  errors) from the fleet store instead of from screenshots.
     *  Telemetry, not data: posted on its own, and a refusal is
     *  dropped silently so it can never disturb the real drains. */
    fun uploadDiag(store: Store, stats: Stats) {
        try {
            val p = stats.prefsView()
            val row = JSONObject()
                .put("kind", "phone-diag")
                .put(
                    "ts",
                    java.time.LocalDateTime.now().format(
                        java.time.format.DateTimeFormatter.ofPattern(
                            "yyyy-MM-dd'T'HH:mm:ss"
                        )
                    )
                )
                .put("tracking_on", p.getBoolean("tracking_on", false))
                .put("adv_total", p.getLong("adv_total", 0))
                .put("adv_any_ms", p.getLong("adv_any_ms", 0))
                .put("adv_victron", p.getLong("adv_victron", 0))
                .put("adv_victron_last_ms", p.getLong("adv_last_ms", 0))
                .put("decode_ok", p.getLong("decode_ok", 0))
                .put("decode_fail", p.getLong("decode_fail", 0))
                .put("callback_errors", p.getLong("callback_errors", 0))
                .put(
                    "callback_error_last",
                    p.getString("callback_error_last", "")
                )
                .put("heater_total", store.heaterTotal())
                .put("heater_last_ms", store.heaterLastMs())
                .put("gatt_ok", store.gattOk())
                .put("gatt_fail", store.gattFail())
                .put("gatt_last_error", store.gattLastError())
                .put("gatt_last_ms", store.gattLastMs())
                .put("temppro_total", store.tempProTotal())
                .put("temppro_last_ms", store.tempProLastMs())
                .put("cabin_total", store.cabinTotal())
                .put("cabin_last_ms", store.cabinLastMs())
                .put("truck_total", store.truckTotal())
                .put("truck_last_ms", store.truckLastMs())
                .put("truck_link_up", store.truckLinkUp())
                .put("truck_link_ms", store.truckLinkMs())
                .put("watchdog_attempts", p.getLong("watchdog_attempts", 0))
                .put("watchdog_last_ms", p.getLong("watchdog_last_ms", 0))
                .put(
                    "watchdog_last_result",
                    p.getString("watchdog_last_result", "")
                )
                .put("resume_last_ms", p.getLong("resume_last_ms", 0))
                .put(
                    "resume_last_result",
                    p.getString("resume_last_result", "")
                )
                .put("src", "phone-diag")
            val body = "[$row]"
            val conn = URL(Config.uploadUrl()).openConnection()
                as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 15_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty(
                "X-Upload-Token", Config.uploadToken()
            )
            conn.outputStream.use {
                it.write(body.toByteArray(Charsets.UTF_8))
            }
            conn.responseCode
            conn.disconnect()
        } catch (e: Exception) {
            // Telemetry is best-effort by design.
        }
    }

    fun upload(lines: List<String>): Boolean {
        if (lines.isEmpty()) return true
        val body = "[" + lines.joinToString(",") + "]"
        return try {
            val conn = URL(Config.uploadUrl()).openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = 15000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("X-Upload-Token", Config.uploadToken())
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            conn.responseCode == 200
        } catch (e: Exception) {
            false
        }
    }

    private val HEATER_LOCK = Object()

    /** Drains the heater packet queue in chunks of 400 (the house
     *  collector caps a POST at 500 rows). Lines are dropped only
     *  after the house accepts them. Returns packets sent. The lock
     *  keeps the service's automatic drain and the Settings screen's
     *  manual send from racing each other. */
    fun uploadHeater(store: Store): Int {
        var sent = 0
        synchronized(HEATER_LOCK) {
            var guard = 0
            while (guard++ < 25) {
                val chunk = store.heaterQueued(400)
                if (chunk.isEmpty()) break
                if (!upload(chunk)) break
                store.heaterDrop(chunk.size)
                sent += chunk.size
            }
        }
        return sent
    }

    /** Posts the pending heater policy row, if any. On acceptance
     *  the row becomes the current policy and the pending slot
     *  clears; on failure it stays pending for the next drain. */
    fun uploadPolicy(store: Store): Boolean {
        val pending = store.policyPending() ?: return false
        if (!upload(listOf(pending))) return false
        store.savePolicyCurrent(pending)
        store.clearPolicyPending()
        return true
    }

    private val CABIN_LOCK = Object()

    /** Same drain as the TempPro log, for the second bank queue:
     *  chunks of 400, dropped only after the house accepts them. */
    fun uploadCabin(store: Store): Int {
        var sent = 0
        synchronized(CABIN_LOCK) {
            var guard = 0
            while (guard++ < 25) {
                val chunk = store.cabinQueued(400)
                if (chunk.isEmpty()) break
                if (!upload(chunk)) break
                store.cabinDrop(chunk.size)
                sent += chunk.size
            }
        }
        return sent
    }

    private val SIGHTING_LOCK = Object()

    /** The BLE sightings drain (v3.30): same contract as the
     *  cabin queue — chunks of 400, dropped only after the
     *  house accepts them. */
    fun uploadSightings(store: Store): Int {
        var sent = 0
        synchronized(SIGHTING_LOCK) {
            var guard = 0
            while (guard++ < 25) {
                val chunk = store.sightingQueued(400)
                if (chunk.isEmpty()) break
                if (!upload(chunk)) break
                store.sightingDrop(chunk.size)
                sent += chunk.size
            }
        }
        return sent
    }

    private val HEATER_GATT_LOCK = Object()

    /** The heater GATT drains (v3.33): the phone's own heater
     *  status rows, its control rows, and the phone brain's
     *  loop-state rows. Same contract as every drain here:
     *  chunks of 400, dropped only after the house accepts
     *  them. */
    fun uploadHeaterStatus(store: Store): Int {
        var sent = 0
        synchronized(HEATER_GATT_LOCK) {
            var guard = 0
            while (guard++ < 25) {
                val chunk = store.heaterStatusQueued(400)
                if (chunk.isEmpty()) break
                if (!upload(chunk)) break
                store.heaterStatusDrop(chunk.size)
                sent += chunk.size
            }
        }
        return sent
    }

    fun uploadHeaterControl(store: Store): Int {
        var sent = 0
        synchronized(HEATER_GATT_LOCK) {
            var guard = 0
            while (guard++ < 25) {
                val chunk = store.heaterControlQueued(400)
                if (chunk.isEmpty()) break
                if (!upload(chunk)) break
                store.heaterControlDrop(chunk.size)
                sent += chunk.size
            }
        }
        return sent
    }

    fun uploadHeaterLoopState(store: Store): Int {
        var sent = 0
        synchronized(HEATER_GATT_LOCK) {
            var guard = 0
            while (guard++ < 25) {
                val chunk = store.heaterLoopStateQueued(400)
                if (chunk.isEmpty()) break
                if (!upload(chunk)) break
                store.heaterLoopStateDrop(chunk.size)
                sent += chunk.size
            }
        }
        return sent
    }

    /** The sightings pull: the cursor route first (v3.32),
     *  the v3.31 alias as fallback. Silent on any failure:
     *  the local store simply holds what it holds until a
     *  route answers. */
    fun pullSightings(store: Store, stats: Stats) {
        if (pullSightingsByCursor(store, stats)) return
        pullSightingsByAlias(store, stats)
    }

    /** The cursor route (v3.32, primary): GET the house's
     *  victron-sightings route with ?after=<rows merged so
     *  far>; the store is append-only, so the cursor can never
     *  skip a late row the way a timestamp watermark can. The
     *  route serves its rows as timestamp / source / address;
     *  they are translated to the app's wire names (ts / src /
     *  mac) on ingest, so merged rows key and display
     *  uniformly with the phone's own. Pages cap at 1000;
     *  paging continues while a full page returns. Returns
     *  false when the route does not answer, so the caller
     *  falls back to the alias. */
    private fun pullSightingsByCursor(
        store: Store,
        stats: Stats
    ): Boolean {
        return try {
            var after = store.sightingCursor()
            var addedTotal = 0
            var answered = false
            var pages = 0
            while (pages++ < 10) {
                val urlText = Config.sightingsUrl() + "?after=" + after
                val conn =
                    URL(urlText).openConnection() as HttpURLConnection
                conn.requestMethod = "GET"
                conn.setRequestProperty(
                    "X-Upload-Token", Config.uploadToken()
                )
                conn.connectTimeout = 10_000
                conn.readTimeout = 15_000
                if (conn.responseCode != 200) return answered
                val body = conn.inputStream.bufferedReader().readText()
                if (body.length > 8_000_000) return answered
                val obj = org.json.JSONObject(body.trim())
                val arr = obj.optJSONArray("rows") ?: return answered
                val lines = mutableListOf<String>()
                for (i in 0 until arr.length()) {
                    val r = arr.getJSONObject(i)
                    val t = org.json.JSONObject()
                    t.put("kind", "ble-sighting")
                    t.put("ts", r.optString("timestamp"))
                    t.put("src", r.optString("source"))
                    t.put("mac", r.optString("address"))
                    t.put(
                        "name",
                        if (r.isNull("name")) {
                            org.json.JSONObject.NULL
                        } else {
                            r.optString("name")
                        }
                    )
                    t.put("rssi", r.optInt("rssi"))
                    lines.add(t.toString())
                }
                if (lines.isNotEmpty()) {
                    addedTotal += store.mergeSightings(lines)
                }
                answered = true
                val total = obj.optLong("total", -1)
                var next = obj.optLong(
                    "cursor", after + arr.length()
                )
                // A cursor past the end makes the route return
                // everything; if the store has shrunk under the
                // cursor, settle it at the store's true end.
                if (total >= 0 && after > total) next = total
                after = next
                store.setSightingCursor(after)
                if (arr.length() < 1000) break
            }
            if (answered) stats.sightingSync(addedTotal)
            answered
        } catch (e: Exception) {
            false
        }
    }

    /** The alias route (v3.31 shape, kept as the fallback):
     *  ?since= against the ble-sightings path, rows in the
     *  app's own wire names, timestamp watermark. */
    private fun pullSightingsByAlias(store: Store, stats: Stats) {
        try {
            val wm = store.sightingWatermark()
            var urlText = Config.bleSightingsUrl()
            if (wm.isNotEmpty()) {
                val since = try {
                    java.time.LocalDateTime.parse(wm)
                        .minusHours(1)
                        .toString()
                } catch (e: Exception) {
                    wm
                }
                urlText += "?since=" + java.net.URLEncoder.encode(
                    since, "UTF-8"
                )
            }
            val conn = URL(urlText).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.setRequestProperty(
                "X-Upload-Token", Config.uploadToken()
            )
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            if (conn.responseCode != 200) return
            val body = conn.inputStream.bufferedReader().readText()
            if (body.length > 4_000_000) return
            val rows = mutableListOf<org.json.JSONObject>()
            val trimmed = body.trim()
            if (trimmed.startsWith("[")) {
                val arr = org.json.JSONArray(trimmed)
                for (i in 0 until arr.length()) {
                    rows.add(arr.getJSONObject(i))
                }
            } else {
                val obj = org.json.JSONObject(trimmed)
                val key = when {
                    obj.has("sightings") -> "sightings"
                    obj.has("rows") -> "rows"
                    else -> null
                } ?: return
                val arr = obj.getJSONArray(key)
                for (i in 0 until arr.length()) {
                    rows.add(arr.getJSONObject(i))
                }
            }
            if (rows.isEmpty()) {
                stats.sightingSync(0)
                return
            }
            val added = store.mergeSightings(
                rows.map { it.toString() }
            )
            var maxTs = wm
            for (r in rows) {
                val ts = r.optString("ts")
                if (ts > maxTs) maxTs = ts
            }
            if (maxTs.isNotEmpty()) store.setSightingWatermark(maxTs)
            stats.sightingSync(added)
        } catch (e: Exception) {
            // The pull is a passenger; the store stands as it is.
        }
    }

    private val TEMPPRO_LOCK = Object()

    /** Same drain as the heater log, for the TempPro capture queue:
     *  chunks of 400, dropped only after the house accepts them. */
    fun uploadTempPro(store: Store): Int {
        var sent = 0
        synchronized(TEMPPRO_LOCK) {
            var guard = 0
            while (guard++ < 25) {
                val chunk = store.tempProQueued(400)
                if (chunk.isEmpty()) break
                if (!upload(chunk)) break
                store.tempProDrop(chunk.size)
                sent += chunk.size
            }
        }
        return sent
    }
}
