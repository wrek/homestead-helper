package com.homesteadhelper

/** One advertiser the phone has heard, with its recent history. */
class DeviceRecord(val address: String) {
    var name: String? = null
    var rssi: Int = 0
    var lastSeenMs: Long = 0
    var count: Int = 0
    var companyId: Int = -1
    var lastHex: String = ""
    val history = mutableListOf<String>()

    /** Recent signal strengths, newest last, for the Tracker
     *  tab's rising/falling read (v3.29). */
    val rssiSamples = mutableListOf<Int>()

    fun note(rssiNow: Int, nameNow: String?, company: Int, hex: String, whenText: String) {
        rssi = rssiNow
        if (!nameNow.isNullOrBlank()) name = nameNow
        if (company >= 0) {
            companyId = company
            lastHex = hex
        }
        lastSeenMs = System.currentTimeMillis()
        count++
        rssiSamples.add(rssiNow)
        while (rssiSamples.size > 12) rssiSamples.removeAt(0)
        history.add(0, "$whenText  $rssiNow dBm  " + if (company >= 0) hex else "(no manufacturer data)")
        while (history.size > 50) history.removeAt(history.size - 1)
    }

    /** The trend over the recent samples: the newest three
     *  against the three before them, with a 2 dB dead band so
     *  ordinary jitter reads as steady. */
    fun trend(): String = trendOf(rssiSamples)
}

/** The shared trend read (v3.31): the newest three samples
 *  against the three before them, 2 dB dead band. Used by the
 *  live registry and by the local sightings store alike. */
fun trendOf(samples: List<Int>): String {
    if (samples.size < 6) return "Not enough signal history yet"
    val n = samples.size
    val recent = samples.subList(n - 3, n).average()
    val prior = samples.subList(n - 6, n - 3).average()
    return when {
        recent - prior >= 2.0 -> "Rising — getting closer"
        prior - recent >= 2.0 -> "Falling — getting farther"
        else -> "Holding steady"
    }
}

/** Every advertiser heard while the Traffic screen is watching.
 *  Since v3.29 the tracking service also notes every result
 *  here, so the Tracker tab reads the same table from the
 *  always-on scan. Both writers synchronize on the registry. */
object TrafficRegistry {
    val devices = linkedMapOf<String, DeviceRecord>()

    @Synchronized
    fun note(address: String, rssi: Int, name: String?, company: Int, hex: String, whenText: String) {
        val rec = devices.getOrPut(address) { DeviceRecord(address) }
        rec.note(rssi, name, company, hex, whenText)
        if (devices.size > 200) {
            val oldest = devices.values.minByOrNull { it.lastSeenMs }
            if (oldest != null && oldest.address != address) devices.remove(oldest.address)
        }
    }

    @Synchronized
    fun sorted(): List<DeviceRecord> =
        devices.values.sortedByDescending { it.lastSeenMs }

    /** Advertisers heard within the given window, strongest
     *  first — the Tracker tab's live list (v3.29). */
    @Synchronized
    fun liveByStrength(withinMs: Long): List<DeviceRecord> {
        val now = System.currentTimeMillis()
        return devices.values
            .filter { now - it.lastSeenMs <= withinMs }
            .sortedByDescending { it.rssi }
    }

    @Synchronized
    fun get(address: String): DeviceRecord? = devices[address]

    fun toHex(bytes: ByteArray): String =
        bytes.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
}
