#!/usr/bin/env python3
"""Homestead Pi brain - the automatic heater controller.

Safety batch inheritance (2026-12-30, the owner's
authorization, Everyman items 1-2): this brain's
decide() already applies the automatic gates in the
phone's order (case ceiling, then fault state, then
the stale-truth freeze). When the control phase is
built, any queued external command surface added
here inherits the phone's two manual-path laws
verbatim: a 1-minute TTL (60 seconds — the owner's
ruling 2026-12-30, superseding the safety batch's
initial 15 minutes) after which a queued command
dies unexecuted, and the same three gates
(ceiling, fault, stale truth) passed before a
command executes. Neither exists here yet because
shadow has no command path at all.

The phone brain's law, ported line for line from
HeaterBrain.kt (decide, earlyCatchMinutes, ffSnapshot),
running on pi-store. It decides and logs every cycle but
NEVER actuates: no GATT, no commands. Its would-be
actions are recorded with the stance that produced them.

Stance (lease discipline, the owner's hierarchy 2026-12-28 -
the brain lives in the app; everything else is a
stand-in):
  PHONE_HOLDING  a live lease is held by a phone
  PHONE_RECENT   no live lease, but phone activity
                 inside the standing 900 s threshold
  STANDIN        the phone brain is genuinely absent;
                 only here would the Pi act (phase 4),
                 and only here does would_act turn true

Inputs:
  truth    the listener's own TP357S cabin read
           (/var/log/homestead-pi/inventory.json)
  outdoor  own IBC hearing first, the feed's relay
           second - the phone's order
  policy   the the server seat, read from live.json every
           cycle (targets, override, lease); mode and
           band are computed from THIS machine's clock
           off the seat's targets, as the phone does
  heater   the feed's heater block (whoever polled last;
           in phase 4 the Pi reads GATT itself when it
           holds the stand-in)
  presence the owner's phone on the home LAN by ARP, OR the
           Pi-witness (the owner's rule, 2026-12-30): while
           the listener hears the heater and the cabin
           sensor, the Pi is the always-in-range witness
           and phone absence is a control question, not
           a presence fact. Starts are presence-gated on
           the combined fact; stops never are. Both
           facts are logged separately every cycle.

State: /var/log/homestead-pi/brain-state.json
Log:   /var/log/homestead-pi/brain.jsonl, one row/cycle
"""

import json
import math
import os
import subprocess
import sys
import time
import urllib.request
from datetime import datetime, timezone
from zoneinfo import ZoneInfo

TZ = ZoneInfo("America/New_York")
STATE_DIR = "/var/log/homestead-pi"
FEED_URL = "https://example.com/live.json"
CYCLE_S = 60

TRUTH_ADDR = "00:00:00:00:00:30"
OUTDOOR_ADDR = "00:00:00:00:00:31"
HEATER_ADDR = "00:00:00:00:00:10"
WITNESS_FRESH_S = 120
PRIMARY_PHONE_IP = "192.168.1.100"
PRIMARY_PHONE_MAC = "00:00:00:00:00:40"

# Runtime configuration: the designated config
# document (/etc/homestead-pi/config.json,
# hh-config/1) overrides every installation fact
# above when it speaks; the constants are the
# pre-document values, identical by construction
# (config migration, Pi Stage A). Source carries
# no deployment's facts as its working copy.
import piconfig
FEED_URL = piconfig.feed_url(FEED_URL)
TRUTH_ADDR = piconfig.sensor_addr("indoor", TRUTH_ADDR)
BANK_ADDR = piconfig.victron_addr("home", "00:00:00:00:00:20")
OUTDOOR_ADDR = piconfig.sensor_addr("outdoor", OUTDOOR_ADDR)
HEATER_ADDR = piconfig.heater_addr(HEATER_ADDR)
PRIMARY_PHONE_IP, PRIMARY_PHONE_MAC = piconfig.presence_phone(
    PRIMARY_PHONE_IP, PRIMARY_PHONE_MAC)

CEILING_F = 475.0
FUEL_FAULT = "E02"
START_LEVEL = 3
MAX_START_ATTEMPTS = 3
STALE_TRUTH_MS = 600_000
# Chad's backup-truth calibration (2026-12-31): the
# cabin-two battery temperature sensor "reads a little
# high so it needs to have 5 degrees removed from it."
# One named constant; adjusted here only.
BATTERY_TRUTH_OFFSET_F = 5.0
NUDGE_MIN_MS = 300_000
EXPECT_STALE_MS = 900_000
# Heater-view freshness (2027-01-01): decide() freezes
# when the view is older than HV_FRESH_MS. The master's
# self-poll must therefore ALWAYS land before the view
# dies: trigger age + one cycle of slack < the fresh
# line. The night of 2026-12-31 the trigger was 180 s
# with a 240 s minimum interval - a constants mismatch
# that guaranteed one blind (frozen) cycle in every
# poll gap: 162 stale_heater_freeze decisions between
# 21:38 and 08:36 while the cabin held its band.
HV_FRESH_MS = 180_000
POLL_TRIGGER_AGE_S = 90
POLL_MIN_INTERVAL_MS = 120_000
ABSENT_MS = 900_000
BAND_HALF_F = 2.0
# Chad's ruling (2026-12-30, after the 77-degree
# overrun): "Cut outright only a few degrees above
# the band top." Seated at 3.0 F above the band
# top, named to Chad in the landed report so he
# can correct the number: at or above band_high +
# CUT_MARGIN_F a running heater is cut outright;
# between the band top and the margin the
# step-down stands.
CUT_MARGIN_F = 3.0
# Chad's companion ruling (2026-12-30): "you can
# also start it at 5 or 10 if needed to catch
# up." The full range is the master's immediate
# choice in both directions. "Needed to catch
# up" is judged at light time by the cabin's
# deficit below the band floor: 4.0 F or more
# under -> start at 10; 2.0 F or more under ->
# start at 5; an early catch projected to reach
# the floor within 15 minutes (a fast fall) ->
# start at 5; otherwise the standing start
# level. The thresholds are named in the landed
# report for Chad to correct.
# Chad's tight-hold ruling (2026-12-30): "never
# let it get near the bands try to keep a
# single temp." The seated target is the
# temperature to HOLD; the band edges are hard
# limits, not the operating range. Correction
# begins on a small deviation from target -
# seated here at 1.0 F either side, named in
# the landed report for Chad to correct: below
# target - 1 the demand steps up, above
# target + 1 it steps down, and a stopped
# heater lights at target - 1 rather than
# waiting for the floor. The band keeps its
# remaining jobs: the outright cut above it
# and the start law's floor references.
HOLD_DEADBAND_F = 1.0
# Chad's ruling, 2026-12-31 20:49: "my phone should
# only override for an hour max. the PI is the
# controller. It needs to be on AUTO." A phone's
# manual act holds the controller for at most one
# hour from the act itself; on expiry the hold
# releases and AUTO resumes on its own. (The
# 15-minute phone window runs inside this hour:
# window first, then the hold, then AUTO.) A hand
# at the unit's own panel is not a phone act and
# keeps the standing precedence.
PHONE_HOLD_MAX_MS = 3_600_000
CATCHUP_HIGH_DEFICIT_F = 4.0
CATCHUP_MID_DEFICIT_F = 2.0
CATCHUP_EC_MINUTES = 15


def start_level_for(truth_f, band_low, ec_minutes,
                    override):
    """The level a start lights at (Chad's
    catch-up ruling, 2026-12-30). An override
    still names its own level."""
    if override is not None:
        return override, "override"
    deficit = band_low - truth_f
    if deficit >= CATCHUP_HIGH_DEFICIT_F:
        return 10, "catchup_deficit_high"
    if deficit >= CATCHUP_MID_DEFICIT_F:
        return 5, "catchup_deficit_mid"
    if ec_minutes is not None and \
            ec_minutes <= CATCHUP_EC_MINUTES:
        return 5, "catchup_fast_fall"
    return START_LEVEL, "standard"
DAY_TARGET_DEFAULT = 71.0
NIGHT_TARGET_DEFAULT = 68.0

EC_LEAD_MS = 1_800_000
EC_MAX_HEADROOM_F = 2.0
EC_RING_MS = 1_800_000
EC_MIN_SPAN_MS = 300_000
EC_MIN_FALL_F = 0.2
EC_PEAK_MS = 900_000

FF_STALE_MS = 600_000
FF_GATE_MARGIN_F = 1.0
FF_FLOOR_CAP = 7
FF_RATE_WINDOW_MS = 7_200_000
FF_RATE_THRESHOLD_FPH = -3.0
FF_RATE_GATE_MAX_OUTDOOR_F = 48.0
FF_RATE_RELEASE_FPH = -1.0
FF_RATE_RELEASE_MS = 1_800_000

OWN_HOLDER = "pi"


def now_ms():
    return int(time.time() * 1000)


def now_iso():
    return datetime.now(timezone.utc).astimezone().isoformat(
        timespec="seconds"
    )


def log_row(obj):
    obj = dict(obj)
    obj["ts"] = now_iso()
    line = json.dumps(obj)
    print(line, flush=True)
    try:
        with open(f"{STATE_DIR}/brain.jsonl", "a") as f:
            f.write(line + "\n")
    except Exception:
        pass


def load_state():
    try:
        with open(f"{STATE_DIR}/brain-state.json") as f:
            return json.load(f)
    except Exception:
        return {}


def save_state(st):
    tmp = f"{STATE_DIR}/brain-state.json.tmp"
    with open(tmp, "w") as f:
        json.dump(st, f)
    os.replace(tmp, f"{STATE_DIR}/brain-state.json")


def ring_push(st, key, sample_ms, f, window_ms):
    ring = [p for p in st.get(key, [])
            if p[0] > 0 and sample_ms - p[0] <= window_ms]
    ring.append([sample_ms, f])
    st[key] = ring
    return ring


def ring_rate_fph(ring):
    if len(ring) < 2:
        return None
    span = ring[-1][0] - ring[0][0]
    if span <= 0:
        return None
    return (ring[-1][1] - ring[0][1]) / (span / 3_600_000.0)


def ff_floor_level(outdoor_f):
    if outdoor_f >= 50:
        return 0
    if outdoor_f >= 45:
        return 1
    if outdoor_f >= 40:
        return 2
    if outdoor_f >= 35:
        return 3
    if outdoor_f >= 30:
        return 5
    if outdoor_f >= 25:
        return 6
    return 7


def early_catch_minutes(st, cabin_f, band_low):
    headroom = cabin_f - band_low
    if headroom <= 0 or headroom > EC_MAX_HEADROOM_F:
        return None
    ring = st.get("truth_hist") or []
    if len(ring) < 2:
        return None
    last_ms, last_f = ring[-1]
    peak = None
    for t, f in ring:
        if t < last_ms - EC_PEAK_MS:
            continue
        if peak is None or f > peak:
            peak = f
    if peak is None:
        return None
    fall = peak - last_f
    if fall < EC_MIN_FALL_F:
        return None
    peak_ms = -1
    for t, f in ring:
        if t >= last_ms:
            continue
        if f == peak and t > peak_ms:
            peak_ms = t
    if peak_ms < 0:
        return None
    span = last_ms - peak_ms
    if span < EC_MIN_SPAN_MS:
        return None
    rate = fall / (span / 3_600_000.0)
    if rate <= 0:
        return None
    mins = headroom / rate * 60.0
    return mins if mins <= EC_LEAD_MS / 60_000.0 else None


def ff_snapshot(st, outdoor, now):
    """outdoor: (temp_f, age_ms, source) or None."""
    if outdoor is None:
        st.update({
            "ff_floor_level": 0, "ff_rate_bonus": 0,
            "ff_effective_floor": 0, "ff_outdoor_f": None,
            "ff_outdoor_age_s": None, "ff_rate_fph": None,
            "ff_active": False,
            "ff_disabled_reason": "no_source",
            "ff_bonus_on": False,
        })
        return
    f, age_ms, _src = outdoor
    ring_push(st, "outdoor_hist", now - age_ms, f,
              FF_RATE_WINDOW_MS)
    rate = ring_rate_fph(st.get("outdoor_hist") or [])
    stale = age_ms > FF_STALE_MS
    bonus = 1 if st.get("ff_bonus_on") else 0
    if not stale and rate is not None:
        if rate <= FF_RATE_THRESHOLD_FPH and \
                f <= FF_RATE_GATE_MAX_OUTDOOR_F:
            bonus = 1
            st["ff_bonus_on"] = True
            st.pop("ff_release_since_ms", None)
        elif bonus == 1:
            if rate > FF_RATE_RELEASE_FPH:
                since = st.get("ff_release_since_ms", 0)
                if since == 0:
                    st["ff_release_since_ms"] = now
                elif now - since >= FF_RATE_RELEASE_MS:
                    bonus = 0
                    st["ff_bonus_on"] = False
                    st.pop("ff_release_since_ms", None)
            else:
                st.pop("ff_release_since_ms", None)
    if stale:
        bonus = 0
    floor = ff_floor_level(f)
    st.update({
        "ff_floor_level": floor,
        "ff_rate_bonus": bonus,
        "ff_effective_floor": min(10, min(floor, FF_FLOOR_CAP)
                                  + bonus),
        "ff_outdoor_f": round(f * 10) / 10.0,
        "ff_outdoor_age_s": age_ms // 1000,
        "ff_rate_fph": (None if rate is None
                        else round(rate * 100) / 100.0),
        "ff_active": not stale,
        "ff_disabled_reason": "stale" if stale else None,
    })


def fetch_feed():
    try:
        req = urllib.request.Request(
            FEED_URL, headers={"User-Agent": "homestead-pi"})
        with urllib.request.urlopen(req, timeout=15) as r:
            return json.load(r).get("dash")
    except Exception:
        return None


def read_inventory():
    try:
        with open(f"{STATE_DIR}/inventory.json") as f:
            snap = json.load(f)
        return {d["address"]: d for d in snap["devices"]}
    except Exception:
        return {}


UPLOAD_URL = "https://example.com/upload"
TOKEN_PATH = "/etc/homestead-pi/upload-token.txt"
UPLOAD_URL = piconfig.upload_url(UPLOAD_URL)
TOKEN_PATH = piconfig.token_path(TOKEN_PATH)
WITNESS_POST_MS = 300_000
LEASE_S = 900
# The Pi's control phase: AUTHORIZED by the owner's
# order of 2026-12-30 (the end state is fixed - the
# Pi becomes the designated master; the desks carry
# the mechanics). Authorization alone actuates
# nothing: actuation still requires this brain to
# be the designated master (or a lawful failover /
# stand-in stance), every standing gate in
# decide()'s order, and the presence gate for
# starts. The heartbeat's control_eligible follows
# this flag, so the board shows the Pi as it is.
CONTROL_PHASE_AUTHORIZED = True
# The checkout is the source of truth (the GitHub
# repo): the version file and the effectiveness
# table ride beside this module, wherever the
# checkout stands.
_HERE = os.path.dirname(os.path.abspath(__file__))
VERSION_PATH = os.path.join(_HERE, "VERSION")


def brain_build():
    try:
        with open(VERSION_PATH) as f:
            v = f.read().strip()
        if v:
            return "pi-" + v
    except Exception:
        pass
    return "pi-1.1.0"


def post_witness(witness, present, lease, now):
    """Post the witness fact to the loop-state seat
    (v3.74's Pi half, 2026-12-30): the phone's ask gate
    reads pi_witness / pi_witness_ts from the seat
    through the feed's policy object, so the fact must
    live there, not only in this log. The standing
    lease is echoed verbatim (the collector's merge
    protects it regardless). Posted on change and
    every five minutes; the phone treats a fact older
    than ten minutes as absent."""
    try:
        with open(TOKEN_PATH) as f:
            token = f.read().strip()
        state = {
            "src": "pi-brain",
            "brain_id": "pi",
            "ts": datetime.fromtimestamp(
                now / 1000.0, TZ).strftime("%Y-%m-%dT%H:%M:%S"),
            "decision": "witness",
            "pi_witness": bool(witness),
            "pi_witness_ts": now / 1000.0,
            "presence_phone": bool(present),
            "lease": lease,
        }
        body = json.dumps(
            [{"kind": "heater-loop-state",
              "state": state},
             {"kind": "brain-heartbeat",
              "brain_id": "pi",
              "ts": state["ts"],
              "control_eligible": CONTROL_PHASE_AUTHORIZED,
              "build": brain_build()}]).encode()
        req = urllib.request.Request(
            UPLOAD_URL, data=body, method="POST")
        req.add_header("Content-Type", "application/json")
        req.add_header("X-Upload-Token", token)
        with urllib.request.urlopen(req, timeout=15) as resp:
            return resp.status == 200
    except Exception:
        return False


def post_master_row(claim, witness, present, now,
                    label, act_result):
    """The designated master's standing post: the
    lease claim (the handover act and its renewal),
    the witness fact, and the heartbeat in one
    loop-state row, posted every cycle while the Pi
    is designated. When this cycle actuated, the
    row carries the act and its confirmation, and
    the claim's accounting names the step."""
    try:
        with open(TOKEN_PATH) as f:
            token = f.read().strip()
        state = {
            "src": "pi-brain",
            "brain_id": "pi",
            "ts": datetime.fromtimestamp(
                now / 1000.0, TZ).strftime("%Y-%m-%dT%H:%M:%S"),
            "decision": label,
            "master_holder": "pi",
            "pi_witness": bool(witness),
            "pi_witness_ts": now / 1000.0,
            "presence_phone": bool(present),
            "lease": claim,
        }
        if act_result is not None:
            state["action"] = act_result.get("action")
            state["confirmed"] = bool(
                act_result.get("confirmed"))
            state["frames"] = ",".join(
                act_result.get("sent") or [])
            after = act_result.get("after") or {}
            if after:
                state["heater_after"] = {
                    "state": after.get("label"),
                    "setpoint": after.get("setpoint"),
                    "case_f": after.get("case_f")}
        body = json.dumps(
            [{"kind": "heater-loop-state",
              "state": state},
             {"kind": "brain-heartbeat",
              "brain_id": "pi",
              "ts": state["ts"],
              "control_eligible": CONTROL_PHASE_AUTHORIZED,
              "build": brain_build()}]).encode()
        req = urllib.request.Request(
            UPLOAD_URL, data=body, method="POST")
        req.add_header("Content-Type", "application/json")
        req.add_header("X-Upload-Token", token)
        with urllib.request.urlopen(req, timeout=15) as resp:
            return resp.status == 200
    except Exception:
        return False


def post_heater_state(after, now):
    """The actor reports its own act (2026-12-30):
    after a confirmed actuation, post the heater's
    after-state as a heater-state row, so the shared
    record carries the new state on the master's own
    post instead of the next third-party poll - the
    lag Chad's 17:28 screenshot caught (the app read
    OFF four minutes after a confirmed start).
    Ingest confirmed by IT from the collector's code
    the same evening: kind "heater-state" on the
    upload endpoint, a fixed field set, append-only,
    readers take the newest row by ts."""
    try:
        if not after:
            return False
        if after.get("off"):
            state = "off, inactive"
        elif after.get("turning_off"):
            state = "turning off, fan/blowing"
        elif after.get("running"):
            state = "%s, running" % after.get("state")
        elif after.get("error"):
            state = "error, %s" % (
                after.get("fault") or "E??")
        else:
            state = after.get("label") or ""
        cabin_f = after.get("cabin_f")
        raw_ass = after.get("auto_start_stop")
        row = {
            "kind": "heater-state",
            "ts": datetime.fromtimestamp(
                now / 1000.0, TZ).strftime(
                "%Y-%m-%dT%H:%M:%S"),
            "state": state,
            "mode": after.get("mode_name") or "",
            "setpoint": after.get("setpoint"),
            "supply_v": after.get("supply_v"),
            "case_temp_f": after.get("case_f"),
            "cabin_temp_f": cabin_f,
            "temp_f": cabin_f,
            "temp_c": (round((cabin_f - 32.0) * 5.0 / 9.0, 1)
                       if cabin_f is not None else 0),
            "unit": "F",
            "auto_start_stop": (
                "disabled" if raw_ass == 2
                else str(raw_ass)),
            "src": "pi-brain",
        }
        with open(TOKEN_PATH) as f:
            token = f.read().strip()
        body = json.dumps([row]).encode()
        req = urllib.request.Request(
            UPLOAD_URL, data=body, method="POST")
        req.add_header("Content-Type", "application/json")
        req.add_header("X-Upload-Token", token)
        with urllib.request.urlopen(req, timeout=15) as resp:
            return resp.status == 200
    except Exception:
        return False


def presence_home():
    try:
        subprocess.run(
            ["ping", "-c", "1", "-W", "1", PRIMARY_PHONE_IP],
            capture_output=True, timeout=5)
        r = subprocess.run(
            ["ip", "neigh", "show", PRIMARY_PHONE_IP],
            capture_output=True, text=True, timeout=5)
        return PRIMARY_PHONE_MAC in (r.stdout or "").lower()
    except Exception:
        return False


def iso_to_ms(s):
    if not s:
        return -1
    try:
        dt = datetime.strptime(s, "%Y-%m-%dT%H:%M:%S")
        return int(dt.replace(tzinfo=TZ).timestamp() * 1000)
    except Exception:
        return -1


def policy_view(feed_policy, now):
    """Targets from the seat; mode and band from THIS
    clock, as the phone computes them."""
    p = feed_policy or {}
    day_t = p.get("day_target_f") or DAY_TARGET_DEFAULT
    night_t = p.get("night_target_f")
    if night_t is None:
        night_t = day_t if day_t else NIGHT_TARGET_DEFAULT
    hour = datetime.fromtimestamp(now / 1000, TZ).hour
    mode = "day" if 6 <= hour < 20 else "night"
    target = day_t if mode == "day" else night_t
    return {
        "day_target": day_t, "night_target": night_t,
        "mode": mode, "target": target,
        "band_low": target - BAND_HALF_F,
        "band_high": target + BAND_HALF_F,
        "override": p.get("override_level"),
        "policy_ts": p.get("ts"),
        "policy_src": p.get("src"),
    }


def heater_view(feed_heater, now):
    if not feed_heater:
        return None
    state = (feed_heater.get("state") or "").lower()
    running = "running" in state
    turning_off = "turning off" in state
    igniting = "igniting" in state
    error = "error" in state or "e-" in state
    fault = None
    if error:
        import re
        m = re.search(r"e-?(\d+)", state)
        fault = f"E{m.group(1).zfill(2)}" if m else "E??"
    # The age is computed HERE, from the row's own
    # timestamp against this clock - never taken
    # from the feed's served age_s. That field is
    # computed by the feed builder at build time;
    # the night the builder died (2026-12-30, feed
    # frozen 19:25:48), the served age stayed small
    # forever, the stale gate never fired, and this
    # brain governed - and stepped over a manual
    # command - on a heater picture 45 minutes old.
    # A row's ts cannot lie about its age.
    ts_ms = iso_to_ms(feed_heater.get("ts"))
    if ts_ms > 0:
        age_s = max(0, (now - ts_ms) // 1000)
    else:
        age_s = feed_heater.get("age_s")
    return {
        "running": running and not turning_off,
        "off": (not running) and not turning_off,
        "turning_off": turning_off,
        "igniting": igniting,
        "mode_level": feed_heater.get("mode") == "level",
        "setpoint": feed_heater.get("setpoint"),
        "case_f": feed_heater.get("case_temp_f"),
        "error": error, "fault": fault,
        "age_s": age_s,
        "state_raw": feed_heater.get("state"),
    }


OWN_HV = {"view": None, "ms": 0}
LAST_POLL_MS = 0


def own_hv_view(after):
    """The view shape, built from this brain's own
    confirmed session state (the actuation's
    after-poll): the freshest heater picture the
    master can hold, seated by the actuation path
    and preferred over the feed while fresher -
    the feed lags the master's own acts by its
    builders' cadence."""
    if not after:
        return None
    return {
        "running": bool(after.get("running")),
        "off": bool(after.get("off")),
        "turning_off": bool(after.get("turning_off")),
        "igniting": False,
        "mode_level": after.get("mode_name") == "level",
        "setpoint": after.get("setpoint"),
        "case_f": after.get("case_f"),
        "error": bool(after.get("error")),
        "fault": after.get("fault"),
        "age_s": 0,
        "state_raw": after.get("label"),
    }

def decide(st, pol, hv, truth, lease, now):
    """The phone's decide(), ported. truth: (f, age_ms)
    or None. Returns (label, action, detail). Actions are
    WOULD-BE actions; the caller gates them by stance."""
    # Ceiling first, suspension included.
    if hv and hv["case_f"] is not None and \
            hv["case_f"] >= CEILING_F and hv["running"]:
        st["suspended"] = True
        return ("ceiling_trip", "power_off",
                {"case_f": hv["case_f"]})
    if hv and hv["error"]:
        fault = hv["fault"] or "E??"
        st["last_fault"] = fault
        if fault == FUEL_FAULT:
            return ("error_fuel", "none", {"fault": fault})
        attempts = st.get("start_attempts", 0)
        if attempts < MAX_START_ATTEMPTS and \
                not st.get("pending_restart"):
            st["pending_restart"] = True
            st["start_attempts"] = attempts + 1
            return ("error_reset", "power_off",
                    {"fault": fault})
        return ("error_wait", "none", {"fault": fault})

    # The author law (2027-01-01, Prime's tasking after
    # the 06:36 false hand): before any private baseline
    # is judged, the shared record is asked WHO authored
    # the standing state. A step a house controller
    # recorded (the Pi, the desktop, a phone brain, a
    # phone-app command) whose setpoint is the standing
    # setpoint ACCOUNTS for the state - it is the
    # thermostat working, never a hand. And when the
    # record's last step is newer than this brain's own
    # last command, the record's setpoint replaces the
    # private baseline as the thing judged against: a
    # stale baseline (the phone's was a 9 left over from
    # the previous day's failover) is not evidence.
    acct_by = (lease or {}).get("last_step_by") or ""
    house_authored = acct_by in ("pi", "katana",
                                 "phone-app") or \
        acct_by.startswith("phone:")
    acct_setp = (lease or {}).get("last_setpoint")
    accounted = bool(
        house_authored and hv
        and hv["setpoint"] is not None
        and acct_setp is not None
        and hv["setpoint"] == acct_setp)
    record_newer = bool(
        lease
        and (lease.get("last_step_epoch") or 0) * 1000
        > st.get("last_cmd_ms", 0))
    eff_last_set = acct_setp if record_newer \
        else st.get("last_cmd_setpoint")

    suspended = st.get("suspended", False)
    if not suspended:
        if st.get("rebaseline"):
            st["rebaseline"] = False
            if hv and hv["running"] and \
                    hv["setpoint"] is not None:
                st["last_cmd_setpoint"] = hv["setpoint"]
                st["last_cmd_power"] = "on"
            else:
                st["last_cmd_power"] = "off"
                st["last_cmd_setpoint"] = None
            st["last_cmd_ms"] = now
            st["last_confirmed_ms"] = now
            return ("adopt_observe", "none", {})
        last_power = st.get("last_cmd_power", "")
        last_set = st.get("last_cmd_setpoint")
        last_cmd_ms = st.get("last_cmd_ms", 0)
        grace = now - last_cmd_ms > 90_000
        last_confirmed = st.get("last_confirmed_ms",
                                last_cmd_ms)
        expect_stale = now - last_confirmed > EXPECT_STALE_MS
        foreign_step = bool(
            lease and lease.get("holder")
            and lease["holder"] != OWN_HOLDER
            and (lease.get("last_step_epoch") or 0) * 1000
            > last_cmd_ms
        )
        running = bool(hv and hv["running"])
        setp = hv["setpoint"] if hv else None
        if grace and last_power == "off" and running and \
                (foreign_step or expect_stale or accounted):
            st["last_cmd_power"] = "on"
            if setp is not None:
                st["last_cmd_setpoint"] = setp
            st["last_cmd_ms"] = now
            st["last_confirmed_ms"] = now
            return ("adopt_observe", "none",
                    {"via": "accounted" if accounted
                     else "foreign_step" if foreign_step
                     else "stale_record"})
        if grace and last_power == "off" and running:
            st["suspended"] = True
            st["suspended_ms"] = now
            return ("manual_suspend", "none",
                    {"reason": "off_to_running_unaccounted"})
        if grace and last_power == "on" and running and \
                last_set is not None and setp is not None \
                and setp != last_set and \
                (foreign_step or expect_stale or accounted):
            st["last_cmd_setpoint"] = setp
            st["last_cmd_ms"] = now
            st["last_confirmed_ms"] = now
            return ("adopt_observe", "none",
                    {"via": "accounted" if accounted
                     else "foreign_step" if foreign_step
                     else "stale_record"})
        if grace and last_power == "on" and running and \
                eff_last_set is not None \
                and setp is not None \
                and setp != eff_last_set:
            st["suspended"] = True
            st["suspended_ms"] = now
            return ("manual_suspend", "none",
                    {"reason": "setpoint_unaccounted",
                     "expected": eff_last_set,
                     "seen": setp,
                     "record_by": acct_by,
                     "record_setpoint": acct_setp,
                     "record_newer": record_newer})
        if last_power == "" and running and setp is not None:
            st["last_cmd_setpoint"] = setp
            st["last_cmd_power"] = "on"
            st["last_cmd_ms"] = now
            st["last_confirmed_ms"] = now
            return ("adopt_observe", "none",
                    {"via": "first_sight"})
        matches = (last_power == "off" and hv is not None
                   and hv["off"]) or \
            (last_power == "on" and running and
             (last_set is None or setp == last_set))
        if matches:
            st["last_confirmed_ms"] = now
    if st.get("suspended"):
        if accounted:
            st["suspended"] = False
            st["rebaseline"] = True
            return ("suspend_lifted_accounted", "none",
                    {"by": acct_by})
        # Release road (the phone's v3.59 law): a policy
        # row newer than the suspension releases, and the
        # resumed brain re-baselines.
        pol_ms = iso_to_ms(pol.get("policy_ts"))
        if pol_ms > st.get("suspended_ms", 0):
            st["suspended"] = False
            st["rebaseline"] = True
            return ("released_policy", "none", {})
        return ("suspended", "none", {})

    if truth is None or truth[1] > STALE_TRUTH_MS:
        return ("stale_truth_freeze", "none", {})
    truth_f = truth[0]

    if hv is None or (hv["age_s"] is not None
                      and hv["age_s"] * 1000 > HV_FRESH_MS):
        return ("stale_heater_freeze", "none", {})

    if hv["off"] and st.get("pending_restart"):
        st["pending_restart"] = False
        return ("error_relight", "power_on",
                {"level": pol["override"] or START_LEVEL})

    if hv["running"]:
        st["start_attempts"] = 0
        st["gave_up"] = False
        if not hv["mode_level"]:
            return ("hold_mode", "none", {})
        if hv["igniting"]:
            return ("hold_igniting", "none", {})
        setp = hv["setpoint"]
        if setp is None:
            return ("hold", "none", {})
        if truth_f >= pol["band_high"] + CUT_MARGIN_F:
            # The outright cut (Chad's ruling,
            # 2026-12-30). A power command, not a
            # level step: the nudge clamp below
            # does not gate it.
            st["last_cmd_setpoint"] = 0
            st["last_cmd_power"] = "off"
            st["last_cmd_ms"] = now
            return ("above_band_cut", "power_off",
                    {"margin_f": CUT_MARGIN_F,
                     "over_f": round(
                         truth_f - pol["band_high"],
                         1)})
        shared_due = (
            not lease
            or not lease.get("last_step_epoch")
            or str(lease.get("holder", "")).startswith(
                "phone")
            or now - lease["last_step_epoch"] * 1000
            >= NUDGE_MIN_MS
        )
        nudge_due = now - st.get("last_nudge_ms", 0) \
            >= NUDGE_MIN_MS and shared_due
        if truth_f < pol["target"] - HOLD_DEADBAND_F:
            demand = setp + 1
        elif truth_f > pol["target"] + HOLD_DEADBAND_F:
            demand = setp - 1
        else:
            demand = setp
        floored = False
        if pol["override"] is None and st.get("ff_active") \
                and truth_f < pol["target"] \
                and truth_f <= pol["band_high"] \
                - FF_GATE_MARGIN_F:
            eff = st.get("ff_effective_floor", 0)
            if eff > demand:
                demand = eff
                floored = True
        target = pol["override"] if pol["override"] is not \
            None else demand
        # The deficit ceiling (Chad, 2026-12-31):
        # "If it's in the band, there's no reason for
        # it to be on level 10." The standing level is
        # re-judged every cycle against the deficit
        # below target, in the catch-up table's
        # spirit: a deficit of 4 F or more justifies
        # the full level, 2 F or more justifies 7, and
        # inside ~2 F of target the holding level is
        # 5 - enough to maintain the climb without
        # blasting past it. A level above its ceiling
        # by 3 or more is a mis-set level (an adopted
        # run, a stale catch-up) and corrects directly
        # to the ceiling in one actuation; above by
        # 1-2, the demand walks down toward the
        # ceiling instead of up or holding. The
        # up-walk never applies while the standing
        # level stands above its ceiling. The other
        # side needs no separate rule: if the cabin
        # stalls or falls at the holding level, the
        # deficit widens, the ceiling rises with it
        # (5 to 7 to 10), and the demand steps back
        # up - the same table governs both directions.
        # Gated to the at-or-under-target region (the
        # over-target descent keeps its own law) and
        # never under a manual override, and an
        # active feed-forward floor is never cut.
        ceilinged = False
        if pol["override"] is None and \
                truth_f <= pol["target"] + HOLD_DEADBAND_F:
            deficit = pol["target"] - truth_f
            ceiling = 10 if deficit >= 4.0 else \
                7 if deficit >= 2.0 else 5
            if setp > ceiling:
                ceilinged = True
                if setp - ceiling >= 3:
                    target = ceiling
                else:
                    target = min(target, setp - 1)
                if floored:
                    target = max(target, demand)
        # Chad's standing law (2026-12-30): "0 IS
        # ALWAYS an option on the heater." Level 0 -
        # off - is an available actuation choice in
        # this composition, never fenced off by the
        # clamp and never reachable only in
        # principle: the demand may compose to 0
        # (a step down from level 1 above the band,
        # or an override of 0), and 0 actuates as a
        # power_off through the step path.
        clamped = max(0, min(10, target))
        if clamped == 0 and clamped != setp and nudge_due:
            st["last_nudge_ms"] = now
            st["last_cmd_setpoint"] = 0
            st["last_cmd_power"] = "off"
            st["last_cmd_ms"] = now
            return ("step_to_off", "power_off",
                    {"from": setp})
        if clamped != setp and nudge_due:
            st["last_nudge_ms"] = now
            st["last_cmd_setpoint"] = clamped
            st["last_cmd_power"] = "on"
            st["last_cmd_ms"] = now
            label = ("override_set" if pol["override"]
                     is not None else
                     "deficit_ceiling_down" if ceilinged
                     else "ff_floor" if floored
                     else "band_nudge")
            detail = {"level": clamped, "from": setp}
            if ceilinged:
                detail["deficit_f"] = round(
                    pol["target"] - truth_f, 1)
                detail["ceiling"] = ceiling
            return (label, "set_level", detail)
        return ("hold", "none", {})

    if hv["turning_off"]:
        return ("wait_shutdown", "none", {})

    if hv["off"]:
        ec = None
        if pol["override"] is None:
            ec = early_catch_minutes(st, truth_f,
                                     pol["band_low"])
        want_heat = truth_f <= pol["band_low"] or \
            truth_f <= pol["target"] - HOLD_DEADBAND_F \
            or pol["override"] is not None or ec is not None
        if not want_heat:
            st["start_attempts"] = 0
            return ("off_no_need", "none", {})
        attempts = st.get("start_attempts", 0)
        if attempts >= MAX_START_ATTEMPTS:
            st["gave_up"] = True
            return ("start_gave_up", "none", {})
        lvl, basis = start_level_for(
            truth_f, pol["band_low"], ec,
            pol["override"])
        return (
            "early_catch" if (ec is not None
                              and truth_f > pol["band_low"])
            else "start",
            "power_on",
            {"level": lvl, "ec_minutes": ec,
             "start_basis": basis},
        )
    return ("hold", "none", {})


def stance_of(lease, hv, now):
    holder = (lease or {}).get("holder") or ""
    until = (lease or {}).get("until") or 0
    if holder.startswith("phone:") and until * 1000 > now:
        return "PHONE_HOLDING"
    last_phone_ms = 0
    if (lease or {}).get("last_step_by", "").startswith(
            "phone"):
        last_phone_ms = max(
            last_phone_ms,
            (lease.get("last_step_epoch") or 0) * 1000)
    if holder.startswith("phone:"):
        last_phone_ms = max(last_phone_ms,
                            (lease.get("since") or 0) * 1000)
    if hv is not None and hv["age_s"] is not None and \
            hv["age_s"] * 1000 <= 180_000:
        # Someone is polling the heater; with the the desktop logger
        # loop shut down by the owner's order, that is a phone.
        last_phone_ms = max(last_phone_ms,
                            now - hv["age_s"] * 1000)
    if last_phone_ms and now - last_phone_ms <= ABSENT_MS:
        return "PHONE_RECENT"
    return "STANDIN"


EFF_PATH = os.path.join(_HERE, "effectiveness.json")


def load_effectiveness():
    try:
        with open(EFF_PATH) as f:
            return json.load(f)
    except Exception:
        return None


def eff_decide(eff, truth_f, outdoor_f, hv, pol):
    """The effectiveness law (the owner's directive, 2026-12-30):
    choose the level from the predicted response, not from
    fixed nudges. rate(L) = a[L] - k*dT from the fitted
    table (effectiveness.py over the house record). Picks
    the SMALLEST level whose predicted rate meets the
    need - the knee, never the top for nothing. Advisory
    in shadow: logged beside the mirrored law's decision.
    """
    if eff is None:
        return {"available": False, "reason": "no_model"}
    if outdoor_f is None or truth_f is None:
        return {"available": False, "reason": "no_outdoor"}
    lv = eff.get("levels") or {}
    table = {}
    for L in range(1, 11):
        e = lv.get(str(L)) or {}
        if e.get("a_fph_regularized") is not None:
            table[L] = e["a_fph_regularized"]
    if len(table) < 5:
        return {"available": False, "reason": "thin_table"}
    k = eff.get("k_loss_fph_per_df") or 0.0
    a0 = (lv.get("0") or {}).get("a_fph") or 0.0
    dT = truth_f - outdoor_f
    rate = {L: table[L] - k * dT for L in table}
    rate[0] = a0 - k * dT
    cur = hv["setpoint"] if hv and hv["running"] else 0
    target = pol["target"]
    out = {"available": True, "dT": round(dT, 1),
           "rate_current_fph": round(rate.get(cur, 0), 2),
           "lag_min": eff.get("lag_min"),
           "chosen_level": cur, "action": "none",
           "pred_rate_chosen_fph": None,
           "time_to_target_min": None,
           "time_to_target_min_current": None}

    def ttt(r):
        if truth_f >= target:
            return 0
        if r <= 0.05:
            return None
        return int((target - truth_f) / r * 60)

    out["time_to_target_min_current"] = ttt(rate.get(cur, 0))
    if hv is None:
        out["reason"] = "no_heater_view"
        return out
    if not hv["running"]:
        # Start only when the standing conditions call for
        # heat (at/below the floor, or far below target);
        # the model picks the level: the knee of the rate
        # curve, smallest level within 0.05 F/h of the best.
        if truth_f <= pol["band_low"] + 0.0 or \
                truth_f < target - 2.0:
            best = max(rate[L] for L in table)
            knee = min(L for L in table
                       if rate[L] >= best - 0.05)
            out.update({"chosen_level": knee,
                        "action": "power_on",
                        "pred_rate_chosen_fph":
                            round(rate[knee], 2),
                        "time_to_target_min": ttt(rate[knee])})
        return out
    if truth_f < target - 0.05:
        need = (target - truth_f) / 1.0  # arrive in ~1 h
        cands = [L for L in table if rate[L] >= need]
        chosen = min(cands) if cands else max(table)
        if chosen != cur:
            out.update({"chosen_level": chosen,
                        "action": "set_level",
                        "pred_rate_chosen_fph":
                            round(rate[chosen], 2),
                        "time_to_target_min":
                            ttt(rate[chosen])})
        else:
            out["pred_rate_chosen_fph"] = round(rate[cur], 2)
            out["time_to_target_min"] = ttt(rate[cur])
        return out
    if truth_f > pol["band_high"]:
        cool = [L for L in table if rate[L] <= -0.3]
        if cool:
            chosen = min(cool)
            if chosen != cur:
                out.update({"chosen_level": chosen,
                            "action": "set_level",
                            "pred_rate_chosen_fph":
                                round(rate[chosen], 2)})
        elif cur != 0:
            out.update({"chosen_level": 0,
                        "action": "power_off",
                        "pred_rate_chosen_fph":
                            round(rate[0], 2)})
        return out
    # Inside the band: hold at the smallest level whose
    # predicted rate roughly balances the loss.
    hold = [L for L in table if rate[L] >= -0.1]
    chosen = min(hold) if hold else cur
    if chosen != cur:
        out.update({"chosen_level": chosen,
                    "action": "set_level",
                    "pred_rate_chosen_fph":
                        round(rate[chosen], 2)})
    else:
        out["pred_rate_chosen_fph"] = round(rate[cur], 2)
    return out


def accounted_by_lease(lease, hv):
    """True when the shared lease record accounts for the
    heater's standing state: the last recorded step lands
    exactly on it and was authored by a house controller."""
    if not lease or not hv:
        return False
    by = str(lease.get("last_step_by") or "")
    house = by.startswith("phone") or by in ("desktop", "pi")
    return bool(
        house
        and lease.get("last_setpoint") == hv["setpoint"]
        and (lease.get("last_mode") in (None, "level")
             or not hv["mode_level"])
    )


def resolve_truth(inv, now):
    """Cabin truth with Chad's backup law (2026-12-31):
    the TempPro is primary; when it cannot be reached -
    stale beyond the same STALE_TRUTH_MS that freezes
    the loop - the cabin-two battery temperature (the
    home bank Victron sense, plausibility-gated decode
    only) stands in, corrected by
    BATTERY_TRUTH_OFFSET_F. When the TempPro is heard
    again it is primary again, by the same freshness
    test. Returns (truth, meta): truth is the governing
    (value_f, age_ms, source) tuple or None; meta
    carries the source and, on the backup, the raw
    battery reading, so no record ever presents the
    backup as the primary's reading. When both are
    stale the primary's stale tuple stands, so the
    freeze names the primary; the freeze itself now
    requires BOTH sources unreachable."""
    primary = None
    ent = inv.get(TRUTH_ADDR)
    if ent and ent.get("decoded") and \
            ent["decoded"].get("temp_f") is not None:
        read_ms = int(ent.get("last_seen_epoch", 0) * 1000)
        if read_ms:
            primary = (ent["decoded"]["temp_f"],
                       now - read_ms, "pi-temppro")
    if primary is not None and \
            primary[1] <= STALE_TRUTH_MS:
        return primary, {"src": "pi-temppro"}
    bent = inv.get(BANK_ADDR)
    if bent and bent.get("decoded") and \
            bent["decoded"].get("decode") == "ok" and \
            bent["decoded"].get("temp_f") is not None:
        bread_ms = int(bent.get("last_seen_epoch", 0)
                       * 1000)
        if bread_ms and now - bread_ms <= STALE_TRUTH_MS:
            raw = bent["decoded"]["temp_f"]
            return (raw - BATTERY_TRUTH_OFFSET_F,
                    now - bread_ms, "victron-batt-backup"), \
                {"src": "victron-batt-backup", "raw_f": raw}
    if primary is not None:
        return primary, {"src": "pi-temppro"}
    return None, {"src": None}


def phone_hold_expired(hold, now_ms):
    """True when a PHONE manual hold has outlived
    Chad's one-hour cap (2026-12-31). The clock runs
    from the act (step_ms), never from this brain's
    bookkeeping (since_ms is only the fallback for a
    hold that carries no step). Non-phone holds -
    a hand at the panel - are not capped here."""
    if not hold:
        return False
    if not str(hold.get("by") or "").startswith("phone"):
        return False
    step = hold.get("step_ms") or hold.get("since_ms") or 0
    return bool(step) and (now_ms - step) > PHONE_HOLD_MAX_MS


def is_manual_step(by):
    """True only for a step authored by a person's
    manual command. The lease's last_step_by carries
    the author honestly: a manual command posts as
    "phone-app" (the app's manual road), while a
    phone BRAIN's automatic steps post as
    "phone:<id>" - the same author the heater-control
    log shows as src "phone-brain". Only the manual
    author engages the manual hold. (First seen
    2026-12-31: the Pi stood in manual_hold all day
    honoring a phone brain's automatic band_nudges
    as if they were Chad's hand - while Chad, in his
    21:04 correction, had asserted nothing.)"""
    return by == "phone-app"


def _parse_session_output(out):
    """The last JSON line of a GATT child's output, or
    None. Pure, so the law suite can hold it."""
    if not out:
        return None
    for line in reversed(out.strip().splitlines()):
        line = line.strip()
        if line.startswith("{"):
            try:
                return json.loads(line)
            except Exception:
                return None
    return None


def gatt_session(mode, action=None, level=None):
    """One GATT session in a CHILD PROCESS, under a
    hard wall-clock bound - the session's whole life
    (its bus connection above all) dies with the
    child, by construction.

    Two failures taught this shape. The 2026-12-31
    16:38 stall: an in-process GATT call blocked for
    four hours below asyncio's timeout layer against
    a wedged adapter. And the same night's dbus
    bloat: every in-process session left its system-
    bus connection open inside this process after
    the session ended - subscribed, never read again
    - and the daemon queued BlueZ's signal traffic
    for each corpse until dbus-daemon held over a
    gigabyte (measured: the oldest corpse carried
    53,556 queued messages / 12.4 MB, peak == current,
    nothing ever drained). A child process cannot
    leave either failure behind: a timeout kills it,
    and its connections close with it. Callers treat
    None as a failed call, which is what a wedged
    radio is."""
    import subprocess
    args = [sys.executable,
            os.path.join(_HERE, "heater_gatt.py"), mode]
    if action is not None:
        args.append(action)
    if level is not None:
        args.append(str(level))
    try:
        r = subprocess.run(args, capture_output=True,
                           text=True, timeout=50)
        res = _parse_session_output(r.stdout)
        if res is None:
            log_row({"event": "gatt_failed",
                     "mode": mode,
                     "rc": r.returncode})
        return res
    except subprocess.TimeoutExpired:
        log_row({"event": "gatt_timeout", "mode": mode})
        return None
    except Exception as e:
        log_row({"event": "gatt_failed", "mode": mode,
                 "error": str(e)[:120]})
        return None


def phone_window_update(st, lease, now):
    """Chad's temporary-window law (2026-12-31): "Whenever
    I set the temperature with the phone that is to be
    considered temporary... Whatever the phone does should
    be active for 15 minutes until the Pi can take back
    over." A lease-signed phone act opens (or refreshes) a
    15-minute window from the act's own timestamp. During
    the window the phone's setting stands and this brain
    does not adopt it, judge it, or govern against it; its
    own expectation is untouched. At expiry the caller
    syncs the expectation to the unit as it stands - a
    takeover sync, recorded - and governing resumes from
    the brain's own law and the live truth. Mastership is
    never involved. Returns (opened, expired): opened is
    the lease dict when a new act opened/refreshed the
    window this cycle; expired is True on the first cycle
    past the window's end."""
    opened = None
    lse_ms = int(((lease or {}).get("last_step_epoch")
                  or 0) * 1000)
    lsb = str((lease or {}).get("last_step_by") or "")
    if lsb.startswith("phone") and \
            lse_ms > int(st.get("phone_win_seen_ms", 0)):
        st["phone_win_seen_ms"] = lse_ms
        st["phone_win_until_ms"] = lse_ms + 900_000
        st["phone_win_by"] = lsb
        st["phone_win_level"] = (lease or {}).get(
            "last_setpoint")
        opened = lease
    expired = False
    until = int(st.get("phone_win_until_ms", 0))
    if until and now >= until:
        expired = True
        st["phone_win_until_ms"] = 0
    return opened, expired


def cycle(st):
    now = now_ms()
    feed = fetch_feed()
    inv = read_inventory()

    truth, truth_meta = resolve_truth(inv, now)
    if truth is not None:
        ring_push(st, "truth_hist",
                  now - truth[1], truth[0], EC_RING_MS)
    on_backup = truth_meta.get("src") == \
        "victron-batt-backup"
    if on_backup and not st.get("truth_on_backup"):
        log_row({"event": "truth_fallback_engaged",
                 "raw_batt_f": truth_meta.get("raw_f"),
                 "corrected_f": truth[0],
                 "offset_f": BATTERY_TRUTH_OFFSET_F})
    if not on_backup and st.get("truth_on_backup") \
            and truth is not None:
        log_row({"event": "truth_primary_restored",
                 "temp_f": truth[0]})
    st["truth_on_backup"] = on_backup
    outdoor = None
    oent = inv.get(OUTDOOR_ADDR)
    if oent and oent.get("decoded") and \
            oent["decoded"].get("temp_f") is not None:
        read_ms = int(oent.get("last_seen_epoch", 0) * 1000)
        if read_ms:
            outdoor = (oent["decoded"]["temp_f"],
                       now - read_ms, "pi-temppro")
    if feed and feed.get("temppro", {}).get("ibc"):
        ibc = feed["temppro"]["ibc"]
        f_ms = iso_to_ms(ibc.get("ts"))
        if f_ms > 0 and ibc.get("temp_f") is not None:
            cand = (ibc["temp_f"], now - f_ms, "feed")
            if outdoor is None or cand[1] < outdoor[1]:
                outdoor = cand
    ff_snapshot(st, outdoor, now)

    pol = policy_view(feed.get("policy") if feed else None,
                      now)
    served_lease = (feed or {}).get("policy", {}).get(
        "lease") if feed else None
    # Monotonic lease memory (stand-in adaptation, logged):
    # the shared seat is whole-state last-write-wins, and
    # some writer re-posts a fossil lease (first seen live
    # 2026-12-30 09:25: holder "desktop", expired 2026-12-29,
    # last_setpoint 2, served minutes after the phone's
    # live lease with last_setpoint 7). A served lease
    # OLDER than the freshest one this brain has seen is
    # a fossil: it never overwrites the accounting view.
    lease = served_lease
    seen = st.get("lease_seen")
    def lease_vintage(l):
        if not l:
            return 0
        return max(l.get("until") or 0,
                   l.get("last_step_epoch") or 0)
    if served_lease is not None:
        if seen is None or lease_vintage(served_lease) \
                >= lease_vintage(seen):
            st["lease_seen"] = served_lease
            lease = served_lease
        else:
            log_row({"event": "lease_fossil_ignored",
                     "served_holder":
                         served_lease.get("holder"),
                     "served_step_epoch":
                         served_lease.get("last_step_epoch"),
                     "kept_holder": seen.get("holder"),
                     "kept_step_epoch":
                         seen.get("last_step_epoch")})
            lease = seen
    elif seen is not None:
        lease = seen
    hv = heater_view(feed.get("heater") if feed else None, now)
    if OWN_HV["view"] is not None and \
            now - OWN_HV["ms"] <= HV_FRESH_MS:
        own_age = (now - OWN_HV["ms"]) // 1000
        if hv is None or hv.get("age_s") is None or \
                own_age <= hv["age_s"]:
            hv = dict(OWN_HV["view"], age_s=own_age)
    stance = stance_of(lease, hv, now)
    # Master designation (the owner, 2026-12-30; design:
    # heater-app/master-designation-design.md). A seat
    # fact on the policy record naming the primary. It
    # does not repeal the absence law: a non-designee
    # stands in only on positive witnessed silence.
    master = None
    if feed:
        master = (feed.get("policy") or {}).get(
            "master_holder")
    designated = None
    if master:
        designated = "self" if master == "pi" else "other"
    # Failover: the designee is a phone and this
    # cycle's stance evidence already finds the phones
    # absent (STANDIN) - positive evidence, the only
    # road in. A the desktop logger designee's absence cannot be
    # evidenced from what the Pi reads, so it is
    # obeyed, never presumed.
    failover = bool(
        designated == "other"
        and isinstance(master, str)
        and master.startswith("phone:")
        and stance == "STANDIN")
    may_act = stance == "STANDIN" or \
        designated == "self" or failover
    # Manual precedence (the owner's binding amendment,
    # 2026-12-30): the designation governs only the
    # automatic brain. A manual adjustment from any
    # authorized device executes regardless of which
    # brain is master, and the master must RESPECT the
    # manual state - never override it or immediately
    # reverse it. the second phone's manual off while the Pi is
    # master turns the heater off, full stop.
    # Adoption (the owner's correction, 2026-12-30): when
    # the master is a person's phone, adoption of a
    # manual act into the master's standing setting
    # is the master's choice, shown as an option;
    # when the master is the Pi there is no option -
    # the Pi always accepts what any slave asks it
    # to do, so on this road adoption is automatic.
    # For the Pi as master that law is a manual HOLD: an
    # accounted manual step (the lease's accounting,
    # authored by a phone) engages it at the observed
    # state; auto resumes only through the release
    # roads - a policy write newer than the manual
    # act, or a further manual act (which re-holds at
    # the new state). The safety ceiling stands above
    # the hold, as it stands above everything. The
    # hold engages only while the Pi is designated
    # master, so the shadow's comparison law is
    # untouched until a designation names the Pi.
    hold = st.get("manual_hold")
    if designated == "self":
        lstep_ms = int(
            (lease or {}).get("last_step_epoch") or 0) * 1000
        lby = (lease or {}).get("last_step_by") or ""
        if is_manual_step(lby) and lstep_ms and \
                lstep_ms > int(
                    st.get("manual_hold_expired_step_ms")
                    or 0) and \
                (not hold or
                 lstep_ms > hold.get("step_ms", 0)):
            hold = {"step_ms": lstep_ms, "by": lby,
                    "setpoint": (lease or {}).get(
                        "last_setpoint"),
                    "since_ms": now}
            st["manual_hold"] = hold
            log_row({"event": "manual_hold_engaged",
                     "by": lby, "setpoint": hold["setpoint"]})
    elif hold:
        st.pop("manual_hold", None)
        log_row({"event": "manual_hold_cleared_designation"})
        hold = None
    if hold and not is_manual_step(hold.get("by")):
        # A hold inherited from the old derivation,
        # authored by a phone brain's automatic step:
        # it was never a manual act, so it never held.
        log_row({"event": "manual_hold_released_brain_step",
                 "by": hold.get("by"),
                 "step_ms": hold.get("step_ms")})
        st.pop("manual_hold", None)
        hold = None
    if hold:
        pol_ms = iso_to_ms(pol.get("policy_ts"))
        if pol_ms and pol_ms > hold.get("step_ms", 0):
            st.pop("manual_hold", None)
            log_row({"event": "manual_hold_released_policy"})
            hold = None
    if hold and phone_hold_expired(hold, now):
        # Chad's one-hour cap: the phone's override
        # ends, the step is marked consumed so the
        # derivation above cannot re-hold from the
        # same act, and this very cycle goes on to
        # govern on AUTO. A NEWER phone act is a new
        # override with its own hour.
        st["manual_hold_expired_step_ms"] = \
            hold.get("step_ms") or 0
        log_row({"event": "manual_hold_expired",
                 "by": hold.get("by"),
                 "step_ms": hold.get("step_ms"),
                 "age_s": int((now - (
                     hold.get("step_ms")
                     or hold.get("since_ms") or now)) / 1000)})
        st.pop("manual_hold", None)
        hold = None
    manual_hold_active = bool(hold) and designated == "self"
    stance_shown = stance
    if designated == "other" and not failover:
        stance_shown = "DESIGNATED_OTHER"
    elif designated == "self":
        stance_shown = "MASTER"
    present = presence_home()
    # The Pi-witness rule (the owner, 2026-12-30): the Pi is
    # the always-in-range witness. When the listener is
    # live and hearing the heater and the cabin sensor,
    # "no phone in range" is NOT nobody home — phone
    # absence is a control question (who may act), never
    # a presence fact, while the Pi hears the house. The
    # presence gate therefore takes phone-home OR
    # Pi-witness; both facts are logged separately so
    # the record never confuses them. The same law
    # binds the control phase's lease and presence
    # rules when they come.
    now_s = now / 1000.0

    def _heard(addr):
        e = inv.get(addr)
        return bool(e) and \
            now_s - float(e.get("last_seen_epoch") or 0) \
            <= WITNESS_FRESH_S

    witness = _heard(TRUTH_ADDR) and _heard(HEATER_ADDR)
    present_gate = present or witness
    last_wp = st.get("witness_post") or {}
    if last_wp.get("value") != witness or \
            now - int(last_wp.get("ms") or 0) >= WITNESS_POST_MS:
        ok = post_witness(witness, present, lease, now)
        st["witness_post"] = {
            "value": witness, "ms": now, "ok": ok}
        log_row({"event": "witness_post",
                 "pi_witness": witness, "ok": ok})

    # A suspension the accounting later explains heals
    # itself: the lease record, once it propagates, may
    # show the judged change was house-authored all
    # along. A stand-in cannot ask the owner for a release,
    # and the accounting law's standing default is
    # adopt-and-observe, never block. Logged every time.
    if st.get("suspended") and accounted_by_lease(lease, hv):
        st["suspended"] = False
        st["rebaseline"] = True
        log_row({"event": "suspension_healed_accounted",
                 "lease_step_by": lease.get("last_step_by"),
                 "setpoint": hv["setpoint"]})

    # The temporary-window bookkeeping (Chad, 2026-12-31).
    win_opened, win_expired = phone_window_update(
        st, lease, now)
    if win_opened is not None:
        log_row({"event": "phone_window_open",
                 "by": st.get("phone_win_by"),
                 "level": st.get("phone_win_level"),
                 "until_ms": st.get("phone_win_until_ms")})
    if win_expired:
        if hv:
            st["last_cmd_power"] = \
                "on" if hv["running"] else "off"
            st["last_cmd_setpoint"] = hv["setpoint"]
            st["last_confirmed_ms"] = now
        log_row({"event": "phone_window_expired",
                 "phone_level": st.get("phone_win_level"),
                 "hv_setpoint": hv["setpoint"] if hv
                 else None,
                 "synced": bool(hv)})
    phone_window = bool(st.get("phone_win_until_ms"))

    # Shadow semantics: a hypothetical actuation must not
    # write the command bookkeeping (the Pi did not, in
    # fact, step anything). Snapshot the command fields
    # and roll them back whenever this brain may not act
    # (stance, designation, or failover say no); the
    # decision row still records the would-be action.
    cmd_fields = ("last_nudge_ms", "last_cmd_setpoint",
                  "last_cmd_ms", "last_cmd_power",
                  "start_attempts", "pending_restart")
    snap = {k: st.get(k) for k in cmd_fields}
    # The master's own eyes (2026-12-30, Pi 1.2.4):
    # when the shared heater picture has gone stale
    # and this brain is the designated master, it
    # polls the unit itself - a read-only session,
    # no command frames - seats the poll as its own
    # freshest view, and posts the state row, so a
    # dark poller or a quiet night can no longer
    # starve the master into governing blind or
    # freezing on a corpse. The cadence honors the
    # freshness invariant (see HV_FRESH_MS): a poll
    # lands well before the view can die. A failed
    # poll changes nothing.
    global LAST_POLL_MS
    if designated == "self" and not st.get("suspended") \
            and not phone_window \
            and (hv is None or hv.get("age_s") is None
                 or hv["age_s"] > POLL_TRIGGER_AGE_S) \
            and now - LAST_POLL_MS >= POLL_MIN_INTERVAL_MS:
        LAST_POLL_MS = now
        try:
            res = gatt_session("poll")
            ok = bool(res and res.get("confirmed"))
            polled = res.get("before") if ok else None
        except Exception:
            ok, polled = False, None
        log_row({"event": "self_poll", "ok": bool(ok)})
        if ok and polled:
            OWN_HV["view"] = own_hv_view(polled)
            OWN_HV["ms"] = now
            hv = dict(OWN_HV["view"], age_s=0)
            post_heater_state(polled, now)
    # Actuator-error reconciliation: while a past
    # actuation's outcome is uncertain, ask the unit
    # (a read-only poll) and seat the answer as this
    # brain's own view; the expectation reconciles to
    # the unit as it stands BEFORE the accounting
    # judges the difference - the brain's own landed
    # step must never read as a foreign hand. Bounded:
    # three failed polls hand the question back to the
    # ordinary accounting.
    ae = st.get("act_error")
    if ae and designated == "self":
        LAST_POLL_MS = now
        try:
            res = gatt_session("poll")
            ok = bool(res and res.get("confirmed"))
            polled = res.get("before") if ok else None
        except Exception:
            ok, polled = False, None
        log_row({"event": "act_error_poll", "ok": ok})
        if ok and polled:
            OWN_HV["view"] = own_hv_view(polled)
            OWN_HV["ms"] = now
            hv = dict(OWN_HV["view"], age_s=0)
            st["last_cmd_power"] = \
                "on" if polled.get("running") else "off"
            st["last_cmd_setpoint"] = \
                polled.get("setpoint")
            st["last_confirmed_ms"] = now
            log_row({"event":
                     "actuator_error_reconciled",
                     "wanted_level": ae.get("level"),
                     "polled_setpoint":
                         polled.get("setpoint"),
                     "landed": polled.get("setpoint")
                     == ae.get("level")})
            st.pop("act_error", None)
        else:
            ae["tries"] = int(ae.get("tries", 0)) + 1
            if ae["tries"] >= 3:
                log_row({"event":
                         "actuator_error_reconcile_gave_up"})
                st.pop("act_error", None)
    if phone_window and not (
            hv and hv.get("case_f") is not None
            and hv["case_f"] >= 475.0):
        # The phone's setting stands for its window.
        # No accounting, no adoption, no governing
        # against it; the expectation stays this
        # brain's own. (A case at the ceiling still
        # runs decide(), whose cut fires above every
        # hold - safety outranks the window.)
        label, action, detail = (
            "phone_window_hold", "none",
            {"phone_level": st.get("phone_win_level"),
             "by": st.get("phone_win_by"),
             "until_ms": st.get("phone_win_until_ms")})
    elif manual_hold_active and not (
            hv and hv.get("case_f") is not None
            and hv["case_f"] >= 475.0):
        # The hold speaks instead of the band law: the
        # manual state stands. (A case at the ceiling
        # still runs decide(), whose ceiling branch
        # fires above every hold.)
        label, action, detail = (
            "manual_hold", "none",
            {"held_setpoint": hold.get("setpoint"),
             "held_by": hold.get("by")})
    else:
        label, action, detail = decide(
            st, pol, hv,
            (truth[0], truth[1]) if truth else None,
            lease, now)
        if phone_window and label == "manual_suspend":
            label, action, detail = (
                "phone_window_hold", "none",
                {"phone_level": st.get("phone_win_level"),
                 "by": st.get("phone_win_by"),
                 "classified": "accounting_during_window"})
            st["suspended"] = False
            st.pop("suspended_ms", None)
    if not may_act and action != "none":
        for k, v in snap.items():
            if v is None:
                st.pop(k, None)
            else:
                st[k] = v
    # The propagation guard (stand-in adaptation, logged):
    # this brain judges from a feed rebuilt once a minute,
    # so the lease accounting for a step can arrive a
    # cycle or two AFTER the step itself is visible. The
    # phone, judging its own fresh session, suspends at
    # once; a stand-in suspending on a lease that has not
    # had time to propagate manufactures false hand
    # changes (first seen live 2026-12-30 09:20, the
    # phone's accounted 7->8 step judged unaccounted).
    # An unaccounted mismatch is therefore a SUSPECT for
    # its first 180 s; only a mismatch still unaccounted
    # after that suspends, exactly as the phone's law
    # provides. A real hand change still suspends - three
    # minutes later, with the accounting given its chance.
    if label == "manual_suspend":
        sig = json.dumps(detail, sort_keys=True) + "|" + \
            str(hv["setpoint"] if hv else None)
        first = st.get("suspect_since_ms")
        if st.get("suspect_sig") != sig:
            st["suspect_sig"] = sig
            first = now
            st["suspect_since_ms"] = now
        if now - first < 180_000:
            st["suspended"] = False
            st.pop("suspended_ms", None)
            label = "suspect_unaccounted"
            detail = dict(detail)
            detail["suspect_age_s"] = (now - first) // 1000
        else:
            st.pop("suspect_sig", None)
            st.pop("suspect_since_ms", None)
            if detail.get("reason") == "setpoint_unaccounted":
                # 1.2.14: a setpoint drift the master's
                # own polls have confirmed stable for the
                # full suspect window RE-BASELINES instead
                # of benching the designated master. On
                # 2027-01-01 the phone (fossil failover,
                # pre-v3.89) stepped the unit without
                # writing the lease; the Pi could not
                # attribute it, suspended at 09:06, and sat
                # benched for 23 hours while the accidental
                # governor kept the cabin warm. Chad's
                # accounting law (2026-12-28): when
                # attribution is impossible, adopt-and-
                # observe, never block. The standing state
                # is adopted as the baseline, the drift is
                # logged loud, and governance continues.
                # The suspend residue keeps only the power
                # contradiction (unit running when every
                # record says off), which still suspends
                # above.
                seen = detail.get("seen")
                if seen is not None:
                    st["last_cmd_setpoint"] = seen
                st["last_cmd_power"] = "on"
                st["last_cmd_ms"] = now
                st["last_confirmed_ms"] = now
                st["suspended"] = False
                st.pop("suspended_ms", None)
                detail = dict(detail)
                detail["suspect_age_s"] = (now - first) // 1000
                label = "rebaseline_drift"
    elif label != "suspect_unaccounted":
        st.pop("suspect_sig", None)
        st.pop("suspect_since_ms", None)
    # A suspension that still stands is never silent
    # (1.2.14): the 2027-01-01 benching sat in the log
    # for 23 hours with nothing raising its voice. While
    # the label stands "suspended", an alert event lands
    # every 30 minutes once the suspension is 15 minutes
    # old, until it lifts.
    if label == "suspended":
        sus_ms = st.get("suspended_ms", 0)
        if sus_ms and now - sus_ms > 900_000 and \
                now - st.get("suspend_alert_ms", 0) \
                > 1_800_000:
            st["suspend_alert_ms"] = now
            log_row({"event": "master_suspended_alert",
                     "suspended_age_s":
                         (now - sus_ms) // 1000})
    eff = eff_decide(load_effectiveness(),
                     truth[0] if truth else None,
                     st.get("ff_outdoor_f"), hv, pol)
    eff_would_act = may_act and \
        eff.get("action") not in (None, "none")
    if eff_would_act and eff.get("action") == "power_on" \
            and not present_gate:
        eff_would_act = False
        eff["gate"] = "presence_gate"
    would_act = may_act and action != "none"
    gated = ""
    if not would_act and designated == "other" \
            and not failover and action != "none":
        gated = "designated_other"
    if would_act and action == "power_on" and not present_gate:
        gated = "presence_gate"
        would_act = False
    # Shadow fidelity while suspended: the standing
    # decision stays "suspended" (that IS the finding),
    # but the comparison also needs what the law would
    # decide from the standing state - computed on a
    # throwaway copy, mutating nothing.
    would2 = None
    if label == "suspended":
        import copy as _copy
        ghost = _copy.deepcopy(st)
        ghost["suspended"] = False
        # Argument order fixed 2026-12-30 (the control
        # build): this call previously passed truth and
        # pol swapped. Every ghost in the shadow window
        # resolved through decide()'s accounting branch
        # (via stale_record / foreign_step) before the
        # swapped values were read, so the window's
        # comparison stands; the defect is closed here
        # and the ghost path is unit-tested below.
        gl, ga, gd = decide(
            ghost, pol, hv,
            (truth[0], truth[1]) if truth else None,
            lease, now)
        would2 = {"decision": gl, "action": ga,
                  "detail": gd}
    # The master claim and, on a decision that calls
    # for it, the actuation (the owner's order, 2026-12-30:
    # the Pi becomes the designated master). The claim
    # is posted every cycle while designated - the
    # handover act and its renewal in one - so the
    # phone's brain sees holder "pi" on a live lease
    # and observes, the no-double-control discipline
    # the design prescribes. Actuation runs the
    # proven session discipline through heater_gatt:
    # poll first, send, settle, poll again, confirm
    # by read-back. A session that errors sent
    # nothing the record may claim: the command
    # bookkeeping rolls back to the snapshot, exactly
    # as a shadow cycle's would.
    claim = None
    act_out = None
    if designated == "self":
        since_s = st.get("lease_since_s")
        if not since_s or \
                now / 1000.0 - since_s > 1800:
            since_s = now / 1000.0
            st["lease_since_s"] = since_s
        claim = {
            "holder": "pi", "since": since_s,
            "until": now / 1000.0 + LEASE_S,
            "last_step_epoch": (lease or {}).get(
                "last_step_epoch"),
            "last_setpoint": (lease or {}).get(
                "last_setpoint"),
            "last_mode": (lease or {}).get("last_mode"),
            "last_step_by": (lease or {}).get(
                "last_step_by")}
    if would_act and CONTROL_PHASE_AUTHORIZED and \
            action in ("power_on", "power_off",
                       "set_level"):
        lvl = detail.get("level") \
            if isinstance(detail, dict) else None
        res = gatt_session("command", action, lvl)
        if res is None:
            res = {"before": None, "after": None,
                   "sent": [], "confirmed": False,
                   "error": "gatt_failed"}
        res["action"] = action
        if res.get("error"):
            for k, v in snap.items():
                if v is None:
                    st.pop(k, None)
                else:
                    st[k] = v
            log_row({"event": "actuator_error",
                     "action": action,
                     "error": res.get("error")})
            # The frame may have landed before the
            # session died (first seen live 2026-12-31
            # 10:57: a 6-to-5 step obeyed by the unit,
            # errored on the brain's side, rolled back
            # here to expecting 6, then judged as a
            # foreign hand change and suspended on).
            # The expectation is therefore uncertain
            # until the unit itself is asked; the next
            # cycle reconciles before accounting judges.
            st["act_error"] = {"action": action,
                               "level": lvl,
                               "ms": now, "tries": 0}
        else:
            act_out = res
            if claim is not None:
                claim["last_step_epoch"] = now / 1000.0
                claim["last_step_by"] = "pi"
                claim["last_mode"] = "level"
                after = res.get("after") or {}
                if action == "set_level" and lvl:
                    claim["last_setpoint"] = lvl
                elif after.get("setpoint") is not None:
                    claim["last_setpoint"] = \
                        after["setpoint"]
            log_row({"event": "actuated",
                     "action": action, "level": lvl,
                     "confirmed": res.get("confirmed"),
                     "sent": res.get("sent")})
            OWN_HV["view"] = own_hv_view(res.get("after"))
            OWN_HV["ms"] = now
            if res.get("after"):
                hs_ok = post_heater_state(
                    res["after"], now)
                log_row({"event": "heater_state_posted",
                         "ok": hs_ok,
                         "state": (res["after"] or {}).get(
                             "label")})
    if claim is not None:
        ok = post_master_row(
            claim, witness, present, now,
            label if act_out else "master_claim",
            act_out)
        st["witness_post"] = {
            "value": witness, "ms": now, "ok": ok}
        log_row({"event": "master_post", "ok": ok,
                 "actuated": act_out is not None})
    log_row({
        "stance": stance_shown,
        "stance_raw": stance,
        "master": master,
        "designated": designated,
        "failover": failover,
        "manual_hold": manual_hold_active,
        "would_act": would_act,
        "gate": gated or None,
        "decision": label, "action": action,
        "detail": detail,
        "eff": eff, "eff_would_act": eff_would_act,
        "would_if_unsuspended": would2,
        "truth_f": truth[0] if truth else None,
        "truth_age_s": (truth[1] // 1000 if truth else None),
        "truth_src": truth_meta.get("src"),
        "truth_raw_f": truth_meta.get("raw_f"),
        "target": pol["target"], "mode": pol["mode"],
        "band": [pol["band_low"], pol["band_high"]],
        "override": pol["override"],
        "heater": ({"state": hv["state_raw"],
                    "setpoint": hv["setpoint"],
                    "case_f": hv["case_f"],
                    "age_s": hv["age_s"]} if hv else None),
        "lease": lease,
        "claim": claim,
        "actuated": ({"action": act_out.get("action"),
                      "confirmed": act_out.get("confirmed"),
                      "sent": act_out.get("sent")}
                     if act_out else None),
        "presence_home": present_gate,
        "presence_phone": present,
        "pi_witness": witness,
        "ff": {k: st.get(k) for k in (
            "ff_effective_floor", "ff_outdoor_f",
            "ff_outdoor_age_s", "ff_rate_fph", "ff_active",
            "ff_disabled_reason")},
        "feed_ok": feed is not None,
    })
    save_state(st)


def main():
    os.makedirs(STATE_DIR, exist_ok=True)
    st = load_state()
    log_row({"event": "brain_started", "mode": "auto"})
    while True:
        try:
            cycle(st)
        except Exception as e:
            log_row({"event": "cycle_error",
                     "error": str(e)[:200]})
        time.sleep(CYCLE_S)


if __name__ == "__main__":
    main()
