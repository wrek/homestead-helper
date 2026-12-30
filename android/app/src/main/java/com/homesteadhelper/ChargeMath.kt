package com.homesteadhelper

import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Charge math for the user's bank (v3.12): eight 12V 300Ah LiFePO4,
 * two in series, four parallel strings — a 24 V bank, 25.6 V
 * nominal, 1200 Ah, about 30.7 kWh. The Victron sense gives
 * voltage and temperature only, no current, so every figure here
 * is a voltage-only estimate and carries its uncertainty with it.
 *
 * Worked on the live record 2026-12-21 (4,004 readings, Dec 17-21)
 * before it was built, and re-verified against the store file
 * itself the same day: clean generator runs climb +0.55 to
 * +0.68 V/h (raw one-minute data; the dashboard page's smoothed
 * series reads slightly lower); overnight sag -0.03 to -0.16 V/h
 * (median discharging hour -0.156); at 25.81 V and a +0.204 V/h
 * trailing climb, time
 * to the 26.0 V charger cutoff came out 56 minutes, matching the
 * house dashboard's own prediction.
 *
 * Targets, both carried because they differ on this bank:
 * - charger cutoff ~26.0 V (the user, 2026-12-15: the generator
 *   charger stops at about 26 V, so on generator power the bank
 *   never reaches true full);
 * - true full 28.8-29.2 V on charge (14.4-14.6 V per battery);
 *   resting full about 27.2 V.
 */
object ChargeMath {

    // The bank's shape is configuration (Stage A):
    // these read the install's config document,
    // falling back to this bank's standing values.
    val CHARGER_CUTOFF_V: Double get() = Config.chargerCutoffV()
    val TRUE_FULL_LOW_V: Double get() = Config.chargerTargetV()
    val TRUE_FULL_HIGH_V: Double get() = Config.trueFullHighV()
    val RESTING_FULL_V: Double get() = Config.restingFullV()

    // Standard resting LiFePO4 state-of-charge curve for a 24 V
    // bank (published 12 V resting values doubled), volts to
    // percent, ascending. The middle is famously flat: a tenth of
    // a volt there is worth twenty points, which is why the band
    // below is wide and shown.
    private val CURVE get() = Config.socCurve()

    fun socPercent(volts: Double): Double {
        if (volts <= CURVE.first().first) return 0.0
        if (volts >= CURVE.last().first) return 100.0
        for (i in 1 until CURVE.size) {
            val (v1, p1) = CURVE[i]
            val (v0, p0) = CURVE[i - 1]
            if (volts <= v1) {
                return p0 + (p1 - p0) * (volts - v0) / (v1 - v0)
            }
        }
        return 100.0
    }

    /** Honest uncertainty on the SoC figure, in percentage
     *  points: a ±0.10 V reading swing (load sag and charge lift
     *  easily move terminal voltage that much) divided by the
     *  curve's local steepness, clamped to 4..25 points. */
    fun socBand(volts: Double): Double {
        val p = socPercent(volts)
        val lo = socPercent(volts - 0.10)
        val hi = socPercent(volts + 0.10)
        val spread = maxOf(p - lo, hi - p)
        return spread.coerceIn(4.0, 25.0)
    }

    /** Least-squares voltage slope in V per hour over the trailing
     *  window of the phone's reading history (ts, volts, tempC
     *  triples, oldest first). Null when the window holds too
     *  little to mean anything. */
    fun slopePerHour(
        hist: List<Triple<String, Double, Double>>,
        windowMinutes: Int = 60
    ): Double? {
        if (hist.size < 3) return null
        val zone = ZoneId.systemDefault()
        fun epoch(ts: String): Long = try {
            LocalDateTime.parse(ts).atZone(zone).toEpochSecond()
        } catch (e: Exception) {
            -1
        }
        val lastT = epoch(hist.last().first)
        if (lastT < 0) return null
        val pts = hist.mapNotNull {
            val t = epoch(it.first)
            if (t >= 0 && lastT - t <= windowMinutes * 60L) {
                t.toDouble() to it.second
            } else {
                null
            }
        }
        if (pts.size < 3) return null
        val spanH = (pts.last().first - pts.first().first) / 3600.0
        if (spanH < 0.1) return null
        val n = pts.size
        val mx = pts.sumOf { it.first } / n
        val my = pts.sumOf { it.second } / n
        var num = 0.0
        var den = 0.0
        for ((t, v) in pts) {
            num += (t - mx) * (v - my)
            den += (t - mx) * (t - mx)
        }
        if (den == 0.0) return null
        return num / den * 3600.0
    }

    /** Hours from volts to target at the given climb rate; null
     *  when the rate does not point at the target. Linear on
     *  purpose and labelled so: real charging tapers near full,
     *  so this is an optimistic floor, never a promise. */
    fun hoursTo(volts: Double, target: Double, slopeVh: Double): Double? {
        if (slopeVh <= 0.02) return null
        val h = (target - volts) / slopeVh
        return if (h > 0) h else 0.0
    }

    fun formatHours(h: Double): String = when {
        h < 1.0 -> "about ${(h * 60).toInt()} min"
        h < 10.0 -> "about %.1f h".format(h)
        else -> "about ${h.toInt()} h"
    }
}
