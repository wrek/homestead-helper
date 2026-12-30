package com.homesteadhelper

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The phone heater brain (v3.33): the user's standing heater
 * rules, run by the phone itself — the build he ordered
 * 2026-12-21 and re-ordered 2026-12-22 ("when the the desktop logger is
 * closed at night, you need to use our phones to control the
 * temperature"). The the desktop logger loop's logic, ported: band on
 * the TP357S cabin sensor as truth, presence-gated starts,
 * the away-ask, manual-wins suspension, the 475 °F case
 * ceiling, error restarts with the fuel code held out.
 * Nothing here is token-driven: it runs in the tracking
 * service, on the phone, and pushes its rows to the server.
 *
 * Arbitration with the the desktop logger: while the house feed's
 * heater state is fresh (the poller is awake), the phone
 * brain stands down and sends nothing automatic. When the
 * feed goes stale past three minutes, the phone polls the
 * heater itself over GATT and the brain runs. A manual
 * command from the Heater tab always runs — it is the
 * user's own tap — and is confirmed by read-back.
 *
 * Arbitration phone against phone (v3.44, the exact rule):
 * the unit serves ONE BLE connection, so two brains can
 * never send in the same session. A driving phone's own
 * GATT polls land as heater-state rows and keep the house
 * feed fresh, so the other phone's brain stands down by
 * the rule above. In the first minutes of a takeover, when
 * both phones may poll before either's rows reach the
 * feed, the first frame sent wins: the other brain sees a
 * setpoint it did not command, adopts it as baseline,
 * sends NOTHING in that session (adopt-and-observe), and
 * suspends itself on the next foreign change. The worst
 * case is one duplicated nudge step in the takeover
 * window; the band logic re-converges from there.
 *
 * Decision truth (v3.44): the TP357S cabin sensor ONLY —
 * this phone's own TempPro reads first, the house feed's
 * TP357S figure (dash.heater.cabin_temp_f, TP357S-sourced)
 * as the relay of the same sensor — freshest of the two
 * wins. The heater unit's own built-in sensor is NEVER a
 * decision input; it rides the rows as unit_temp_f, a
 * sanity figure only. (The 2026-12-24 07:30 band_nudge
 * was decided on the TP357S figure under this rule; the
 * confusion came from the rows, which carried the unit
 * sensor under the name cabin_temp_f. The rows are fixed:
 * phone rows now name the unit value unit_temp_f and put
 * the TP357S truth in cabin_temp_f.)
 *
 * Power (HeaterProtocol, the map of 2026-12-23): value
 * 01 is STOP, state-gated to a running unit; value 02 is
 * START, state-gated to a settled-off unit; both are
 * inert in the wrong state and during the shutdown
 * cycle. Start intents below send 02, stop intents send
 * 01, and every send is confirmed by read-back before
 * anything reports it landed.
 */
object HeaterBrain {

    private val TRUTH_MAC: String get() = Config.cabinMac()
    private val OUTDOOR_MAC: String get() = Config.outdoorMac()
    private const val FEED_STALE_S = 180L
    private const val STALE_TRUTH_S = 600L
    private const val NUDGE_MIN_MS = 300_000L
    private const val START_LEVEL = 3
    private const val MAX_START_ATTEMPTS = 3
    private const val CEILING_F = 475.0
    /** The local ask's re-raise floor (v3.79): two
     *  hours, or a further 2 F of fall, before the
     *  same episode may ask again. */
    private const val ASK_REPOST_MS = 7_200_000L
    private const val FUEL_FAULT = "E02"

    // The two-target law (Ticket 901, the user's order
    // 2026-12-28): the policy is a DAY target and a NIGHT
    // target; the band in force is the active target ±2,
    // derived, never entered. Day runs 06:00–20:00, night
    // 20:00–06:00 (the 20:00 start is the user's ruling of the
    // same evening). Mode comes from THIS phone's clock,
    // so the brain runs the law from the app alone with no
    // Internet (Ticket 895): the feed only syncs newer
    // policy rows down; it is never a decision dependency.
    private val DAY_TARGET_DEFAULT: Double get() = Config.policyDayDefault().toDouble()
    private val NIGHT_TARGET_DEFAULT: Double get() = Config.policyNightDefault().toDouble()
    private const val BAND_HALF_F = 2.0

    // Early catch (the user's rule, 2026-12-28; the mirror of
    // the the desktop logger loop's build of the same day): with the
    // heater off, project the floor crossing from the
    // indoor fall rate measured on this brain's own truth
    // ring and start ahead of it — this lead, this
    // headroom cap, this noise guard.
    private const val EC_LEAD_MS = 1_800_000L
    private const val EC_MAX_HEADROOM_F = 2.0
    private const val EC_RING_MS = 1_800_000L
    private const val EC_MIN_SPAN_MS = 300_000L
    private const val EC_MIN_FALL_F = 0.2
    private const val EC_PEAK_MS = 900_000L

    // The stale-record law (v3.69): an expectation this
    // brain has not confirmed within 15 minutes is a
    // stale record, and a mismatch against it is adopted,
    // never a suspension. A controlling brain confirms
    // its expectation at least this often by its own
    // cadence; a brain silent longer was not controlling.
    private const val EXPECT_STALE_MS = 900_000L

    // Manual-command TTL (2026-12-30, the user's safety
    // batch, Everyman item 2): a queued manual command
    // older than this dies unexecuted. A hand tap is a
    // decision about the heater as it stands when
    // tapped; minutes later the world it was aimed at
    // may be gone, and a stale queued start is the
    // sharpest form of the defect. The value is the user's
    // own ruling (2026-12-30): one minute, not the
    // fifteen the batch first shipped with.
    private const val MANUAL_CMD_TTL_MS = 60_000L

    // Pi-witness freshness (v3.74): the Pi posts its
    // witness fact on change and every five minutes;
    // a fact older than ten minutes is treated as
    // absent, so a dead Pi never suppresses the ask
    // forever.
    private const val WITNESS_FRESH_MS = 600_000L

    // Outdoor feed-forward (Ticket 895; spec
    // feedforward-prototype/ff-spec.md, the floor ruled
    // "as designed" by the user 2026-12-28): a level floor
    // from the outdoor read, plus a guarded drop-rate
    // bonus. The floor never starts a heater, never
    // lowers a level, and is void within the gate margin
    // of the band's top.
    private const val FF_STALE_MS = 600_000L
    private const val FF_GATE_MARGIN_F = 1.0
    private const val FF_FLOOR_CAP = 7
    private const val FF_RATE_WINDOW_MS = 7_200_000L
    private const val FF_RATE_THRESHOLD_FPH = -3.0
    private const val FF_RATE_GATE_MAX_OUTDOOR_F = 48.0
    private const val FF_RATE_RELEASE_FPH = -1.0
    private const val FF_RATE_RELEASE_MS = 1_800_000L

    private fun ffFloorLevel(outdoorF: Double): Int = when {
        outdoorF >= 50.0 -> 0
        outdoorF >= 45.0 -> 1
        outdoorF >= 40.0 -> 2
        outdoorF >= 35.0 -> 3
        outdoorF >= 30.0 -> 5
        outdoorF >= 25.0 -> 6
        else -> 7
    }
    private const val ALERT_CHANNEL_ID = "heater-alerts"

    private val fmt: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")

    private fun nowIso(): String = LocalDateTime.now().format(fmt)

    // ---------- policy, truth, feed ----------

    private data class Policy(
        val dayTarget: Double, val nightTarget: Double,
        val target: Double,
        val bandLow: Double, val bandHigh: Double,
        val loopOn: Boolean, val overrideLevel: Int?,
        val tsMs: Long = 0, val mode: String = "day",
        // The Pi-witness fact (v3.74), carried on the
        // feed's policy object from the loop-state seat,
        // where the Pi brain posts it: pi_witness (the
        // Pi hears the heater and the cabin sensor) and
        // pi_witness_ts (epoch seconds). Absent fields
        // read as no witness.
        val witness: Boolean = false,
        val witnessTsMs: Long = 0,
        // The master designation (v3.75): a seat fact on
        // the policy record naming the primary brain
        // ("desktop", "phone:<id>", "pi"); absent = no
        // designation, the standing hierarchy governs.
        val masterHolder: String? = null,
        val masterTsMs: Long = 0
    )

    /** The policy, read from THIS phone's seat (v3.68,
     *  the two-target law): the row carries a day target
     *  and a night target; the mode is computed from this
     *  phone's own clock on the fixed hours, and the band
     *  is the active target ±2, derived here and nowhere
     *  else. A row from before the target schema speaks
     *  bands: its targets are the band midpoints, so an
     *  old seat runs the same comfort until a new-format
     *  row lands. The feed's only policy role is syncing
     *  newer rows into this seat (feedAgeS) — with no
     *  Internet at all, this parse and the local clock
     *  are the whole of the law. */
    private fun policy(store: Store): Policy {
        var dayT = DAY_TARGET_DEFAULT
        var nightT = NIGHT_TARGET_DEFAULT
        var on = true
        var override: Int? = null
        var tsMs = 0L
        val cur = store.policyCurrent() ?: store.policyPending()
        if (cur != null) {
            try {
                val o = JSONObject(cur)
                fun bandMid(loKey: String, hiKey: String,
                            aLo: String, aHi: String): Double? {
                    val lo = when {
                        o.has(loKey) -> o.optDouble(loKey, Double.NaN)
                        o.has(aLo) -> o.optDouble(aLo, Double.NaN)
                        else -> Double.NaN
                    }
                    val hi = when {
                        o.has(hiKey) -> o.optDouble(hiKey, Double.NaN)
                        o.has(aHi) -> o.optDouble(aHi, Double.NaN)
                        else -> Double.NaN
                    }
                    return if (!lo.isNaN() && !hi.isNaN() && hi > lo)
                        (lo + hi) / 2.0 else null
                }
                dayT = if (o.has("day_target_f"))
                    o.optDouble("day_target_f", dayT)
                else bandMid("day_band_low_f", "day_band_high_f",
                    "band_low_f", "band_high_f") ?: dayT
                nightT = if (o.has("night_target_f"))
                    o.optDouble("night_target_f", nightT)
                else bandMid("night_band_low_f", "night_band_high_f",
                    "", "") ?: nightT
                on = o.optBoolean("loop_on", true)
                if (!o.isNull("override_level")) {
                    override = o.optInt("override_level")
                }
                // The row's own timestamp (v3.59): the
                // suspension release keys on it — a policy
                // written after a suspension was taken IS
                // the release, however brief the cycle.
                val tsText = o.optString("ts", "")
                if (tsText.isNotEmpty()) {
                    tsMs = try {
                        LocalDateTime.parse(tsText, fmt)
                            .atZone(ZoneId.systemDefault())
                            .toInstant().toEpochMilli()
                    } catch (e: Exception) {
                        0L
                    }
                }
            } catch (e: Exception) {
                // Corrupt saved policy; defaults stand.
            }
        }
        val hour = LocalDateTime.now().hour
        val mode = if (hour in 6 until 20) "day" else "night"
        val target = if (mode == "day") dayT else nightT
        var witness = false
        var witnessTsMs = 0L
        var masterHolder: String? = null
        var masterTsMs = 0L
        if (cur != null) {
            try {
                val o = JSONObject(cur)
                witness = o.optBoolean("pi_witness", false)
                val wts = o.optDouble("pi_witness_ts", 0.0)
                if (wts > 0) witnessTsMs = (wts * 1000).toLong()
                if (!o.isNull("master_holder")) {
                    val mh = o.optString("master_holder", "")
                    if (mh.isNotEmpty()) masterHolder = mh
                }
                val mts = o.optDouble("master_ts", 0.0)
                if (mts > 0) masterTsMs = (mts * 1000).toLong()
            } catch (e: Exception) {
                // No seat extras; reads as none present.
            }
        }
        return Policy(
            dayT, nightT, target,
            target - BAND_HALF_F, target + BAND_HALF_F,
            on, override, tsMs, mode,
            witness, witnessTsMs, masterHolder, masterTsMs
        )
    }

    /** The control lease (v3.52, the user's order 2026-12-25:
     *  the phone in the loop as a first-class controller).
     *  The lease rides the shared loop-state record and is
     *  republished inside the feed's policy object; its
     *  epochs are SECONDS, the the desktop logger loop's convention.
     *  A lease is honored only while its own expiry is in
     *  the future — leases lapse by the clock, never by
     *  whether either side can currently reach the feed. */
    private data class Lease(
        val holder: String, val sinceMs: Long,
        val untilMs: Long, val lastStepMs: Long,
        val lastSetpoint: Int?, val raw: JSONObject?
    )

    private fun lease(store: Store): Lease? {
        val cur = store.policyCurrent() ?: store.policyPending()
            ?: return null
        return try {
            val o = JSONObject(cur).optJSONObject("lease")
                ?: return null
            val holder = o.optString("holder", "")
            if (holder.isEmpty()) return null
            Lease(
                holder = holder,
                sinceMs = (o.optDouble("since", 0.0) * 1000).toLong(),
                untilMs = (o.optDouble("until", 0.0) * 1000).toLong(),
                lastStepMs = (o.optDouble(
                    "last_step_epoch", 0.0
                ) * 1000).toLong(),
                lastSetpoint = if (o.isNull("last_setpoint")) null
                    else o.optInt("last_setpoint"),
                raw = o
            )
        } catch (e: Exception) {
            null
        }
    }

    /** A cabin-truth read: the TP357S figure, its age,
     *  and the road it arrived by. */
    private data class Truth(
        val f: Double, val ageMs: Long, val src: String
    )

    /** The truth sensor's newest read: this phone's own
     *  TempPro reads of the cabin TP357S, or the house
     *  feed's TP357S figure seated by feedAgeS — the same
     *  sensor by either road; the fresher read wins.
     *  Null when neither road has ever produced a read. */
    private fun truth(store: Store): Truth? {
        val now = System.currentTimeMillis()
        var best: Truth? = null
        val latest = store.tempProLatest()
        val e = latest.optJSONObject(TRUTH_MAC)
        if (e != null) {
            val t = e.optLong("t", 0)
            val tempF = e.optDouble("temp_f", Double.NaN)
            if (t != 0L && !tempF.isNaN()) {
                best = Truth(tempF, now - t, "tp357s-phone")
            }
        }
        val fMs = store.feedCabinAirMs()
        if (fMs > 0) {
            val ff = store.feedCabinAirF()
            if (!ff.isNaN()) {
                val cand = Truth(ff, now - fMs, "tp357s-feed")
                if (best == null || cand.ageMs < best.ageMs) {
                    best = cand
                }
            }
        }
        return best
    }

    /** The outdoor read: this phone's own TempPro reads
     *  of the outdoor unit, or the house feed's relay of
     *  the same sensor seated by feedAgeS; the fresher
     *  read wins. Null when neither road has ever produced
     *  one — the feed-forward term's no_source state. */
    private fun outdoor(store: Store): Truth? {
        val now = System.currentTimeMillis()
        var best: Truth? = null
        val e = store.tempProLatest().optJSONObject(OUTDOOR_MAC)
        if (e != null) {
            val t = e.optLong("t", 0)
            val tempF = e.optDouble("temp_f", Double.NaN)
            if (t != 0L && !tempF.isNaN()) {
                best = Truth(tempF, now - t, "temppro-phone")
            }
        }
        val fMs = store.feedIbcMs()
        if (fMs > 0) {
            val ff = store.feedIbcF()
            if (!ff.isNaN()) {
                val cand = Truth(ff, now - fMs, "temppro-feed")
                if (best == null || cand.ageMs < best.ageMs) {
                    best = cand
                }
            }
        }
        return best
    }

    /** Append a [ms, f] sample to a brain-state ring and
     *  trim it to its window. The rings are the brain's
     *  own short memory: the truth ring feeds the early
     *  catch, the outdoor ring feeds the drop-rate term. */
    private fun ringPush(
        brain: JSONObject, key: String, sampleMs: Long,
        f: Double, windowMs: Long
    ): JSONArray {
        val out = JSONArray()
        val old = brain.optJSONArray(key)
        if (old != null) {
            for (i in 0 until old.length()) {
                val p = old.optJSONArray(i) ?: continue
                val t = p.optLong(0, 0)
                if (t > 0 && sampleMs - t <= windowMs) out.put(p)
            }
        }
        out.put(JSONArray().put(sampleMs).put(f))
        brain.put(key, out)
        return out
    }

    private fun ringRateFph(ring: JSONArray): Double? {
        if (ring.length() < 2) return null
        val first = ring.optJSONArray(0) ?: return null
        val last = ring.optJSONArray(ring.length() - 1)
            ?: return null
        val spanMs = last.optLong(0, 0) - first.optLong(0, 0)
        if (spanMs <= 0) return null
        return (last.optDouble(1, Double.NaN) -
            first.optDouble(1, Double.NaN)) /
            (spanMs / 3_600_000.0)
    }

    /** The early-catch projection (the user's rule,
     *  2026-12-28): minutes until the falling cabin
     *  crosses the band floor, on the truth ring's
     *  measured rate — or null when no catch is called
     *  for (no rate can speak, the cabin is not falling,
     *  the headroom is past the cap, or the crossing is
     *  beyond the lead). The rate is the fall from the
     *  ring's PEAK, timed from the peak's last stand —
     *  the moment the fall began — so a long flat
     *  stretch before the fall cannot dilute it (the
     *  first-to-last average's failure on the evening
     *  of 2026-12-28, mirrored from the the desktop logger loop's
     *  amended rule the same night). The peak is
     *  sought only in the trailing EC_PEAK_MS, so a
     *  cabin that dropped long ago and has sat flat
     *  since does not read as falling now. */
    private fun earlyCatchMinutes(
        brain: JSONObject, cabinF: Double, bandLow: Double
    ): Double? {
        val headroom = cabinF - bandLow
        if (headroom <= 0 || headroom > EC_MAX_HEADROOM_F) {
            return null
        }
        val ring = brain.optJSONArray("truth_hist")
            ?: return null
        if (ring.length() < 2) return null
        val last = ring.optJSONArray(ring.length() - 1)
            ?: return null
        val lastMs = last.optLong(0, 0)
        val lastF = last.optDouble(1, Double.NaN)
        if (lastF.isNaN()) return null
        var peak = Double.NEGATIVE_INFINITY
        for (i in 0 until ring.length()) {
            val p = ring.optJSONArray(i) ?: continue
            if (p.optLong(0, 0) < lastMs - EC_PEAK_MS) continue
            val f = p.optDouble(1, Double.NaN)
            if (!f.isNaN() && f > peak) peak = f
        }
        val fall = peak - lastF
        if (fall < EC_MIN_FALL_F) return null
        var peakMs = -1L
        for (i in 0 until ring.length()) {
            val p = ring.optJSONArray(i) ?: continue
            if (p.optLong(0, 0) >= lastMs) continue
            if (p.optDouble(1, Double.NaN) == peak &&
                p.optLong(0, 0) > peakMs
            ) {
                peakMs = p.optLong(0, 0)
            }
        }
        if (peakMs < 0) return null
        val spanMs = lastMs - peakMs
        if (spanMs < EC_MIN_SPAN_MS) return null
        val rateFph = fall / (spanMs / 3_600_000.0)
        if (rateFph <= 0) return null
        val mins = headroom / rateFph * 60.0
        return if (mins <= EC_LEAD_MS / 60_000.0) mins else null
    }

    /** The feed-forward snapshot for this tick (ff-spec
     *  §4/§6): the floor from the outdoor read, the
     *  drop-rate bonus with its release hysteresis, and
     *  the disable named when the term cannot run. The
     *  working is written into the brain state, from
     *  which the loop-state row carries it — every row,
     *  as the order requires. decide() reads the same
     *  snapshot when it composes a running demand. */
    private fun ffSnapshot(
        store: Store, brain: JSONObject, now: Long
    ) {
        val out = outdoor(store)
        if (out == null) {
            brain.put("ff_floor_level", 0)
            brain.put("ff_rate_bonus", 0)
            brain.put("ff_effective_floor", 0)
            brain.put("ff_outdoor_f", JSONObject.NULL)
            brain.put("ff_outdoor_age_s", JSONObject.NULL)
            brain.put("ff_rate_fph", JSONObject.NULL)
            brain.put("ff_active", false)
            brain.put("ff_disabled_reason", "no_source")
            brain.put("ff_bonus_on", false)
            return
        }
        // The ring records the read's OWN time, not the
        // tick's: a stale read re-seen every tick must not
        // masquerade as fresh samples in the rate window.
        ringPush(brain, "outdoor_hist", now - out.ageMs, out.f,
            FF_RATE_WINDOW_MS)
        val ring = brain.optJSONArray("outdoor_hist")
        val rate = if (ring != null) ringRateFph(ring) else null
        val stale = out.ageMs > FF_STALE_MS
        var bonus = if (brain.optBoolean("ff_bonus_on", false))
            1 else 0
        if (!stale && rate != null) {
            if (rate <= FF_RATE_THRESHOLD_FPH &&
                out.f <= FF_RATE_GATE_MAX_OUTDOOR_F
            ) {
                bonus = 1
                brain.put("ff_bonus_on", true)
                brain.remove("ff_release_since_ms")
            } else if (bonus == 1) {
                if (rate > FF_RATE_RELEASE_FPH) {
                    val since = brain.optLong(
                        "ff_release_since_ms", 0)
                    if (since == 0L) {
                        brain.put("ff_release_since_ms", now)
                    } else if (now - since >=
                        FF_RATE_RELEASE_MS
                    ) {
                        bonus = 0
                        brain.put("ff_bonus_on", false)
                        brain.remove("ff_release_since_ms")
                    }
                } else {
                    brain.remove("ff_release_since_ms")
                }
            }
        }
        if (stale) bonus = 0
        val floor = ffFloorLevel(out.f)
        brain.put("ff_floor_level", floor)
        brain.put("ff_rate_bonus", bonus)
        brain.put(
            "ff_effective_floor",
            minOf(10, minOf(floor, FF_FLOOR_CAP) + bonus)
        )
        brain.put("ff_outdoor_f", Math.round(out.f * 10) / 10.0)
        brain.put("ff_outdoor_age_s", out.ageMs / 1000)
        brain.put(
            "ff_rate_fph",
            if (rate == null) JSONObject.NULL
            else Math.round(rate * 100) / 100.0
        )
        brain.put("ff_active", !stale)
        brain.put(
            "ff_disabled_reason",
            if (stale) "stale" else JSONObject.NULL
        )
    }

    /** Age in seconds of the house feed's heater block, or
     *  null when the feed cannot be read at all (which the
     *  brain treats as stale: at night, with no road to the
     *  feed, the phone's own reads are the record). */
    /** Parse a feed timestamp (local ISO, no offset) to
     *  epoch milliseconds; -1 when it will not parse. */
    private fun isoMs(s: String?): Long {
        if (s.isNullOrEmpty()) return -1L
        return try {
            java.text.SimpleDateFormat(
                "yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US
            ).parse(s)?.time ?: -1L
        } catch (e: Exception) {
            -1L
        }
    }

    private fun feedAgeS(store: Store): Long? {
        return try {
            val conn = URL(
                Config.feedUrl()
            ).openConnection() as HttpURLConnection
            conn.connectTimeout = 4000
            conn.readTimeout = 4000
            val body = conn.inputStream.bufferedReader().readText()
            val dash = JSONObject(body).optJSONObject("dash")
            // The live policy rides the same fetch
            // (v3.43): the brain must pick up a band the
            // house seats without waiting for the app UI
            // to open, since the brain is the driver when
            // the laptop is off. Seat the feed row, and
            // as the current policy when it is the newest
            // and no local edit is waiting to upload —
            // the same rule MainActivity's fetch applies.
            val pol = dash?.optJSONObject("policy")
            if (pol != null && (pol.has("day_target_f") ||
                (pol.has("band_low_f") && pol.has("band_high_f")))
            ) {
                val pms = isoMs(pol.optString("ts"))
                store.setFeedPolicy(pol.toString(), pms)
                if (store.policyPending() == null) {
                    val curMs = isoMs(
                        try {
                            JSONObject(
                                store.policyCurrent() ?: "{}"
                            ).optString("ts")
                        } catch (e: Exception) {
                            null
                        }
                    )
                    if (pms > curMs) {
                        store.savePolicyCurrent(pol.toString())
                    }
                }
            }
            val heater = dash?.optJSONObject("heater")
                ?: return null
            // The shade card's heater code reads the feed
            // through this seat (v3.35). v3.40: the seat
            // also carries the case temperature, and its
            // timestamp is the READ's own time (now minus
            // the feed's stated age), so the Sensor tab's
            // heater card can show the state with its true
            // age from the seat alone.
            val age = heater.optLong("age_s", -1)
            store.setHeaterFeedView(
                heater.optString("state", ""),
                heater.optString("mode", ""),
                heater.optInt("setpoint", -1),
                heater.optDouble("case_temp_f", Double.NaN),
                if (age >= 0) System.currentTimeMillis() - age * 1000
                else System.currentTimeMillis()
            )
            // The feed's cabin figure is the TP357S read
            // (v3.44): seat it with its own read time so
            // truth() can use it as the relay of the same
            // sensor when this phone has not heard the
            // sensor itself. The unit's own sensor figure
            // (unit_temp_f) is never seated as cabin truth.
            val cf = heater.optDouble("cabin_temp_f", Double.NaN)
            if (!cf.isNaN()) {
                var cms = isoMs(heater.optString("cabin_temp_ts"))
                if (cms <= 0 && age >= 0) {
                    cms = System.currentTimeMillis() - age * 1000
                }
                if (cms > 0) store.setFeedCabinAir(cf, cms)
            }
            // The feed's outdoor read (v3.68): seat it with
            // its own read time so the feed-forward term
            // can run on the relay when this phone has not
            // heard the outdoor sensor itself — the same
            // relay pattern as the cabin truth.
            val ibc = dash?.optJSONObject("temppro")
                ?.optJSONObject("ibc")
            if (ibc != null) {
                val of = ibc.optDouble("temp_f", Double.NaN)
                val oms = isoMs(ibc.optString("ts"))
                if (!of.isNaN() && oms > 0) {
                    store.setFeedIbc(of, oms)
                }
            }
            if (age >= 0) age else null
        } catch (e: Exception) {
            null
        }
    }

    // ---------- rows ----------

    /** A heater-state row from a GATT read. Field law
     *  (v3.44): the unit's own built-in sensor rides as
     *  unit_temp_f and NOTHING else; cabin_temp_f carries
     *  the TP357S truth read the brain holds, or null when
     *  it holds none — the unit figure is never presented
     *  as cabin temperature in a phone row. */
    private fun stateRow(
        st: HeaterGatt.State, truth: Truth?
    ): JSONObject {
        val row = JSONObject()
        row.put("kind", "heater-state")
        row.put("ts", nowIso())
        row.put("state", st.label)
        row.put("mode", st.modeName)
        row.put(
            "setpoint",
            if (st.setpoint == null) JSONObject.NULL else st.setpoint
        )
        row.put("supply_v", st.supplyVolts)
        row.put("case_temp_f", Math.round(st.caseF * 10) / 10.0)
        row.put("unit_temp_f", Math.round(st.cabinF * 10) / 10.0)
        if (truth != null) {
            row.put(
                "cabin_temp_f", Math.round(truth.f * 10) / 10.0
            )
            row.put("temp_f", Math.round(truth.f * 10) / 10.0)
            row.put(
                "temp_c",
                Math.round((truth.f - 32) * 5 / 9 * 10) / 10.0
            )
            row.put("cabin_temp_src", truth.src)
        } else {
            row.put("cabin_temp_f", JSONObject.NULL)
            row.put("temp_f", JSONObject.NULL)
            row.put("temp_c", JSONObject.NULL)
        }
        row.put("unit", if (st.unitFahrenheit) "F" else "C")
        row.put(
            "auto_start_stop",
            when (st.autoStartStop) {
                1 -> "enabled"
                2 -> "disabled"
                else -> st.autoStartStop.toString()
            }
        )
        row.put("src", "phone-gatt")
        return row
    }

    private fun controlRow(
        store: Store, source: String, action: String,
        frames: List<String>, before: HeaterGatt.State?,
        after: HeaterGatt.State?, confirmed: Boolean,
        decision: String, truth: Truth?
    ) {
        val row = JSONObject()
        row.put("kind", "heater-control")
        row.put("ts", nowIso())
        row.put("src", source)
        row.put("phone_id", store.phoneId())
        row.put("action", action)
        row.put("frames", frames.joinToString(","))
        row.put("decision", decision)
        row.put("confirmed", confirmed)
        // The decision's cabin evidence, named at the top
        // of the record (v3.44): the TP357S figure the
        // decision ran on, its age, and its road — so the
        // row can never again be read as decided on the
        // unit's own sensor.
        if (truth != null) {
            row.put(
                "cabin_truth_f", Math.round(truth.f * 10) / 10.0
            )
            row.put("cabin_truth_age_s", truth.ageMs / 1000)
            row.put("cabin_truth_src", truth.src)
        }
        row.put(
            "presence",
            JSONObject()
                .put("home", true)
                .put("source", "ble-range")
                .put("via", store.phoneId())
        )
        if (before != null) {
            row.put("before", stateRow(before, truth))
        }
        if (after != null) {
            row.put("after", stateRow(after, truth))
        }
        store.logHeaterControl(row.toString())
    }

    private fun loopStateRow(
        store: Store, brain: JSONObject, decision: String,
        feedAgeS: Long?, truth: Truth?,
        leaseJson: JSONObject? = null
    ) {
        val state = JSONObject()
        state.put("ts", nowIso())
        state.put("src", "phone-brain")
        state.put("phone_id", store.phoneId())
        state.put("decision", decision)
        if (truth != null) {
            state.put(
                "cabin_truth_f", Math.round(truth.f * 10) / 10.0
            )
            state.put("cabin_truth_age_s", truth.ageMs / 1000)
            state.put("cabin_truth_src", truth.src)
        }
        state.put(
            "feed_age_s",
            if (feedAgeS == null) JSONObject.NULL else feedAgeS
        )
        state.put("suspended", brain.optBoolean("suspended", false))
        // The day/night mode the policy carries (v3.63;
        // v3.68: computed from this phone's own clock in
        // policy()): posted so the night's operation is
        // auditable in the record beside the decision.
        state.put("policy_mode", policy(store).mode)
        // The feed-forward term's working (v3.68, ff-spec
        // §6): every row carries it, so the first cold
        // night proves the term in the server stores.
        for (k in listOf(
            "ff_floor_level", "ff_rate_bonus",
            "ff_effective_floor", "ff_outdoor_f",
            "ff_outdoor_age_s", "ff_rate_fph", "ff_active",
            "ff_disabled_reason"
        )) {
            state.put(k, if (brain.has(k)) brain.get(k)
                else JSONObject.NULL)
        }
        state.put(
            "last_commanded_setpoint",
            if (brain.isNull("last_cmd_setpoint")) JSONObject.NULL
            else brain.optInt("last_cmd_setpoint")
        )
        state.put(
            "pending_ask",
            if (brain.isNull("pending_ask")) JSONObject.NULL
            else brain.optJSONObject("pending_ask")
        )
        // The lease rides every loop-state post this phone
        // makes (v3.52): its own claim when it just acted,
        // otherwise the lease exactly as read this tick, so
        // a whole-state seat never silently drops the other
        // controller's claim.
        if (leaseJson != null) state.put("lease", leaseJson)
        val row = JSONObject()
        row.put("kind", "heater-loop-state")
        row.put("state", state)
        store.logHeaterLoopState(row.toString())
        // The brain board's heartbeat (v3.75): this
        // brain is running and control-eligible. The
        // feed builder surfaces the newest heartbeat
        // per brain as dash.brains, which is what the
        // designation interface reads eligibility from.
        val hb = JSONObject()
        hb.put("kind", "brain-heartbeat")
        hb.put("brain_id", "phone:" + store.phoneId())
        hb.put("ts", nowIso())
        hb.put("control_eligible", true)
        hb.put("build", "android")
        store.logHeaterLoopState(hb.toString())
    }

    // ---------- notifications ----------

    private fun notify(ctx: Context, id: Int, title: String, text: String) {
        try {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                ALERT_CHANNEL_ID, "Heater alerts",
                NotificationManager.IMPORTANCE_HIGH
            )
            nm.createNotificationChannel(channel)
            val n = android.app.Notification.Builder(ctx, ALERT_CHANNEL_ID)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(android.app.Notification.BigTextStyle().bigText(text))
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .build()
            nm.notify(id, n)
        } catch (e: Exception) {
            // A failed notification never blocks control.
        }
    }

    // ---------- the tick ----------

    /** One brain cycle, from the service's minute cadence on
     *  a background thread. Never throws. Returns true when
     *  the tick sent frames or ran a manual command, so the
     *  service can drain the upload queues at once and a
     *  lease claim reaches the server in seconds (v3.52). */
    fun tick(ctx: Context, store: Store): Boolean {
        return try {
            runTick(ctx, store)
        } catch (e: Exception) {
            // The brain failing silent for one cycle beats the
            // brain taking the tracking service down with it.
            false
        }
    }

    private fun runTick(ctx: Context, store: Store): Boolean {
        val now = System.currentTimeMillis()
        val gatt = HeaterGatt(ctx)

        // 1) A manual command from the Heater tab runs first,
        //    whatever the feed says: it is the user's own tap.
        //    Manual commands stand outside the control lease,
        //    as a hand always has.
        val pending = store.heaterCmdPending()
        if (pending != null) {
            store.clearHeaterCmdPending()
            // TTL (2026-12-30 safety batch): a queued
            // command whose age cannot be proven fresh
            // — no ts, or older than the TTL — dies
            // here, unexecuted, with the result line
            // saying so.
            val cmdTs = try {
                JSONObject(pending).optLong("ts", 0L)
            } catch (e: Exception) {
                0L
            }
            if (cmdTs <= 0L || now - cmdTs > MANUAL_CMD_TTL_MS) {
                store.setHeaterCmdResult(
                    "That command expired before it could " +
                        "be sent (queued over a minute " +
                        "ago). Nothing was sent.",
                    now
                )
                return true
            }
            val after = runManual(ctx, store, gatt, pending, now)
            if (after != null) {
                accountManualStep(store, after, now)
            }
            return true
        }

        // 2) The feed fetch seats the fresh policy, and the
        //    control lease rides inside it (v3.52).
        val age = feedAgeS(store)
        val pol = policy(store)
        val leaseNow = lease(store)
        val ownHolder = "phone:" + store.phoneId()
        val brain = loadBrain(store)
        // The update boundary (v3.69): the first tick of a
        // new build re-baselines. A brain state written by
        // an older build holds an expectation the heater
        // has since moved away from under other authority
        // (tonight's case: the the desktop logger loop ran the evening
        // while this brain slept through its own update,
        // and the woken brain read the the desktop logger's level as a
        // stranger's hand and paused itself on a false
        // positive). Whatever stands is the baseline:
        // clear any standing suspension and let the next
        // session adopt the standing state through the
        // rebaseline road — silently, no notification.
        val myVc = try {
            val info = ctx.packageManager
                .getPackageInfo(ctx.packageName, 0)
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                info.longVersionCode.toInt()
            } else {
                @Suppress("DEPRECATION") info.versionCode
            }
        } catch (e: Exception) {
            0
        }
        if (myVc > 0 && brain.optInt("brain_vc", 0) != myVc) {
            brain.put("brain_vc", myVc)
            brain.put("suspended", false)
            brain.remove("suspended_policy_ts")
            brain.put("rebaseline", true)
        }
        // the user's release for a suspension: cycle the policy
        // off, then on. TWO roads clear it (v3.59). The
        // original road watches for the off-to-on transition
        // — but the brain samples the policy on its tick
        // cadence through a feed that itself republishes
        // minutely, so a human-speed cycle (the user's ran two
        // seconds on 2026-12-25) never appears in any
        // sample and the edge is lost. The durable road
        // keys on the policy's own timestamp: a suspension
        // records the timestamp of the policy standing when
        // it was taken, and any NEWER policy row is the
        // release — a fresh policy is a deliberate act on
        // the user's own surfaces, which is what the cycle was
        // always meant to signal. A suspension with no
        // recorded marker predates this mechanism (every
        // suspension was taken by an older build) and
        // releases on the first tick that sees it.
        val seenOn = brain.optBoolean("policy_on_seen", false)
        val suspMarker = brain.optLong("suspended_policy_ts", 0)
        val release = (pol.loopOn && !seenOn) ||
            (brain.optBoolean("suspended", false) &&
                (suspMarker == 0L ||
                    (pol.tsMs > suspMarker && pol.loopOn)))
        if (release) {
            brain.put("suspended", false)
            brain.remove("suspended_policy_ts")
            brain.put("ceiling_notified", false)
            brain.put("gave_up", false)
            brain.put("start_attempts", 0)
            brain.put("pending_restart", false)
            // A release accepts the heater AS IT STANDS
            // (v3.60): the hand state that caused the
            // suspension is the new baseline, not fresh
            // evidence. Without this, the first decide()
            // after a release reads the standing setpoint
            // against the brain's stale expectation and
            // suspends again on the very change the
            // release was meant to forgive — the release
            // would never take. decide() consumes this
            // flag as an adopt-and-observe cycle.
            brain.put("rebaseline", true)
        }
        brain.put("policy_on_seen", pol.loopOn)
        val truthPair = truth(store)
        // The brain's short memory (v3.68): the truth ring
        // the early catch projects from, and the
        // feed-forward snapshot whose working rides every
        // loop-state row this tick posts.
        if (truthPair != null) {
            ringPush(brain, "truth_hist", now - truthPair.ageMs,
                truthPair.f, EC_RING_MS)
        }
        ffSnapshot(store, brain, now)

        // 3) Master designation (v3.75, the user 2026-12-30;
        //    design: heater-app/master-designation-
        //    design.md): a seat fact on the policy. When
        //    another brain is designated and is not proven
        //    absent, this phone evaluates and observes —
        //    designation names the primary; the absence
        //    law still governs standing in. Failover's one
        //    readable road today is a Pi designee whose
        //    witness fact is positively stale (a timestamp
        //    that exists and is old); any other designee
        //    is obeyed, because a judge that cannot read
        //    liveness cannot declare absence.
        val masterHolder = pol.masterHolder
        if (masterHolder != null && masterHolder != ownHolder) {
            val piAbsent = masterHolder == "pi" &&
                pol.witnessTsMs > 0 &&
                now - pol.witnessTsMs > 900_000L
            if (!piAbsent) {
                saveBrain(store, brain)
                loopStateRow(
                    store, brain, "observe_not_master", age,
                    truthPair, leaseNow?.raw
                )
                return false
            }
        }

        // 3b) The lease arbitration (v3.52): while the the desktop logger
        //    holds an unexpired claim, this phone evaluates
        //    and observes. It posts its standing with the
        //    lease carried forward, sends nothing
        //    band-related, and leaves the heater's one
        //    Bluetooth connection to the holder.
        if (leaseNow != null &&
            leaseNow.holder.startsWith("desktop") &&
            leaseNow.untilMs > now
        ) {
            saveBrain(store, brain)
            loopStateRow(
                store, brain, "observe_katana_lease", age,
                truthPair, leaseNow.raw
            )
            return false
        }

        // 4) Feed fresh, no claim of this phone's, and the
        //    feed's own picture shows no need: a quiet hold,
        //    no session. A session opens when a command may
        //    be due — truth outside the band, an override
        //    unmet, the heater off in the cold, or the case
        //    at the ceiling — or whenever the feed is stale,
        //    which is the old failover road, unchanged.
        val feedFresh = age != null && age <= FEED_STALE_S
        if (feedFresh && leaseNow?.holder != ownHolder) {
            val fState = store.heaterFeedState() ?: ""
            val fSet = store.heaterFeedSetpoint()
            val fCase = store.heaterFeedCaseF()
            val truthFresh = truthPair != null &&
                truthPair.ageMs <= STALE_TRUTH_S * 1000
            // The gate's terms (v3.68): the band terms as
            // always, plus the two anticipatory ones — a
            // feed-forward floor above the standing level
            // while the cabin is inside the gate margin,
            // and an early catch due on a falling cabin
            // with the heater off.
            val ffFloor = brain.optInt("ff_effective_floor", 0)
            val ffNeed = brain.optBoolean("ff_active", false) &&
                ffFloor > 0 && fSet in 0..9 && ffFloor > fSet &&
                truthFresh && truthPair!!.f <= pol.bandHigh -
                    FF_GATE_MARGIN_F
            val ecNeed = fState.startsWith("off") && truthFresh &&
                earlyCatchMinutes(brain, truthPair!!.f,
                    pol.bandLow) != null
            val need = pol.loopOn && (
                (truthFresh &&
                    (truthPair!!.f <= pol.bandLow ||
                        truthPair.f > pol.bandHigh)) ||
                (pol.overrideLevel != null && fSet >= 0 &&
                    fSet != pol.overrideLevel) ||
                (fState.startsWith("off") && truthFresh &&
                    truthPair!!.f <= pol.bandLow) ||
                ffNeed || ecNeed ||
                (!fCase.isNaN() && fCase >= 475.0)
            )
            if (!need) {
                saveBrain(store, brain)
                return false
            }
        }

        // 5) The phone reads the heater itself, and — when the
        //    loop is armed — decides and acts in the same
        //    session.
        var decision = "poll_only"
        var acted = false
        var claimLease: JSONObject? = null
        // A driver session rides the poller's gap too
        // (v3.54), whenever the poller is live to dodge.
        if (feedFresh) awaitPollerGap(store, 50_000)
        var sessionError: String? = null
        // Session retry (v3.79): a session that fails
        // or starves is retried twice inside the tick
        // before the tick may call it no-contact —
        // the user's standing law for this heater is retry
        // a couple of times before giving up, and the
        // failures this answers were contention-shaped
        // (a one-connection device; another client's
        // session lasts seconds). One failure no
        // longer raises an ask on its own.
        fun attemptSession(): HeaterGatt.Result =
            gatt.sessionWithWork { s ->
            val before = s.poll()
            if (before == null) {
                decision = "no_heater_contact" +
                    if (s.lastUnmatched.isNotEmpty())
                        " rx[" + s.lastUnmatched.joinToString(",") + "]"
                    else ""
                null to null
            } else if (!pol.loopOn) {
                decision = "loop_off"
                before to null
            } else {
                val d = decide(
                    ctx, store, brain, pol, before, truthPair, now,
                    leaseNow
                )
                decision = d.label
                var after: HeaterGatt.State? = null
                if (d.frames.isNotEmpty()) {
                    acted = true
                    claimLease = claimFor(
                        store, brain, leaseNow, ownHolder, d, now
                    )
                    for (f in d.frames) {
                        s.send(f)
                        Thread.sleep(300)
                    }
                    Thread.sleep(d.settleMs)
                    after = s.poll()
                    // A start that took gets its level set in
                    // the same session.
                    if (d.thenSetLevel != null && after != null &&
                        !after.off && after.setpoint != d.thenSetLevel
                    ) {
                        s.send(HeaterProtocol.setLevelFrame(d.thenSetLevel))
                        Thread.sleep(1200)
                        after = s.poll()
                    }
                    controlRow(
                        store, "phone-brain", d.action, s.sentFrames,
                        before, after, d.confirmedBy(after), d.label,
                        truthPair
                    )
                }
                applyDecision(store, brain, d, before, after, now, pol.tsMs)
                before to after
            }
        }
        var result = attemptSession()
        var sessionAttempts = 1
        while ((result.error != null ||
                result.before == null) &&
            sessionAttempts < 3
        ) {
            Thread.sleep(3_000)
            result = attemptSession()
            sessionAttempts++
        }
        store.noteGattOutcome(
            result.before != null || result.after != null,
            result.error, now
        )
        sessionError = result.error

        val seen = result.after ?: result.before
        if (seen != null) {
            store.saveHeaterGattLatest(
                stateRow(seen, truthPair).toString(), now
            )
            store.logHeaterStatus(stateRow(seen, truthPair).toString())
            // The ask clears when the heater is running or the
            // cabin has recovered.
            if (!brain.isNull("pending_ask") &&
                (seen.running ||
                    (truthPair != null && truthPair.f >= pol.bandLow))
            ) {
                brain.put("pending_ask", JSONObject.NULL)
            }
            // Unwatched burn: running, and this phone has not
            // heard the heater's own beacon for a stretch —
            // it is leaving (or has left) the heater behind.
            val advAge = now - store.heaterLastMs()
            if (seen.running && advAge > 600_000L &&
                !brain.optBoolean("unwatched_notified", false)
            ) {
                brain.put("unwatched_notified", true)
                notify(
                    ctx, 8, "Heater running, phone out of range",
                    "The cabin heater is running (${seen.label}, " +
                        "case ${seen.caseF.toInt()} °F) and this phone " +
                        "has not heard it for ${advAge / 60000} minutes. " +
                        "Last read ${seen.cabinF.toInt()} °F at the unit."
                )
            }
            if (!seen.running) brain.put("unwatched_notified", false)
        } else if (sessionError != null) {
            decision = "no_heater_contact"
            // 4) The away-ask: the cabin needs heat, the loop
            //    is armed, no phone is in range to light it.
            maybeRaiseAsk(ctx, store, brain, pol, truthPair, now)
        }
        saveBrain(store, brain)
        loopStateRow(
            store, brain, decision, age, truthPair,
            claimLease ?: leaseNow?.raw
        )
        return acted
    }

    /** Build this phone's lease claim after a command
     *  decision (v3.52). Epochs in SECONDS, the shared
     *  record's convention. A tenure caps at 30 minutes:
     *  the last send of a capped tenure lets the claim
     *  lapse at once, so the the desktop logger can take the next
     *  need — the mirror of the loop's rule. */
    private fun claimFor(
        store: Store, brain: JSONObject, read: Lease?,
        ownHolder: String, d: Decision, now: Long
    ): JSONObject {
        var sinceMs = now
        if (read != null && read.holder == ownHolder &&
            read.sinceMs > 0
        ) {
            sinceMs = read.sinceMs
        } else if (brain.optLong("lease_since_ms", 0) > 0 &&
            brain.optLong("lease_until_ms", 0) > now
        ) {
            sinceMs = brain.optLong("lease_since_ms")
        }
        val capped = now - sinceMs >= 1_800_000L
        val untilMs = if (capped) now else now + 900_000L
        brain.put("lease_since_ms", sinceMs)
        brain.put("lease_until_ms", untilMs)
        val o = JSONObject()
        o.put("holder", ownHolder)
        o.put("since", sinceMs / 1000.0)
        o.put("until", untilMs / 1000.0)
        if (read != null && read.lastStepMs > 0) {
            o.put("last_step_epoch", read.lastStepMs / 1000.0)
            if (read.lastSetpoint != null) {
                o.put("last_setpoint", read.lastSetpoint)
            }
            o.put("last_mode", "level")
        }
        var recorded = false
        if (d.action == "set_level" && d.markSetpoint != null) {
            o.put("last_step_epoch", now / 1000.0)
            o.put("last_setpoint", d.markSetpoint)
            o.put("last_mode", "level")
            recorded = true
        } else if (d.thenSetLevel != null) {
            // A start's level is a commanded step too:
            // record it, so the start stands accounted in
            // the shared record and no other controller
            // reads the running heater as a stranger's
            // work (the user's accounting law, 2026-12-28).
            o.put("last_step_epoch", now / 1000.0)
            o.put("last_setpoint", d.thenSetLevel)
            o.put("last_mode", "level")
            recorded = true
        }
        if (recorded) o.put("last_step_by", ownHolder)
        return o
    }

    private fun maybeRaiseAsk(
        ctx: Context, store: Store, brain: JSONObject, pol: Policy,
        truthPair: Truth?, now: Long
    ) {
        // The gate and the wording live in AskGate
        // (v3.74): the ask states the session failure as
        // itself, never a presence claim, and a fresh
        // Pi-witness fact suppresses it — while the Pi
        // hears the house, phone absence is a control
        // question, not a presence fact (the user's rule,
        // 2026-12-30).
        val tp = truthPair ?: return
        val witnessFresh = pol.witness && pol.witnessTsMs > 0 &&
            now - pol.witnessTsMs <= WITNESS_FRESH_MS
        // Episode hysteresis (v3.79): the ask clears on
        // any successful session (the heater is running),
        // so an intermittent failure pattern re-raised
        // it on one persisting below-band episode —
        // twice in one morning, 2026-12-30. The
        // away-ask law (no re-ask without material
        // change) now binds the local ask too: a
        // re-raise needs two hours since the last ask
        // or a cabin fallen a further 2 F below the
        // last ask's reading.
        val lastAskMs = brain.optLong("last_ask_ms", 0)
        val lastAskCabin = brain.optDouble(
            "last_ask_cabin_f", Double.NaN)
        if (lastAskMs > 0 &&
            now - lastAskMs < ASK_REPOST_MS &&
            (lastAskCabin.isNaN() ||
                tp.f > lastAskCabin - 2.0)
        ) return
        if (!AskGate.shouldRaise(
                pol.loopOn, tp.f, pol.bandLow, tp.ageMs,
                STALE_TRUTH_S * 1000,
                !brain.isNull("pending_ask"),
                witnessFresh
            )
        ) return
        val ask = JSONObject()
        ask.put("id", "ask-" + now)
        ask.put("ts", nowIso())
        ask.put("cabin_f", tp.f)
        ask.put("reason", AskGate.reason())
        brain.put("pending_ask", ask)
        brain.put("last_ask_ms", now)
        brain.put("last_ask_cabin_f", tp.f)
        notify(
            ctx, 5, AskGate.title(),
            AskGate.body(tp.f, pol.bandLow)
        )
    }

    // ---------- manual commands ----------

    /** Connection handoff by timing (v3.54). The the desktop logger
     *  poller connects once a minute inside a scoped
     *  session and disconnects — its own source states the
     *  one-connection rule — so the channel stands free
     *  for most of every minute; but while its session is
     *  live, a phone session can link yet never get a poll
     *  answered (2026-12-25 17:56, twice). This heater
     *  advertises while connected, so beacon hearing says
     *  nothing about GATT room. The poller's last completed
     *  read is already seated on this phone (heaterFeedMs,
     *  from the feed): when that read is fresh, the gap is
     *  open and a session may start; when it is aging
     *  toward the next minute, the poller's next session
     *  is imminent — wait for its read to land and the gap
     *  to reopen. The wait is capped by the caller and
     *  never becomes a veto: on timeout the session runs
     *  anyway, with the poll/retry logic behind it. */
    private fun awaitPollerGap(store: Store, maxWaitMs: Long) {
        val feedMs = store.heaterFeedMs()
        if (feedMs <= 0) return
        val ageMs = System.currentTimeMillis() - feedMs
        if (ageMs < 0 || ageMs <= 25_000L) return
        val waitMs = if (ageMs <= 55_000L) 62_000L - ageMs
            else 8_000L
        try {
            Thread.sleep(minOf(waitMs, maxWaitMs))
        } catch (e: InterruptedException) {
            // A cut-short wait still leaves the session's
            // own retries behind it; proceed.
        }
        feedAgeS(store)
    }

    /** Account for a confirmed manual command (the user's
     *  accounting law, 2026-12-28): a change issued
     *  through this app is the system changing its own
     *  heater, and it is written down as such in both
     *  places the judges look — this brain's own
     *  expectation, so its next session does not read
     *  its own app's command as a stranger's hand; and
     *  the shared record's step accounting (the lease's
     *  last_step fields, author "phone-app"), so the
     *  the desktop logger loop adopts it instead of suspending.
     *  The lease's holder and tenure are NOT touched: a
     *  manual command claims no control, it only signs
     *  its work. (The hole this closes: manual commands
     *  ran lease-exempt and unrecorded, so a level the user
     *  set in the app tripped both brains — his words:
     *  "It was changed by my app.") */
    private fun accountManualStep(
        store: Store, after: HeaterGatt.State, now: Long
    ) {
        val brain = loadBrain(store)
        if (after.running && after.setpoint != null) {
            brain.put("last_cmd_power", "on")
            brain.put("last_cmd_setpoint", after.setpoint)
        } else if (after.off) {
            brain.put("last_cmd_power", "off")
            brain.put("last_cmd_setpoint", JSONObject.NULL)
        }
        brain.put("last_cmd_ms", now)
        brain.put("last_confirmed_ms", now)
        saveBrain(store, brain)
        val read = lease(store)
        val o = JSONObject()
        o.put(
            "holder",
            read?.holder ?: ("phone:" + store.phoneId())
        )
        o.put("since", (read?.sinceMs ?: now) / 1000.0)
        o.put("until", (read?.untilMs ?: now) / 1000.0)
        o.put("last_step_epoch", now / 1000.0)
        if (after.off) {
            o.put("last_setpoint", after.setpoint ?: 0)
            o.put("last_mode", "off")
        } else if (after.setpoint != null) {
            o.put("last_setpoint", after.setpoint)
            o.put("last_mode", "level")
        }
        o.put("last_step_by", "phone-app")
        loopStateRow(store, brain, "manual_step", null,
            truth(store), o)
    }

    private fun runManual(
        ctx: Context, store: Store, gatt: HeaterGatt,
        pendingJson: String, now: Long
    ): HeaterGatt.State? {
        val truthNow = truth(store)
        var action = ""
        var value: Int? = null
        try {
            val o = JSONObject(pendingJson)
            action = o.optString("action", "")
            if (!o.isNull("value")) value = o.optInt("value")
        } catch (e: Exception) {
            store.setHeaterCmdResult("That command did not parse; nothing was sent.", now)
            return null
        }
        // Ride the poller's gap before the first session
        // (v3.54): a manual command is the user's hand, and
        // its worst wait here is 25 seconds — against the
        // standing alternative of a flat not-sent.
        awaitPollerGap(store, 25_000)
        var confirmed = false
        var notSent = false
        var gated = false
        var detail = ""
        var confirmedAfter: HeaterGatt.State? = null
        val attempt = { gatt.sessionWithWork { s ->
            confirmedAfter = null
            var before = s.poll()
            if (before == null) {
                // One failed poll used to abort the command
                // here with a "Sent, not confirmed" result
                // even though nothing was ever sent (fixed
                // v3.50): the first poll can race the
                // session's auth/notify setup, or another
                // controller's live session. Settle and poll
                // once more in the same session first.
                Thread.sleep(1500)
                before = s.poll()
            }
            if (before == null) {
                detail = "the heater did not answer a status poll" +
                    if (s.lastUnmatched.isNotEmpty())
                        " (it sent frames we do not recognize: " +
                            s.lastUnmatched.joinToString(", ") + ")"
                    else ""
                notSent = true
                // A failed attempt is a house event too:
                // log it (no frames, unconfirmed) instead
                // of leaving the control log silent.
                controlRow(
                    store, "phone-app", action, s.sentFrames,
                    null, null, false, "manual", truthNow
                )
                null to null
            } else {
                // Safety gates (2026-12-30, the user's safety
                // batch, Everyman item 2): a manual command
                // that would run the heater passes the same
                // gates as the automatic decision, in
                // decide()'s order — ceiling, fault state,
                // stale truth — before anything is sent.
                // "off" is never gated: turning the heater
                // off is always allowed. The ceiling gate
                // here is deliberately stricter than
                // decide()'s cut predicate (which requires
                // the unit running): a case already at the
                // ceiling is no state to start into,
                // running or not.
                if (action == "on" || action == "level") {
                    val gateText = when {
                        before.caseF >= CEILING_F ->
                            "the heater case is at " +
                                "${before.caseF.toInt()} F, at " +
                                "or over the " +
                                "${CEILING_F.toInt()} F safety " +
                                "ceiling"
                        before.error ->
                            "the heater is reporting error " +
                                (before.fault ?: "E??")
                        truthNow == null ||
                            truthNow.ageMs >
                                STALE_TRUTH_S * 1000 ->
                            "there is no fresh cabin " +
                                "temperature read to judge by"
                        else -> null
                    }
                    if (gateText != null) {
                        gated = true
                        notSent = true
                        detail = gateText
                        controlRow(
                            store, "phone-app", action,
                            s.sentFrames, before, null, false,
                            "manual_gated", truthNow
                        )
                        return@sessionWithWork null to null
                    }
                }
                var after: HeaterGatt.State? = null
                when (action) {
                    "on" -> {
                        s.send(HeaterProtocol.family0E04Frame(2))
                        Thread.sleep(2500)
                        after = s.poll()
                        if (after != null && !after.off &&
                            value != null && after.setpoint != value
                        ) {
                            s.send(HeaterProtocol.setLevelFrame(value))
                            Thread.sleep(1200)
                            after = s.poll()
                        }
                        confirmed = after != null && !after.off
                        detail = after?.let {
                            "the heater reads ${it.label}" +
                                (if (it.setpoint != null) ", setpoint ${it.setpoint}" else "")
                        } ?: "no read-back"
                    }
                    "off" -> {
                        s.send(HeaterProtocol.family0E04Frame(1))
                        Thread.sleep(2500)
                        after = s.poll()
                        confirmed = after != null &&
                            (after.off || after.turningOff)
                        detail = after?.let {
                            "the heater reads ${it.label}"
                        } ?: "no read-back"
                    }
                    "level" -> {
                        val n = value ?: 0
                        if (n in 1..10) {
                            s.send(HeaterProtocol.setLevelFrame(n))
                            Thread.sleep(1200)
                            after = s.poll()
                            confirmed = after != null && after.setpoint == n
                            detail = after?.let {
                                "the heater reads setpoint ${it.setpoint}"
                            } ?: "no read-back"
                        } else {
                            detail = "level must be 1-10"
                        }
                    }
                    else -> detail = "unknown action"
                }
                if (after != null) {
                    store.saveHeaterGattLatest(
                        stateRow(after, truthNow).toString(), now
                    )
                    store.logHeaterStatus(
                        stateRow(after, truthNow).toString()
                    )
                }
                controlRow(
                    store, "phone-app", action, s.sentFrames,
                    before, after, confirmed, "manual", truthNow
                )
                if (confirmed) confirmedAfter = after
                before to after
            }
        } }
        var result = attempt()
        var retried = false
        if (notSent && !gated && result.error == null) {
            // The double-poll failure's standing cause is a
            // collision with the the desktop logger poller's minutely
            // session (v3.53): the heater serves one
            // connection, and a phone session that lands on
            // the poller's minute can connect yet never get
            // a poll answered — the tell in the record is
            // the poller's own read slipping late that
            // minute (2026-12-25 17:56: the phone's attempts
            // failed at :09 and again at :18 while the
            // poller's read slipped from :03 to :16). Wait
            // out the poller's slot and run one fresh
            // session mid-minute before declaring not-sent.
            Thread.sleep(20_000)
            confirmed = false
            notSent = false
            detail = ""
            result = attempt()
            retried = true
        }
        val text = when {
            result.error != null ->
                "Could not reach the heater: ${result.error}. Nothing was sent."
            confirmed ->
                "Confirmed by the heater: $detail." +
                    (if (retried) " The first session got no " +
                        "answer; the retry landed it." else "")
            gated ->
                "Not sent: $detail. Nothing was sent."
            notSent ->
                "Not sent: $detail (tried twice" +
                    (if (retried) ", waited 20 seconds and " +
                        "tried a fresh session" else "") +
                    "). Nothing was sent."
            detail.isNotEmpty() ->
                "Sent, not confirmed: $detail."
            else -> "Sent, not confirmed."
        }
        store.setHeaterCmdResult(text, System.currentTimeMillis())
        return confirmedAfter
    }

    // ---------- the brain's decision ----------

    private data class Decision(
        val label: String,
        val action: String,
        val frames: List<ByteArray>,
        val settleMs: Long = 1500,
        val thenSetLevel: Int? = null,
        val markSuspended: Boolean = false,
        val markPower: String? = null,
        val markSetpoint: Int? = null,
        val markNudge: Boolean = false,
        val markStartAttempt: Boolean = false,
        val markPendingRestart: Boolean? = null,
        val markGaveUp: Boolean = false
    ) {
        fun confirmedBy(after: HeaterGatt.State?): Boolean {
            if (after == null) return false
            return when (action) {
                "power_on" -> !after.off
                "power_off" -> after.off || after.turningOff
                "set_level" -> after.setpoint == markSetpoint
                else -> false
            }
        }
    }

    private fun decide(
        ctx: Context, store: Store, brain: JSONObject, pol: Policy,
        st: HeaterGatt.State, truthPair: Truth?,
        now: Long, leaseNow: Lease? = null
    ): Decision {
        // The case ceiling overrides everything, suspension
        // included: cut first, sort it out after.
        if (st.caseF >= CEILING_F && st.running) {
            if (!brain.optBoolean("ceiling_notified", false)) {
                brain.put("ceiling_notified", true)
                notify(
                    ctx, 3, "Heater case ceiling trip",
                    "Case temperature ${st.caseF.toInt()} °F reached the " +
                        "${CEILING_F.toInt()} °F ceiling. The phone brain " +
                        "is cutting the heater and pausing. When the " +
                        "case has cooled, Resume automatic control " +
                        "on the Heater tab hands control back."
                )
            }
            return Decision(
                label = "ceiling_trip", action = "power_off",
                frames = listOf(HeaterProtocol.family0E04Frame(1)),
                settleMs = 2500, markSuspended = true, markPower = "off"
            )
        }

        // Errors: logged and surfaced every time. The fuel-
        // suspect code gets no restart, only the flag. Other
        // codes get the restart path while attempts remain:
        // a power-off reset now, the relight on a later cycle
        // once the unit reads off.
        if (st.error) {
            val fault = st.fault ?: "E??"
            if (fault != brain.optString("last_fault", "")) {
                brain.put("last_fault", fault)
                notify(
                    ctx, 4, "Heater error $fault",
                    "The cabin heater reports error $fault " +
                        "(case ${st.caseF.toInt()} °F). " +
                        if (fault == FUEL_FAULT) {
                            "That code is the fuel-suspect code: no " +
                                "restart will be tried. Check the fuel."
                        } else {
                            "The phone brain will try the restart path."
                        }
                )
            }
            if (fault == FUEL_FAULT) {
                return Decision("error_fuel", "none", emptyList())
            }
            val attempts = brain.optInt("start_attempts", 0)
            if (attempts < MAX_START_ATTEMPTS &&
                !brain.optBoolean("pending_restart", false)
            ) {
                return Decision(
                    label = "error_reset", action = "power_off",
                    frames = listOf(HeaterProtocol.family0E04Frame(1)),
                    settleMs = 2500, markPower = "off",
                    markPendingRestart = true, markStartAttempt = true
                )
            }
            return Decision("error_wait", "none", emptyList())
        }

        // (The v3.64 no-band-in-force branch is retired by
        // the two-target law: a target is always in force,
        // day or night by the clock, so there is no mode
        // "off" for this parse to produce.)

        // Manual wins: a state the brain did not command and
        // cannot explain suspends it until the user releases it
        // (the Resume button, or a fresh policy write).
        val suspended = brain.optBoolean("suspended", false)
        if (!suspended) {
            // Rebaseline after a release (v3.60): adopt the
            // standing state as the brain's expectation and
            // observe one cycle, exactly as a first sight
            // does — the release has already judged the
            // hand change; decide() does not judge it again.
            if (brain.optBoolean("rebaseline", false)) {
                brain.put("rebaseline", false)
                if (st.running && st.setpoint != null) {
                    brain.put("last_cmd_setpoint", st.setpoint)
                    brain.put("last_cmd_power", "on")
                } else {
                    brain.put("last_cmd_power", "off")
                    brain.put("last_cmd_setpoint", JSONObject.NULL)
                }
                brain.put("last_cmd_ms", now)
                brain.put("last_confirmed_ms", now)
                return Decision("adopt_observe", "none", emptyList())
            }
            val lastPower = brain.optString("last_cmd_power", "")
            val lastSet = if (brain.isNull("last_cmd_setpoint")) null
            else brain.optInt("last_cmd_setpoint")
            val lastCmdMs = brain.optLong("last_cmd_ms", 0)
            val grace = now - lastCmdMs > 90_000L
            // The stale-record law (v3.69): a mismatch is a
            // hand change only when this brain WATCHED its
            // expectation stand recently — it confirmed the
            // standing state within EXPECT_STALE_MS, or
            // commanded it. An expectation that has sat
            // unconfirmed longer than that is a stale
            // record: while this brain was not watching,
            // another authorized controller (the the desktop logger
            // under the lease, the other phone) may have
            // moved the heater as its right, and a hand may
            // have too — the brain cannot tell them apart,
            // so it adopts the standing state as the new
            // baseline, silently. (2026-12-28: the woken
            // v3.68 brain read the the desktop logger's evening of
            // levels against a pre-update record and
            // paused on a false positive.)
            val lastConfirmedMs =
                brain.optLong("last_confirmed_ms", lastCmdMs)
            val expectStale =
                now - lastConfirmedMs > EXPECT_STALE_MS
            // The accounting check (the user's general law,
            // 2026-12-28, widening the stale-record law):
            // before any judgment, the shared record is
            // asked who authored the standing state. A
            // step another house controller recorded in
            // the lease, newer than this brain's own last
            // command, accounts for the change: it is the
            // system changing its own heater, adopted
            // wherever a stale record is adopted, and for
            // the same reason. When attribution is
            // genuinely impossible the same default
            // applies — adopt-and-observe, never block:
            // auto must not trip over its own system.
            val foreignStep = leaseNow != null &&
                leaseNow.holder.isNotEmpty() &&
                leaseNow.holder != "phone:" + store.phoneId() &&
                leaseNow.lastStepMs > lastCmdMs
            if (grace && lastPower == "off" && st.running &&
                (foreignStep || expectStale)
            ) {
                brain.put("last_cmd_power", "on")
                if (st.setpoint != null) {
                    brain.put("last_cmd_setpoint", st.setpoint)
                }
                brain.put("last_cmd_ms", now)
                brain.put("last_confirmed_ms", now)
                return Decision("adopt_observe", "none", emptyList())
            }
            if (grace && lastPower == "off" && st.running) {
                notify(
                    ctx, 7, "Heater control paused",
                    "The heater is running but the phone brain last " +
                        "turned it off: a hand started it. Automatic " +
                        "control is paused — put it back any time " +
                        "with Resume automatic control on the " +
                        "Heater tab."
                )
                return Decision(
                    "manual_suspend", "none", emptyList(),
                    markSuspended = true
                )
            }
            if (grace && lastPower == "on" && st.running &&
                lastSet != null && st.setpoint != null &&
                st.setpoint != lastSet &&
                (foreignStep || expectStale)
            ) {
                brain.put("last_cmd_setpoint", st.setpoint)
                brain.put("last_cmd_ms", now)
                brain.put("last_confirmed_ms", now)
                return Decision("adopt_observe", "none", emptyList())
            }
            if (grace && lastPower == "on" && st.running &&
                lastSet != null && st.setpoint != null &&
                st.setpoint != lastSet
            ) {
                notify(
                    ctx, 7, "Heater control paused",
                    "The heater's setpoint is ${st.setpoint} but the " +
                        "phone brain last set $lastSet: a hand changed " +
                        "it. Automatic control is paused — put it " +
                        "back any time with Resume automatic " +
                        "control on the Heater tab."
                )
                return Decision(
                    "manual_suspend", "none", emptyList(),
                    markSuspended = true
                )
            }
            // First sight of a running heater: adopt its
            // setpoint as the baseline, so a later hand-change
            // is visible against it — and send NOTHING in
            // this session (adopt-and-observe, v3.44). The
            // state may be another driver's work (the other
            // phone, the vendor app, a hand); a brain that
            // has just adopted a foreign state watches one
            // full cycle before it may act on it. This is
            // what makes the phone-against-phone tiebreak
            // exact: first frame wins, the other brain
            // adopts and observes.
            if (lastPower.isEmpty() && st.running && st.setpoint != null) {
                brain.put("last_cmd_setpoint", st.setpoint)
                brain.put("last_cmd_power", "on")
                brain.put("last_cmd_ms", now)
                brain.put("last_confirmed_ms", now)
                return Decision("adopt_observe", "none", emptyList())
            }
            // A sighting that MATCHES the expectation
            // confirms it: the freshness the stale-record
            // law above judges by is earned here, cycle by
            // cycle, while this brain is watching.
            val matches = (lastPower == "off" && !st.running) ||
                (lastPower == "on" && st.running &&
                    (lastSet == null || st.setpoint == lastSet))
            if (matches) brain.put("last_confirmed_ms", now)
        }
        if (brain.optBoolean("suspended", false)) {
            return Decision("suspended", "none", emptyList())
        }

        // Stale truth freezes the loop at its last setting.
        if (truthPair == null || truthPair.ageMs > STALE_TRUTH_S * 1000) {
            return Decision("stale_truth_freeze", "none", emptyList())
        }
        val truthF = truthPair.f

        // A restart the error path asked for: the unit has
        // finished its reset and reads off; relight it.
        if (st.off && brain.optBoolean("pending_restart", false)) {
            return Decision(
                label = "error_relight", action = "power_on",
                frames = listOf(HeaterProtocol.family0E04Frame(2)),
                settleMs = 2500, markPower = "on",
                thenSetLevel = pol.overrideLevel ?: START_LEVEL,
                markPendingRestart = false
            )
        }

        // Running: band nudges in level mode, one step per
        // five minutes, or the override level held.
        if (st.running) {
            brain.put("start_attempts", 0)
            brain.put("gave_up", false)
            if (st.mode != 2) {
                return Decision("hold_mode", "none", emptyList())
            }
            if (st.stepName == "igniting") {
                return Decision("hold_igniting", "none", emptyList())
            }
            val set = st.setpoint ?: return Decision(
                "hold", "none", emptyList()
            )
            // The five-minute step clamp is shared across
            // controllers (v3.52): a step the the desktop logger took
            // inside the window, recorded on the lease, is
            // not repeated from this phone.
            val sharedDue = leaseNow == null ||
                leaseNow.lastStepMs <= 0 ||
                leaseNow.holder.startsWith("phone") ||
                now - leaseNow.lastStepMs >= NUDGE_MIN_MS
            val nudgeDue = now - brain.optLong("last_nudge_ms", 0) >=
                NUDGE_MIN_MS && sharedDue
            // Demand composition (v3.68): the feedback
            // demand from the band, then the feed-forward
            // floor may raise it — never lower it, and
            // never inside the gate margin of the band's
            // top, where the step-down owns the cycle
            // (ff-spec §5). The override, the user's own hold,
            // stands above both, as it always has.
            var demand = when {
                truthF < pol.bandLow -> set + 1
                truthF > pol.bandHigh -> set - 1
                else -> set
            }
            var floored = false
            if (pol.overrideLevel == null &&
                brain.optBoolean("ff_active", false) &&
                truthF <= pol.bandHigh - FF_GATE_MARGIN_F
            ) {
                val eff = brain.optInt("ff_effective_floor", 0)
                if (eff > demand) {
                    demand = eff
                    floored = true
                }
            }
            val target = pol.overrideLevel ?: demand
            val clamped = target.coerceIn(1, 10)
            if (clamped != set && nudgeDue) {
                return Decision(
                    label = when {
                        pol.overrideLevel != null -> "override_set"
                        floored -> "ff_floor"
                        else -> "band_nudge"
                    },
                    action = "set_level",
                    frames = listOf(HeaterProtocol.setLevelFrame(clamped)),
                    settleMs = 1200, markSetpoint = clamped,
                    markNudge = true
                )
            }
            return Decision("hold", "none", emptyList())
        }

        // Turning off: let the blow cycle finish.
        if (st.turningOff) {
            return Decision("wait_shutdown", "none", emptyList())
        }

        // Off: start when the cabin is below the band. This
        // phone is in the heater's range — it just connected —
        // which is the home evidence the start rule asks for,
        // and the start is logged with it on the control row.
        if (st.off) {
            // Early catch (v3.68): a falling cabin whose
            // projected floor crossing is inside the lead
            // starts now, while there is still headroom —
            // the floor is caught, not chased.
            val ecMins = if (pol.overrideLevel == null)
                earlyCatchMinutes(brain, truthF, pol.bandLow)
            else null
            // The floor is the start line (the user,
            // 2026-12-28): AT the floor the heater
            // starts, not only below it.
            val wantHeat = truthF <= pol.bandLow ||
                pol.overrideLevel != null || ecMins != null
            if (!wantHeat) {
                brain.put("start_attempts", 0)
                return Decision("off_no_need", "none", emptyList())
            }
            val attempts = brain.optInt("start_attempts", 0)
            if (attempts >= MAX_START_ATTEMPTS) {
                if (!brain.optBoolean("gave_up", false)) {
                    notify(
                        ctx, 6, "Heater start gave up",
                        "The cabin is at ${truthF.toInt()} °F and the " +
                            "heater did not light after $MAX_START_ATTEMPTS " +
                            "tries. It will not be tried again until the " +
                            "cabin recovers or you tap Resume " +
                            "automatic control on the Heater tab."
                    )
                }
                return Decision(
                    "start_gave_up", "none", emptyList(),
                    markGaveUp = true
                )
            }
            return Decision(
                label = if (ecMins != null &&
                    truthF > pol.bandLow) "early_catch"
                    else "start",
                action = "power_on",
                frames = listOf(HeaterProtocol.family0E04Frame(2)),
                settleMs = 2500, markPower = "on",
                thenSetLevel = pol.overrideLevel ?: START_LEVEL,
                markStartAttempt = true
            )
        }

        return Decision("hold", "none", emptyList())
    }

    private fun applyDecision(
        store: Store, brain: JSONObject, d: Decision,
        before: HeaterGatt.State, after: HeaterGatt.State?,
        now: Long, polTsMs: Long = 0
    ) {
        if (d.markSuspended) {
            brain.put("suspended", true)
            // The release marker (v3.59): the timestamp of
            // the policy standing as this suspension is
            // taken. A newer policy row releases it.
            if (polTsMs > 0) {
                brain.put("suspended_policy_ts", polTsMs)
            }
        }
        if (d.frames.isNotEmpty()) {
            brain.put("last_cmd_ms", now)
            brain.put("last_confirmed_ms", now)
            if (d.markPower != null) brain.put("last_cmd_power", d.markPower)
            if (d.markSetpoint != null) {
                brain.put("last_cmd_setpoint", d.markSetpoint)
            }
            if (d.thenSetLevel != null && after != null && !after.off) {
                brain.put("last_cmd_setpoint", d.thenSetLevel)
            }
            if (d.markNudge) brain.put("last_nudge_ms", now)
            if (d.markStartAttempt) {
                brain.put(
                    "start_attempts",
                    brain.optInt("start_attempts", 0) + 1
                )
            }
        }
        if (d.markPendingRestart != null) {
            brain.put("pending_restart", d.markPendingRestart)
        }
        if (d.markGaveUp) brain.put("gave_up", true)
        if (after != null && after.running) {
            brain.put("start_attempts", 0)
            brain.put("gave_up", false)
            brain.put("ceiling_notified", false)
        }
    }

    private fun loadBrain(store: Store): JSONObject {
        val raw = store.brainState() ?: return JSONObject()
        return try {
            JSONObject(raw)
        } catch (e: Exception) {
            JSONObject()
        }
    }

    private fun saveBrain(store: Store, brain: JSONObject) {
        store.setBrainState(brain.toString())
    }
}
