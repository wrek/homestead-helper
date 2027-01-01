#!/usr/bin/env python3
"""heater_gatt.py - the Pi's actuator for the
the heater (Hcalory MVP2): a faithful port of the
phone's HeaterProtocol + HeaterGatt session
(proven live by the house since 2026-12-21), on
bleak/BlueZ. One session: connect, auth, poll,
optionally send command frames with the phone's
settle timings, poll again, disconnect. Every
send is confirmed by read-back before anything
reports it landed; a session that cannot poll
sends nothing.

Frame law (from the phone's HeaterProtocol.kt,
byte-for-byte): envelope 00 02 00 01 00 01 00
[cmdHi cmdLo] 00 00 [len] [payload] [checksum],
checksum = sum mod 256 of bytes 8..last payload
byte. Power map (pinned 2026-12-23): the 0E04
family's value 01 is STOP (running units only),
02 is START (settled-off units only); each is
inert in the wrong state. Level frame 0607,
payload the level byte itself, 1-10.

Session decode (from HeaterGatt.kt's decode):
the poller's proven gates - at least 38 bytes,
header 00 01, state-nibble in the known map; no
checksum gate, as the poller has decoded live
frames all along.
"""
import asyncio
import time
from datetime import datetime

import piconfig

# The address resolves through the configuration
# layer, like every other module's. (The defect
# this fixes, live 2026-12-30: this module kept
# the source placeholder as a directly-used
# constant while brain.py resolved its own copy -
# every actuation attempt dialed a nonexistent
# address and the heater ran uncontrolled while
# the brain logged actuator_error rows.)
piconfig.load()
HEATER_ADDR = piconfig.heater_addr(
    "00:00:00:00:00:10")
SVC_UUID = "0000bd39-0000-1000-8000-00805f9b34fb"
WRITE_UUID = "0000bdf7-0000-1000-8000-00805f9b34fb"
NOTIFY_UUID = "0000bdf8-0000-1000-8000-00805f9b34fb"
HEATER_PIN = "0000"


def _frame(cmd_hi, cmd_lo, payload):
    out = bytearray(12 + len(payload) + 1)
    out[0] = 0x00
    out[1] = 0x02
    out[2] = 0x00
    out[3] = 0x01
    out[4] = 0x00
    out[5] = 0x01
    out[6] = 0x00
    out[7] = cmd_hi
    out[8] = cmd_lo
    out[9] = 0x00
    out[10] = 0x00
    out[11] = len(payload)
    out[12:12 + len(payload)] = payload
    out[12 + len(payload)] = sum(out[8:12 + len(payload)]) % 256
    return bytes(out)


def compose_auth(pin=HEATER_PIN):
    pin = (pin or "0000").rjust(4, "0")
    body = bytes.fromhex("000200010001000a0c000005") + \
        b"\x01" + bytes(int(pin[i]) if i < len(pin) else 0
                        for i in range(4))
    return body + bytes([sum(body[8:]) % 256])


def status_poll_frame(now=None):
    now = now or datetime.now()
    return _frame(0x0A, 0x0A, bytes([
        now.hour, now.minute, now.second,
        now.isoweekday(), 0x00]))


def set_level_frame(level):
    return _frame(0x06, 0x07, bytes([level]))


def family0e04_frame(value):
    payload = bytearray(9)
    payload[8] = value
    return _frame(0x0E, 0x04, bytes(payload))


STATE_NAMES = {0x0: "off", 0x4: "turning off",
               0x8: "heating", 0xC: "ventilation",
               0xF: "error"}
STEP_NAMES = {0: "inactive", 1: "fan/blowing",
              3: "igniting", 5: "running", 7: "standby"}
MODE_NAMES = {0: "off", 1: "temperature",
              2: "level", 3: "ventilation"}


def decode_status(b):
    if len(b) < 38:
        return None
    if b[0] != 0x00 or b[1] != 0x01:
        return None
    b20 = b[20]
    hi, lo = b20 >> 4, b20 & 0x0F
    state_name = STATE_NAMES.get(hi)
    if state_name is None:
        return None

    def be16(off):
        return (b[off] << 8) | b[off + 1]

    def signed(sign_off, val_off):
        v = be16(val_off) / 10.0
        return -v if b[sign_off] == 1 else v

    mode = b[21]
    error = state_name == "error"
    unit_f = b[37] == 1
    case = signed(26, 27)
    cabin = signed(29, 30)
    st = {
        "state": state_name,
        "step": STEP_NAMES.get(lo, "step %d" % lo),
        "mode": mode,
        "mode_name": MODE_NAMES.get(mode, "mode %d" % mode),
        "setpoint": None if error else b[22],
        "fault": ("E%02d" % b[22]) if error else None,
        "supply_v": be16(24) / 10.0,
        "case_f": case if unit_f else case * 9 / 5 + 32,
        "cabin_f": cabin if unit_f else cabin * 9 / 5 + 32,
        "unit_fahrenheit": unit_f,
        "auto_start_stop": b[23],
    }
    st["running"] = state_name in ("heating", "ventilation")
    st["off"] = state_name == "off" and mode == 0
    st["turning_off"] = state_name == "turning off"
    st["error"] = error
    st["label"] = ("error " + (st["fault"] or "")).strip() \
        if error else "%s, %s" % (state_name, st["step"])
    return st


async def _session(work):
    from bleak import BleakClient
    frames = []

    def on_notify(_char, data):
        frames.append(bytes(data))

    async with BleakClient(HEATER_ADDR, timeout=20.0) as client:
        await client.start_notify(NOTIFY_UUID, on_notify)
        await asyncio.sleep(0.7)
        await client.write_gatt_char(
            WRITE_UUID, compose_auth(), response=False)

        async def poll():
            frames.clear()
            await client.write_gatt_char(
                WRITE_UUID, status_poll_frame(),
                response=False)
            deadline = time.time() + 3.5
            while time.time() < deadline:
                for f in reversed(frames):
                    st = decode_status(f)
                    if st is not None:
                        return st
                await asyncio.sleep(0.15)
            return None

        async def send(frame, sent):
            await client.write_gatt_char(
                WRITE_UUID, frame, response=False)
            sent.append(frame.hex())

        return await work(poll, send)


async def _run_command(action, level):
    sent = []

    async def work(poll, send):
        before = await poll()
        if before is None:
            return {"before": None, "after": None,
                    "sent": sent, "confirmed": False,
                    "error": "no_status_before"}
        after = None
        confirmed = False
        if action == "power_on":
            await send(family0e04_frame(2), sent)
            await asyncio.sleep(2.5)
            after = await poll()
            if after is not None and not after["off"] \
                    and level is not None \
                    and after["setpoint"] != level:
                await send(set_level_frame(level), sent)
                await asyncio.sleep(1.2)
                after = await poll()
            confirmed = after is not None and not after["off"]
        elif action == "power_off":
            await send(family0e04_frame(1), sent)
            await asyncio.sleep(2.5)
            after = await poll()
            confirmed = after is not None and (
                after["off"] or after["turning_off"])
        elif action == "set_level":
            if level is None or not (1 <= level <= 10):
                return {"before": before, "after": None,
                        "sent": sent, "confirmed": False,
                        "error": "level_out_of_range"}
            await send(set_level_frame(level), sent)
            await asyncio.sleep(1.2)
            after = await poll()
            confirmed = after is not None and \
                after["setpoint"] == level
        else:
            return {"before": before, "after": None,
                    "sent": sent, "confirmed": False,
                    "error": "unknown_action"}
        return {"before": before, "after": after,
                "sent": sent, "confirmed": confirmed,
                "error": None}

    return await _session(work)


async def _poll_only():
    async def work(poll, send):
        st = await poll()
        return {"before": st, "after": None, "sent": [],
                "confirmed": st is not None,
                "error": None if st else "no_status"}
    return await _session(work)


def _run_sync(coro_factory):
    """One session, retried once on a session-level
    failure (the standing retry law: a couple of
    tries before giving up - GATT connects from
    this box fail intermittently under the
    listener's active scanning, and a single
    attempt's failure is not a finding)."""
    last = None
    for _attempt in (1, 2):
        try:
            r = asyncio.run(coro_factory())
        except Exception as e:
            r = {"before": None, "after": None,
                 "sent": [], "confirmed": False,
                 "error": "session_%s" % str(e)[:120]}
        if not str(r.get("error") or "").startswith(
                "session_"):
            return r
        last = r
    return last


# Panel behavior, the owner's ground truth
# (2026-12-30, observed at the unit): a level or
# power command from this actuator WAKES the
# heater's display - the panel lights when a
# change command lands. A lit panel in the
# evening is therefore the expected shadow of
# the master stepping the unit, not a fault and
# not a held connection (sessions here are
# per-command and closed; nothing in the frame
# set addresses a display characteristic). The
# next panel question starts from this fact.
def run_command(action, level=None):
    """Synchronous road for the brain's cycle.
    Returns the session record; never raises."""
    return _run_sync(lambda: _run_command(action, level))


def poll_only():
    return _run_sync(_poll_only)


if __name__ == "__main__":
    import json
    import sys
    if len(sys.argv) > 1 and sys.argv[1] == "poll":
        print(json.dumps(poll_only()))
    elif len(sys.argv) > 2 and sys.argv[1] == "command":
        lvl = int(sys.argv[3]) if len(sys.argv) > 3 else None
        print(json.dumps(run_command(sys.argv[2], lvl)))
    else:
        print("usage: heater_gatt.py poll|command <action> [level]")
