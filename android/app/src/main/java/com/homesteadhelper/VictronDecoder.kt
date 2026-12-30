package com.homesteadhelper

import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * Decodes Victron Instant Readout advertisements for the Smart
 * Battery Sense. Envelope (manufacturer data value, company ID
 * already stripped by Android), verified 2026-12-18 against the
 * victron_ble parser the the desktop logger logger runs (devices/base.py,
 * parse_container):
 *
 *   [0..1] prefix (read by the reference parser, never validated)
 *   [2..3] model id, little-endian
 *   [4]    readout type
 *   [5..6] IV, little-endian; the AES-CTR counter starts here and
 *          increments little-endian (Victron's counter is LE, which
 *          is why the CTR is rolled by hand over ECB blocks)
 *   [7]    key check byte, equal to key[0] (encrypted_data[0])
 *   [8..]  ciphertext
 *
 * The v2 build invented a prefix check (0x10, 0x02) that the
 * reference parser does not have; this sensor's packets failed it
 * 79 times out of 79 on 2026-12-18. There is no prefix gate.
 */
object VictronDecoder {

    data class Reading(val volts: Double, val tempC: Double)

    fun decode(mfrData: ByteArray, key: ByteArray): Reading? =
        decodeWithReason(mfrData, key).first

    /** Same decode, but a failure also says why, in plain words. */
    fun decodeWithReason(mfrData: ByteArray, key: ByteArray): Pair<Reading?, String?> {
        if (key.size != 16) return null to "saved key is not 16 bytes"
        if (mfrData.size < 10) return null to "packet too short (${mfrData.size} bytes)"
        if (mfrData[7] != key[0])
            return null to "key mismatch (the packet's check byte differs - wrong key)"
        val cipherText = mfrData.copyOfRange(8, mfrData.size)
        val plain = decryptCtrLe(cipherText, key, mfrData[5], mfrData[6])
        return parseBatterySense(plain)
    }

    private fun decryptCtrLe(data: ByteArray, key: ByteArray, ivLo: Byte, ivHi: Byte): ByteArray {
        val cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
        val counter = ByteArray(16)
        counter[0] = ivLo
        counter[1] = ivHi
        val out = ByteArray(data.size)
        var offset = 0
        while (offset < data.size) {
            val keystream = cipher.doFinal(counter)
            val n = minOf(16, data.size - offset)
            for (i in 0 until n) {
                out[offset + i] = (data[offset + i].toInt() xor keystream[i].toInt()).toByte()
            }
            offset += n
            // Increment the counter as a little-endian 128-bit integer.
            for (i in 0 until 16) {
                counter[i] = (counter[i] + 1).toByte()
                if (counter[i] != 0.toByte()) break
            }
        }
        return out
    }

    /**
     * Smart Battery Sense plaintext layout, confirmed 2026-12-18
     * against the victron_ble parser installed on the the desktop logger
     * (BatterySense extends BatteryMonitor; its parse_decrypted
     * reads an LSB-first bit stream):
     *
     *   bits 0-15    remaining minutes, unsigned (0xFFFF = n/a;
     *                ignored here)
     *   bits 16-31   voltage, signed 16-bit, 0.01 V units
     *                (0x7FFF = not available)
     *   bits 32-47   alarm reason, unsigned (ignored)
     *   bits 48-63   aux value, unsigned 16-bit
     *   bits 64-65   aux mode: 0 starter V, 1 midpoint V,
     *                2 temperature, 3 disabled
     *
     * When aux mode is temperature, the aux value is Kelvin in
     * 0.01 K units. The fields before aux mode are byte-aligned,
     * so plain LE reads plus byte 8's low two bits cover it.
     */
    private fun parseBatterySense(plain: ByteArray): Pair<Reading?, String?> {
        if (plain.size < 9) return null to "decrypted packet too short (${plain.size} bytes)"
        fun u16(off: Int) =
            (plain[off].toInt() and 0xFF) or ((plain[off + 1].toInt() and 0xFF) shl 8)
        val rawV = u16(2)
        if (rawV == 0x7FFF) return null to "packet says voltage not available"
        val volts = rawV.toShort().toDouble() / 100.0
        val auxMode = plain[8].toInt() and 0x03
        if (auxMode != 2)
            return null to "packet decoded but carries no temperature (aux mode $auxMode)"
        val tempC = u16(6).toDouble() / 100.0 - 273.15
        if (volts < 5.0 || volts > 70.0 || tempC < -40.0 || tempC > 90.0)
            return null to "decoded values out of range (V=$volts, T=$tempC)"
        return Reading(
            Math.round(volts * 100.0) / 100.0,
            Math.round(tempC * 100.0) / 100.0
        ) to null
    }

    fun hexToBytes(hex: String): ByteArray? {
        val clean = hex.replace(":", "").replace(" ", "").trim()
        if (clean.length != 32) return null
        return try {
            ByteArray(16) { clean.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        } catch (e: NumberFormatException) {
            null
        }
    }
}
