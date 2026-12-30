package com.homesteadhelper

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import java.time.LocalDateTime
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The phone's own GATT client for Heater5831 (v3.33, the
 * heater brain build the user ordered 2026-12-21 and re-ordered
 * 2026-12-22): connect, authenticate with the proven frame,
 * poll status, optionally send command frames, poll again,
 * disconnect. Every byte comes from HeaterProtocol, whose
 * frames trace to the house's live-proven runs; the status
 * decode mirrors the the desktop logger poller's proven decoder (header
 * and state-nibble gates; the heater sends temperatures in
 * its display unit, byte 37).
 *
 * Blocking API, for a background thread only. Sessions are
 * short and every wait is bounded: the heater serves ONE
 * BLE connection, shared with the the desktop logger's minutely poller,
 * so a session that cannot get in fails fast and says so.
 */
@SuppressLint("MissingPermission")
class HeaterGatt(private val context: Context) {

    /** One decoded status, in the poller's own vocabulary. */
    data class State(
        val stateName: String,
        val stepName: String,
        val mode: Int,
        val modeName: String,
        /** Setpoint in the current mode; null in error state. */
        val setpoint: Int?,
        /** Fault label like "E02" in error state, else null. */
        val fault: String?,
        val supplyVolts: Double,
        val caseTemp: Double,
        val cabinTemp: Double,
        val unitFahrenheit: Boolean,
        val autoStartStop: Int
    ) {
        val caseF: Double
            get() = if (unitFahrenheit) caseTemp else caseTemp * 9 / 5 + 32
        val cabinF: Double
            get() = if (unitFahrenheit) cabinTemp else cabinTemp * 9 / 5 + 32
        val running: Boolean
            get() = stateName == "heating" || stateName == "ventilation"
        val off: Boolean
            get() = stateName == "off" && mode == 0
        val turningOff: Boolean
            get() = stateName == "turning off"
        val error: Boolean
            get() = stateName == "error"
        val label: String
            get() = if (error) "error ${fault ?: ""}".trim()
            else "$stateName, $stepName"
    }

    data class Result(
        val before: State?,
        val after: State?,
        val sentFrames: List<String>,
        val error: String?
    )

    /** Work inside one open session: poll and send, in order. */
    inner class Session internal constructor(
        private val gatt: BluetoothGatt,
        private val writeChar: BluetoothGattCharacteristic,
        private val frames: MutableList<ByteArray>
    ) {
        val sentFrames = mutableListOf<String>()

        /** Shapes (length + leading bytes) of the frames
         *  the most recent failed poll received but could
         *  not decode — v3.55 instrumentation, so a failed
         *  poll reports what the heater actually sent
         *  instead of "nothing." */
        var lastUnmatched: List<String> = emptyList()
            private set

        fun poll(): State? {
            synchronized(frames) { frames.clear() }
            val now = LocalDateTime.now()
            val frame = HeaterProtocol.statusPollFrame(
                now.hour, now.minute, now.second, now.dayOfWeek.value
            )
            write(frame)
            val deadline = System.currentTimeMillis() + 3500
            while (System.currentTimeMillis() < deadline) {
                val snapshot: List<ByteArray>
                synchronized(frames) { snapshot = frames.toList() }
                for (f in snapshot.asReversed()) {
                    val st = decode(f)
                    if (st != null) return st
                }
                try {
                    Thread.sleep(150)
                } catch (e: InterruptedException) {
                    return null
                }
            }
            val left: List<ByteArray>
            synchronized(frames) { left = frames.toList() }
            lastUnmatched = left.map { f ->
                "L%d:%s".format(
                    f.size,
                    f.take(6).joinToString("") { "%02x".format(it) }
                )
            }.distinct().take(5)
            return null
        }

        fun send(frame: ByteArray) {
            write(frame)
            sentFrames.add(frame.joinToString("") { "%02x".format(it) })
        }

        /** A frame that is plumbing, not a command — the auth
         *  frame — written without joining the command record. */
        fun sendUnlogged(frame: ByteArray) {
            write(frame)
        }

        private fun write(frame: ByteArray) {
            @Suppress("DEPRECATION")
            writeChar.value = frame
            writeChar.writeType =
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            gatt.writeCharacteristic(writeChar)
        }
    }

    /** Poll-only session. */
    fun pollOnly(): Result = runSession { s -> s.poll() to null }

    /** Poll, send the frames, settle, poll again. */
    fun command(framesToSend: List<ByteArray>, settleMs: Long = 1500): Result =
        runSession { s ->
            val before = s.poll()
            for (f in framesToSend) {
                s.send(f)
                try {
                    Thread.sleep(300)
                } catch (e: InterruptedException) {
                    break
                }
            }
            if (settleMs > 0) {
                try {
                    Thread.sleep(settleMs)
                } catch (e: InterruptedException) {
                    // Settle cut short; the read-back still runs.
                }
            }
            before to s.poll()
        }

    /** A session with caller-driven steps (the brain polls,
     *  decides, then sends inside the same connection). */
    fun sessionWithWork(
        work: (Session) -> Pair<State?, State?>
    ): Result = runSession(work)

    private fun runSession(
        work: (Session) -> Pair<State?, State?>
    ): Result {
        val manager = context.getSystemService(
            BluetoothManager::class.java
        ) ?: return Result(null, null, emptyList(), "no bluetooth manager")
        val adapter: BluetoothAdapter = manager.adapter
            ?: return Result(null, null, emptyList(), "no bluetooth adapter")
        if (!adapter.isEnabled) {
            return Result(null, null, emptyList(), "bluetooth off")
        }
        val device = try {
            adapter.getRemoteDevice(BleService.HEATER_MAC)
        } catch (e: Exception) {
            return Result(null, null, emptyList(), "bad heater address")
        }
        val frames = mutableListOf<ByteArray>()
        val connectLatch = CountDownLatch(1)
        val discoverLatch = CountDownLatch(1)
        val mtuLatch = CountDownLatch(1)
        var connectFailed = false
        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(
                gatt: BluetoothGatt, status: Int, newState: Int
            ) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    connectLatch.countDown()
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    connectFailed = true
                    connectLatch.countDown()
                    discoverLatch.countDown()
                    mtuLatch.countDown()
                }
            }

            override fun onMtuChanged(
                gatt: BluetoothGatt, mtu: Int, status: Int
            ) {
                mtuLatch.countDown()
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                discoverLatch.countDown()
            }

            @Suppress("DEPRECATION")
            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic
            ) {
                val v = characteristic.value ?: return
                synchronized(frames) { frames.add(v.copyOf()) }
            }

            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray
            ) {
                synchronized(frames) { frames.add(value.copyOf()) }
            }
        }
        var gatt: BluetoothGatt? = null
        try {
            gatt = device.connectGatt(
                context, false, callback,
                android.bluetooth.BluetoothDevice.TRANSPORT_LE
            )
            if (!connectLatch.await(10, TimeUnit.SECONDS) || connectFailed) {
                return Result(
                    null, null, emptyList(),
                    "could not connect (the heater serves one " +
                        "connection; the laptop may hold it)"
                )
            }
            // Ask for a channel wide enough to hold the
            // status frame (v3.56): the frame runs 38+
            // bytes and the default channel carries 20, so
            // at the default the reply can only arrive as
            // fragments the decoder cannot assemble — auth's
            // short reply fits, the status reply starves,
            // exactly the 2026-12-25 evening failure. The
            // connections that worked had negotiated a
            // larger MTU implicitly; make the negotiation
            // ours. A refusal or silence costs the short
            // wait and changes nothing else.
            try {
                gatt.requestMtu(64)
                mtuLatch.await(2, TimeUnit.SECONDS)
            } catch (e: Exception) {
                // No MTU road on this stack; proceed as before.
            }
            gatt.discoverServices()
            if (!discoverLatch.await(8, TimeUnit.SECONDS)) {
                return Result(null, null, emptyList(), "service discovery timed out")
            }
            val service = gatt.getService(UUID.fromString(BleService.HEATER_SERVICE_UUID))
                ?: return Result(null, null, emptyList(), "heater service not found")
            val writeChar = service.getCharacteristic(
                UUID.fromString("0000bdf7-0000-1000-8000-00805f9b34fb")
            ) ?: return Result(null, null, emptyList(), "write characteristic not found")
            val notifyChar = service.getCharacteristic(
                UUID.fromString("0000bdf8-0000-1000-8000-00805f9b34fb")
            ) ?: return Result(null, null, emptyList(), "notify characteristic not found")
            gatt.setCharacteristicNotification(notifyChar, true)
            val cccd = notifyChar.getDescriptor(
                UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
            )
            if (cccd != null) {
                @Suppress("DEPRECATION")
                cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                @Suppress("DEPRECATION")
                gatt.writeDescriptor(cccd)
            }
            Thread.sleep(700)
            val session = Session(gatt, writeChar, frames)
            // Authenticate, with the proven frame; the reply is a
            // 00 03 frame whose byte 17 reads 01.
            session.sendUnlogged(HeaterProtocol.AUTH_FRAME)
            val deadline = System.currentTimeMillis() + 4000
            var authOk = false
            var authRejected = false
            while (System.currentTimeMillis() < deadline) {
                val snapshot: List<ByteArray>
                synchronized(frames) { snapshot = frames.toList() }
                for (f in snapshot) {
                    if (f.size >= 18 &&
                        (f[0].toInt() and 0xFF) == 0x00 &&
                        (f[1].toInt() and 0xFF) == 0x03
                    ) {
                        if ((f[17].toInt() and 0xFF) == 0x01) authOk = true
                        else authRejected = true
                    }
                }
                if (authOk || authRejected) break
                Thread.sleep(150)
            }
            if (!authOk) {
                return Result(
                    null, null, session.sentFrames,
                    if (authRejected) "auth rejected" else "auth reply not seen"
                )
            }
            val (before, after) = work(session)
            return Result(before, after, session.sentFrames.toList(), null)
        } catch (e: Exception) {
            return Result(
                null, null, emptyList(),
                "session failed: ${e.message ?: e.javaClass.simpleName}"
            )
        } finally {
            try {
                gatt?.disconnect()
            } catch (e: Exception) {
                // Already gone.
            }
            try {
                gatt?.close()
            } catch (e: Exception) {
                // Already gone.
            }
        }
    }

    companion object {
        private val STATE_NAMES = mapOf(
            0x0 to "off", 0x4 to "turning off", 0x8 to "heating",
            0xC to "ventilation", 0xF to "error"
        )
        private val STEP_NAMES = mapOf(
            0 to "inactive", 1 to "fan/blowing", 3 to "igniting",
            5 to "running", 7 to "standby"
        )
        private val MODE_NAMES = mapOf(
            0 to "off", 1 to "temperature", 2 to "level", 3 to "ventilation"
        )

        /** The poller's proven decode: header and state-nibble
         *  gates, no checksum gate (the poller has decoded
         *  thousands of live frames this way). */
        fun decode(b: ByteArray): State? {
            if (b.size < 38) return null
            if ((b[0].toInt() and 0xFF) != 0x00 ||
                (b[1].toInt() and 0xFF) != 0x01
            ) return null
            val b20 = b[20].toInt() and 0xFF
            val hi = b20 shr 4
            val lo = b20 and 0x0F
            val stateName = STATE_NAMES[hi] ?: return null
            fun be16(off: Int): Int =
                ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)
            fun signed(signOff: Int, valOff: Int): Double {
                val v = be16(valOff) / 10.0
                return if ((b[signOff].toInt() and 0xFF) == 1) -v else v
            }
            val mode = b[21].toInt() and 0xFF
            val error = stateName == "error"
            return State(
                stateName = stateName,
                stepName = STEP_NAMES[lo] ?: "step $lo",
                mode = mode,
                modeName = MODE_NAMES[mode] ?: "mode $mode",
                setpoint = if (error) null else b[22].toInt() and 0xFF,
                fault = if (error) {
                    "E" + (b[22].toInt() and 0xFF).toString().padStart(2, '0')
                } else null,
                supplyVolts = be16(24) / 10.0,
                caseTemp = signed(26, 27),
                cabinTemp = signed(29, 30),
                unitFahrenheit = (b[37].toInt() and 0xFF) == 1,
                autoStartStop = b[23].toInt() and 0xFF
            )
        }
    }
}
