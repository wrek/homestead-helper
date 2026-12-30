package com.homesteadhelper

/**
 * The Heater5831 (Hcalory MVP2) BLE protocol, as proven live by
 * the house on 2026-12-21 — envelope, auth, status poll and
 * decode, and the set-level frame. Every byte here traces to
 * the research report and IT's verified runs; nothing is
 * guessed, and the two contested points are marked where they
 * live (see POWER below and the level scale note).
 *
 * Envelope: 00 02 00 01 00 01 00 [cmdHi cmdLo] 00 00 [len]
 * [payload] [checksum], where the checksum is the additive sum
 * mod 256 of bytes 8 through the last payload byte. The auth
 * frame below is the ground truth the checksum was settled
 * against: our unit accepted it live.
 */
object HeaterProtocol {

    /** Auth (0A 0C): payload 01 + the PIN as four binary
     *  bytes. The PIN is configuration (Stage A) with
     *  0000 as its standing default; composed from it,
     *  the frame is byte-identical to the known
     *  constant proven live (verified in the build's
     *  unit check: pin 0000 composes to the standing
     *  frame, checksum 0x12). */
    val AUTH_FRAME: ByteArray get() = composeAuth()

    private fun composeAuth(): ByteArray {
        val pin = Config.heaterPin().padStart(4, '0')
        val body = hex("000200010001000a0c000005") +
            byteArrayOf(1) +
            ByteArray(4) { i ->
                (pin.getOrNull(i)?.digitToIntOrNull() ?: 0)
                    .toByte()
            }
        var chk = 0
        for (i in 8 until body.size) chk += body[i].toInt() and 0xFF
        return body + (chk % 256).toByte()
    }

    private fun hex(s: String): ByteArray {
        val out = ByteArray(s.length / 2)
        for (i in out.indices) {
            out[i] = s.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    private fun frame(
        cmdHi: Int, cmdLo: Int, payload: ByteArray
    ): ByteArray {
        val out = ByteArray(12 + payload.size + 1)
        out[0] = 0x00; out[1] = 0x02; out[2] = 0x00; out[3] = 0x01
        out[4] = 0x00; out[5] = 0x01; out[6] = 0x00
        out[7] = cmdHi.toByte(); out[8] = cmdLo.toByte()
        out[9] = 0x00; out[10] = 0x00
        out[11] = payload.size.toByte()
        payload.copyInto(out, 12)
        var sum = 0
        for (i in 8 until 12 + payload.size) sum += out[i].toInt() and 0xFF
        out[12 + payload.size] = (sum % 256).toByte()
        return out
    }

    /** Status poll (0A 0A): payload is FIVE bytes — the raw
     *  hour, minute, second and ISO weekday (Monday = 1), NOT
     *  BCD, plus a trailing zero byte. This is the exact shape
     *  of the the desktop logger poller that has run live since 2026-12-21
     *  (length byte 05); an earlier four-byte draft of this
     *  function was never live-tested and is corrected here to
     *  the proven shape. */
    fun statusPollFrame(
        hour: Int, minute: Int, second: Int, isoWeekday: Int
    ): ByteArray = frame(
        0x0A, 0x0A,
        byteArrayOf(
            hour.toByte(), minute.toByte(),
            second.toByte(), isoWeekday.toByte(), 0x00
        )
    )

    /** Set level (06 07): payload ONE byte, the level itself.
     *  Checksum falls out of the envelope rule: (8 + N) mod 256 —
     *  level 3 gives the proven 030B tail. LEVEL SCALE SETTLED
     *  by observation (2026-12-21/22): the raw byte IS the level
     *  the unit displays — byte 3 and 2 read back under the
     *  official app's own settings, and the supervised set of
     *  raw byte 1 on 2026-12-22 read back setpoint 1. Callers
     *  pass the level they mean, 1–10. */
    fun setLevelFrame(levelByte: Int): ByteArray =
        frame(0x06, 0x07, byteArrayOf(levelByte.toByte()))

    /** The 0E 04 family (power, auto start/stop, mode): payload
     *  NINE bytes, the value in the FINAL byte, checksum
     *  (0x0D + value) mod 256 by the envelope rule. Value 00 is
     *  the query. POWER SEMANTICS — THE MAP, pinned by the
     *  controlled mapping session of 2026-12-23 (seven
     *  trials, one session shape, every send read back, the
     *  poller's rows corroborating): value 01 is STOP — it
     *  acts on a RUNNING unit and is inert from every other
     *  state. Value 02 is START — it acts on a SETTLED-OFF
     *  unit and is inert while running or mid-shutdown.
     *  Commands sent during the shutdown cycle are ignored
     *  entirely. Each value is therefore state-gated: a
     *  wrong-direction send does nothing, which is why
     *  single sends once looked contradictory. Two earlier
     *  readings fitted to uncontrolled observations —
     *  "01 = on" and "01 toggles" — are DISPROVEN by the
     *  controlled replications and must not be
     *  reintroduced. Start intents send 02, stop intents
     *  send 01, and every send is confirmed by read-back
     *  before anything reports it landed. */
    fun family0E04Frame(value: Int): ByteArray {
        val payload = ByteArray(9)
        payload[8] = value.toByte()
        return frame(0x0E, 0x04, payload)
    }

    /** One decoded status frame (the 43-byte BDF8 family). */
    data class Status(
        /** Byte 20: high nibble 0 off, 4 turning off, 8 heating,
         *  C ventilation, F error; low nibble is the step. */
        val stateByte: Int,
        /** Byte 21: 0 off, 1 temperature, 2 level, 3 ventilation. */
        val mode: Int,
        /** Byte 22: the setpoint in the current mode; in error
         *  state this byte is the fault value (E01–E11). */
        val setpointOrFault: Int,
        /** Byte 23: 1 enabled, 2 disabled. */
        val autoStartStop: Int,
        val supplyVolts: Double,
        val caseTempC: Double,
        val cabinTempC: Double,
        /** Byte 37: 0 = Celsius, 1 = Fahrenheit (display unit). */
        val unitFahrenheit: Boolean
    ) {
        val stateName: String
            get() = when (stateByte and 0xF0) {
                0x00 -> "off"
                0x40 -> "turning off"
                0x80 -> "heating"
                0xC0 -> "ventilation"
                0xF0 -> "error"
                else -> "unknown"
            }
        val running: Boolean
            get() = (stateByte and 0xF0) == 0x80 ||
                (stateByte and 0xF0) == 0xC0
        val faultCode: String?
            get() = if ((stateByte and 0xF0) == 0xF0)
                "E" + setpointOrFault.toString().padStart(2, '0')
            else null
    }

    /** Decodes one notification frame; null when the frame is
     *  not the status family (wrong size or bad checksum). */
    fun decodeStatus(frameBytes: ByteArray): Status? {
        if (frameBytes.size != 43) return null
        var sum = 0
        for (i in 8 until frameBytes.size - 1) {
            sum += frameBytes[i].toInt() and 0xFF
        }
        if ((sum % 256) != (frameBytes[frameBytes.size - 1].toInt() and 0xFF)) {
            return null
        }
        fun be16(off: Int): Int =
            ((frameBytes[off].toInt() and 0xFF) shl 8) or
                (frameBytes[off + 1].toInt() and 0xFF)
        fun signedTemp(signOff: Int, valOff: Int): Double {
            val v = be16(valOff) / 10.0
            return if ((frameBytes[signOff].toInt() and 0xFF) == 1) -v else v
        }
        return Status(
            stateByte = frameBytes[20].toInt() and 0xFF,
            mode = frameBytes[21].toInt() and 0xFF,
            setpointOrFault = frameBytes[22].toInt() and 0xFF,
            autoStartStop = frameBytes[23].toInt() and 0xFF,
            supplyVolts = be16(24) / 10.0,
            caseTempC = signedTemp(26, 27),
            cabinTempC = signedTemp(29, 30),
            unitFahrenheit = (frameBytes[37].toInt() and 0xFF) == 1
        )
    }
}
