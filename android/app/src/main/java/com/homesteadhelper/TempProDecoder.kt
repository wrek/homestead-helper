package com.homesteadhelper

/**
 * ThermoPro TP35x-family advertisement decoder — CONFIRMED
 * 2026-12-21 10:08 EST by the app-pair pin: the user's TempPro app
 * read the outdoor IBC unit at 43.5 F in the same minute the
 * decoded stream from this layout read 43.5 F. Reading (A) —
 * bytes 1-2 temperature in tenths C, byte 3 humidity — is the
 * layout; the rival reading (byte 3 as whole degrees F, which had
 * appeared to match a stale app sighting from the night before)
 * is dead. The pin also relabeled the streams by placement: the
 * unit whose BLE name ends "(F40E)" is the OUTDOOR IBC
 * unit; the other unit is the cabin's. (Addresses are
 * configuration — Config — not source; Stage A.)
 * (The 2026-12-20 74.1 F / 36% sighting belonged to the cabin
 * unit's placement, which is why it matched neither value of the
 * outdoor stream.)
 *
 * Built 2026-12-21 against 17 real frames from the outdoor unit,
 * captured by this app (v3.6 capture build), read back from
 * /root/fleet/temppro-phone.jsonl and decoded independently by
 * IT Expert and this desk with identical results. Rows:
 * ~/workspace/homestead-sensors/temppro-phone-rows-2026-12-21.jsonl.
 *
 * The full manufacturer payload is ALWAYS 7 bytes:
 *   c2 TT 00 HH 22 0b 01
 *   byte 0    : 0xC2, family marker
 *   bytes 1-2 : temperature, little-endian u16, tenths of a degree C
 *               (byte 2 was 0x00 in every frame; values walked
 *               111, 112, 118, 120, 119 = 11.1 to 12.0 C over
 *               08:40-08:54 EST, a slow morning rise)
 *   byte 3    : humidity, percent (0x4A = 74, one tick to 0x4B = 75)
 *   bytes 4-6 : tail, constant 22 0b 01 in all 17 frames. The
 *               battery state lives somewhere in this tail per the
 *               published layout, but NOTHING in the tail moved, so
 *               no byte can be pinned to battery from this set.
 *               Carried raw as tail_hex until a low-battery frame
 *               set separates it. (the user's app showed this sensor's
 *               battery LOW on 2026-12-20.)
 *
 * THE ANDROID TRAP, why this decoder works on raw bytes: Android's
 * ScanRecord.manufacturerSpecificData eats the first two payload
 * bytes as the "company id" — and the second of those bytes is the
 * temperature's low byte. The logged company key therefore VARIES
 * with the temperature (28610, 28866, 30402, 30914, 30658 in this
 * set, all 0x??C2). Never key, filter or parse on the Android
 * company id for this family; reconstruct from the raw record:
 * the manufacturer AD structure is 08 FF + the 7 payload bytes.
 * (This trap is also why the v3.6 identification rule's 0xC2 arm
 * never fired: it tested the first byte of the Android value,
 * which is payload byte 2 — always 0x00 here. The TP357S was
 * caught by its name. See IBC-WIDENING.md in this folder.)
 *
 * Placement note: the outdoor IBC unit's humidity is bagged
 * (the sensor sits in a bag at the tote), so its humidity reads
 * the bag's microclimate, not ambient air — temperature is
 * valid, humidity is flagged as such everywhere it is shown.
 */
object TempProDecoder {

    data class Reading(
        val tempC: Double,
        val tempF: Double,
        val humidity: Int,
        val tailHex: String
    )

    // Plausibility bounds (2026-12-30, the user's safety
    // batch, Everyman item 3): a decoded reading outside
    // -40..+85 C, or humidity above 100, is not a
    // measurement — it is a malformed or mis-encoded
    // packet, and it is dropped here, at the decoder,
    // never passed to the brain. The negative-temperature
    // ENCODING is still unpinned (every captured frame is
    // positive): if negatives arrive as two's complement,
    // the unsigned read lands far above +85 and the bound
    // rejects it, and the raw packet — which the service
    // logs whole either way — is the evidence the
    // encoding will be pinned from. Do not guess the
    // encoding; bound the damage and keep the evidence.
    @Volatile var lastReject: String? = null
        private set

    /** Decode from a full 7-byte manufacturer payload (starting
     *  with the 0xC2 marker). Null if it is not this family. */
    fun decodePayload(p: ByteArray): Reading? {
        lastReject = null
        if (p.size < 7) return null
        if ((p[0].toInt() and 0xFF) != 0xC2) return null
        val tenthsC = (p[1].toInt() and 0xFF) or
            ((p[2].toInt() and 0xFF) shl 8)
        val tempC = tenthsC / 10.0
        val humidity = p[3].toInt() and 0xFF
        if (tempC < -40.0 || tempC > 85.0 || humidity > 100) {
            lastReject = "temp_c $tempC / humidity $humidity " +
                "outside plausible bounds"
            return null
        }
        return Reading(
            tempC = tempC,
            tempF = tempC * 9.0 / 5.0 + 32.0,
            humidity = p[3].toInt() and 0xFF,
            tailHex = p.copyOfRange(4, 7).joinToString("") {
                "%02x".format(it)
            }
        )
    }

    /** Decode from a raw advertisement record (ScanRecord.bytes):
     *  walk the AD structures, find the manufacturer one (type
     *  0xFF), and decode its data as the payload. This is the road
     *  the app uses — it never touches the Android company id. */
    fun decodeRaw(raw: ByteArray): Reading? {
        var i = 0
        while (i + 1 < raw.size) {
            val len = raw[i].toInt() and 0xFF
            if (len == 0) break
            val type = raw[i + 1].toInt() and 0xFF
            if (type == 0xFF && i + 2 + 7 <= raw.size) {
                val payload = raw.copyOfRange(i + 2, i + 2 + 7)
                return decodePayload(payload)
            }
            i += 1 + len
        }
        return null
    }

    /** Identification from raw bytes, for the widened isTempPro:
     *  true when a manufacturer AD structure's data opens with the
     *  0xC2 family marker — catches any sensor of this family
     *  whatever it advertises as its name. */
    fun looksLikeTempPro(raw: ByteArray): Boolean {
        var i = 0
        while (i + 1 < raw.size) {
            val len = raw[i].toInt() and 0xFF
            if (len == 0) break
            val type = raw[i + 1].toInt() and 0xFF
            if (type == 0xFF && i + 2 < raw.size &&
                (raw[i + 2].toInt() and 0xFF) == 0xC2
            ) return true
            i += 1 + len
        }
        return false
    }
}
