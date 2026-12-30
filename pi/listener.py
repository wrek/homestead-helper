#!/usr/bin/env python3
"""Homestead Pi listener - phase 1: passive BLE inventory.

Continuous passive BLE scanning with advertisement decoding
for the house formats: ThermoPro TP35x temperature sensors,
Victron Instant Readout (Smart Battery Sense layout), and
the Hcalory heater's advertisements. NO GATT connections,
NO control of anything - this service only listens.

State and logs live in /var/log/homestead-pi/:
  sightings.jsonl  first-seen and value-change events
  inventory.json   the rolling device table, rewritten
                   every 15 s

Decoders are ports of the phone app's, verified against
the same captures:
  ThermoPro: manufacturer payload c2 TT 00 HH 22 0b 01 -
  bytes 1-2 temperature LE u16 in tenths C, byte 3
  humidity. On BlueZ the first two payload bytes arrive
  as the "company id" (and vary with the temperature), so
  the payload is reconstructed as company-le + value.
  Victron: company 0x02E1 envelope - [2..3] model id LE,
  [4] readout type, [5..6] IV LE, [7] key check byte,
  [8..] AES-CTR-LE ciphertext; Battery Sense plaintext:
  volts = s16 at [2..3] / 100, aux mode = [8] & 3 (2 =
  temperature), temp = u16 at [6..7] / 100 - 273.15.
  Keys load from /etc/homestead-pi/keys.json (root-only),
  keyed "home" and "cabin1" by device address below.
"""

import asyncio
import json
import subprocess
import sys
import time
from datetime import datetime, timezone

from bleak import BleakScanner
from cryptography.hazmat.primitives.ciphers import (
    Cipher,
    algorithms,
    modes,
)

STATE_DIR = "/var/log/homestead-pi"
KEYS_PATH = "/etc/homestead-pi/keys.json"
HEARTBEAT_S = 60

VICTRON_KEYS_BY_ADDR = {}
try:
    with open(KEYS_PATH) as f:
        _keys = json.load(f)
    if _keys.get("home"):
        VICTRON_KEYS_BY_ADDR["00:00:00:00:00:20"] = bytes.fromhex(
            _keys["home"]
        )
    if _keys.get("cabin1"):
        VICTRON_KEYS_BY_ADDR["00:00:00:00:00:21"] = bytes.fromhex(
            _keys["cabin1"]
        )
except Exception as e:
    print(f"keys not loaded ({e}); Victron stays structural",
          flush=True)

KNOWN = {
    "00:00:00:00:00:30": ("temppro", "TP357S cabin (truth)"),
    "00:00:00:00:00:31": ("temppro", "TempPro outdoor sensor"),
    "00:00:00:00:00:10": ("heater", "the heater"),
    "00:00:00:00:00:20": ("victron", "Victron home bank sense"),
    "00:00:00:00:00:21": ("victron", "Victron second bank"),
}
HEATER_SERVICE = "0000bd39-0000-1000-8000-00805f9b34fb"

# Runtime configuration (Pi Stage A): the
# designated config document overrides the device
# addresses when it speaks; the table above is the
# pre-document state, identical by construction.
# The Victron key map follows the same remap (the
# keys themselves live only in the root-only keys
# file, never in source).
import piconfig


def _remap(table, pairs):
    out = {}
    for addr, val in table.items():
        out[addr] = val
    for old, new in pairs:
        if new != old and old in out:
            out[new] = out.pop(old)
    return out


_ADDR_PAIRS = [
    ("00:00:00:00:00:30",
     piconfig.sensor_addr("indoor", "00:00:00:00:00:30")),
    ("00:00:00:00:00:31",
     piconfig.sensor_addr("outdoor", "00:00:00:00:00:31")),
    ("00:00:00:00:00:10",
     piconfig.heater_addr("00:00:00:00:00:10")),
    ("00:00:00:00:00:20",
     piconfig.victron_addr("home", "00:00:00:00:00:20")),
    ("00:00:00:00:00:21",
     piconfig.victron_addr("second", "00:00:00:00:00:21")),
]
KNOWN = _remap(KNOWN, _ADDR_PAIRS)
VICTRON_KEYS_BY_ADDR = _remap(VICTRON_KEYS_BY_ADDR, _ADDR_PAIRS)
OUTDOOR_ADDR = dict(_ADDR_PAIRS)["00:00:00:00:00:31"]

devices = {}


def now_iso():
    return datetime.now(timezone.utc).astimezone().isoformat(
        timespec="seconds"
    )


def log_event(obj):
    obj = dict(obj)
    obj["ts"] = now_iso()
    line = json.dumps(obj)
    print(line, flush=True)
    try:
        with open(f"{STATE_DIR}/sightings.jsonl", "a") as f:
            f.write(line + "\n")
    except Exception:
        pass


LAST_REJECT = {}


def decode_temppro(mfr):
    """Decode one TempPro advertisement. Plausibility
    bounds (2026-12-30, the owner's safety batch, Everyman
    item 3 — the same law as the phone decoder): outside
    -40..+85 C or humidity above 100 is a malformed or
    mis-encoded packet, dropped here and recorded in
    LAST_REJECT with the raw payload, never passed to
    the brain. The negative-temperature encoding is
    unpinned; if negatives arrive as two's complement
    the unsigned read lands far above +85 and is
    rejected, and the kept raw bytes are the evidence
    the encoding will be pinned from. Do not guess."""
    for cid, val in mfr.items():
        payload = cid.to_bytes(2, "little") + bytes(val)
        if len(payload) >= 7 and payload[0] == 0xC2:
            tenths = payload[1] | (payload[2] << 8)
            temp_c = tenths / 10.0
            humidity = payload[3]
            if temp_c < -40.0 or temp_c > 85.0 or humidity > 100:
                LAST_REJECT.clear()
                LAST_REJECT.update({
                    "temp_c_raw": round(temp_c, 1),
                    "humidity": humidity,
                    "payload_hex": payload.hex(),
                })
                return None
            return {
                "temp_f": round(temp_c * 9.0 / 5.0 + 32.0, 1),
                "temp_c": round(temp_c, 1),
                "humidity": humidity,
                "tail_hex": payload[4:7].hex(),
            }
    return None


def victron_decrypt(data, key, iv_lo, iv_hi):
    enc = Cipher(algorithms.AES(key), modes.ECB()).encryptor()
    counter = bytearray(16)
    counter[0] = iv_lo
    counter[1] = iv_hi
    out = bytearray()
    off = 0
    while off < len(data):
        ks = enc.update(bytes(counter))
        n = min(16, len(data) - off)
        for i in range(n):
            out.append(data[off + i] ^ ks[i])
        off += n
        for i in range(16):
            counter[i] = (counter[i] + 1) & 0xFF
            if counter[i] != 0:
                break
    return bytes(out)


def decode_victron(addr, mfr):
    val = mfr.get(0x02E1)
    if val is None or len(val) < 10:
        return None
    val = bytes(val)
    out = {
        "model_id": val[2] | (val[3] << 8),
        "readout_type": val[4],
    }
    key = VICTRON_KEYS_BY_ADDR.get(addr.upper())
    if key is None:
        out["decode"] = "structural only (no key seated)"
        return out
    if val[7] != key[0]:
        # Not an instant-readout frame: Victron units
        # alternate a second payload shape on the same
        # company id (observed on the home bank: frames
        # opening 01/02 99 fb ea 35 a0). The phone drops
        # these on the same key check. They never replace
        # the last good readout; the caller counts them.
        out["decode"] = "other_frame"
        out["frame_head"] = val[:4].hex()
        return out
    plain = victron_decrypt(val[8:], key, val[5], val[6])
    if len(plain) < 9:
        out["decode"] = "plaintext too short"
        return out

    def u16(o):
        return plain[o] | (plain[o + 1] << 8)

    raw_v = u16(2)
    if raw_v == 0x7FFF:
        out["decode"] = "voltage not available"
        return out
    volts = (raw_v - 0x10000 if raw_v >= 0x8000 else raw_v) / 100.0
    aux_mode = plain[8] & 0x03
    out["volts"] = round(volts, 2)
    if not (0.0 <= volts <= 60.0):
        # A frame whose key-check byte matched by
        # chance decrypts to garbage with a valid
        # shape (proven live 2026-12-30 15:22 EST:
        # -27.5 V / -272.89 C from the alternate
        # payload family). Plausibility is the gate
        # the coincidence cannot pass: the values
        # stay in the record, the decode is marked,
        # and the caller never seats it over the
        # last good readout.
        out["decode"] = "implausible"
        return out
    if aux_mode == 2:
        temp_c = u16(6) / 100.0 - 273.15
        out["temp_c"] = round(temp_c, 2)
        out["temp_f"] = round(temp_c * 9.0 / 5.0 + 32.0, 1)
        if not (-40.0 <= temp_c <= 85.0):
            out["decode"] = "implausible"
            return out
        out["decode"] = "ok"
    else:
        out["decode"] = f"ok, no temperature (aux mode {aux_mode})"
    return out


def classify(addr, name, adv):
    a = addr.upper()
    if a in KNOWN:
        return KNOWN[a]
    tp = decode_temppro(adv.manufacturer_data or {})
    if tp is not None:
        return ("temppro", "ThermoPro family (unknown unit)")
    if 0x02E1 in (adv.manufacturer_data or {}):
        return ("victron", "Victron (unknown unit)")
    uuids = [u.lower() for u in (adv.service_uuids or [])]
    if HEATER_SERVICE in uuids or (name and "Heater" in name):
        return ("heater", "Heater (unknown unit)")
    return ("unknown", "")


AD_QUEUE = None  # set in main(); the callback only enqueues
TP_KEYS = {}     # per-device TempPro company-id key sets

# The raw-HCI TempPro road (2026-12-30, the
# second freeze): BlueZ's merged manufacturer
# view cannot rank its accumulated entries by
# recency - proven by probe: 39 accumulated
# keys, the dictionary order static, the cabin
# value pinnable at a peak for hours while the
# sensor falls through temperatures it has
# advertised before. A raw HCI socket receives
# every advertising report unmerged, exactly
# the phone's view. Addresses in this map are
# fed by that road (value: last frame epoch);
# the bleak callback drops its merged adverts
# for an address the raw road has fed within
# the last 30 seconds, so the two views never
# compete for the seat.
RAW_TP_LIVE = {}


def on_advert(device, adv):
    # Keep the scan callback nearly free: enqueue the raw
    # advertisement and let the drain task do the decode
    # work. A heavy callback was proven live 2026-12-30
    # to shed the TempPro's burst frames - the session
    # pinned at the sequence's first value (17.4 C) for
    # an hour while light one-off scans heard the whole
    # rotating sequence.
    addr_up = device.address.upper()
    if time.time() - RAW_TP_LIVE.get(addr_up, 0) < 30:
        # The raw road owns this family's seat;
        # the merged view must not compete.
        return
    if AD_QUEUE is not None:
        AD_QUEUE.append((
            addr_up,
            adv.local_name or device.name or "",
            dict(adv.manufacturer_data or {}),
            list(adv.service_uuids or []),
            adv.rssi,
        ))


class _Adv:
    """Minimal adv shim for classify()/decoders."""

    def __init__(self, mfr, uuids, name, rssi):
        self.manufacturer_data = mfr
        self.service_uuids = uuids
        self.local_name = name
        self.rssi = rssi


def _seat_tp(ent, addr, kind, p, cid):
    """Seat one decoded TempPro payload as the
    device's current reading, under the safety
    batch's bounds. Shared by the merged-view
    path and the raw-HCI path."""
    tc = (p[1] | (p[2] << 8)) / 10.0
    hum = p[3]
    if tc < -40.0 or tc > 85.0 or hum > 100:
        # Bounds (safety batch 2026-12-30): keep
        # the last good current; record the
        # rejection with its raw bytes.
        rej = {
            "temp_c_raw": round(tc, 1),
            "humidity": hum,
            "payload_hex": p.hex(),
        }
        if ent.get("tp_reject") != rej:
            ent["tp_reject"] = rej
            log_event({
                "event": "decode_rejected",
                "address": addr, "kind": kind,
                **rej,
                "zero_watch": (
                    addr == OUTDOOR_ADDR),
            })
        return
    ent.pop("tp_reject", None)
    ent["tp_current"] = {
        "temp_c": round(tc, 1),
        "temp_f": round(
            tc * 9.0 / 5.0 + 32.0, 1),
        "humidity": hum,
        "tail_hex": p[4:7].hex(),
    }
    # The forward row's mfr map, in the phone's
    # posted shape: ONLY the entry decoded as
    # current (the merged BlueZ dict carries
    # every temperature ever seen; forwarding it
    # whole would hand the collector the freeze
    # this decode exists to escape).
    ent["tp_mfr"] = {str(cid): p[2:].hex()}


def process_advert(addr, name, mfr, uuids, rssi):
    adv = _Adv(mfr, uuids, name, rssi)
    kind, label = classify(addr, name, adv)
    decoded = None
    if kind == "temppro":
        decoded = decode_temppro(adv.manufacturer_data or {})
    elif kind == "victron":
        decoded = decode_victron(addr, adv.manufacturer_data or {})
        if decoded is not None and \
                decoded.get("decode") == "ok":
            # The envelope bytes ride the forward
            # row as data_hex (the phone's cabin
            # road carries them the same way; the
            # collector's cabin decode reads them).
            env = (adv.manufacturer_data or {}).get(0x02E1)
            if env:
                pending_victron_hex[addr] = bytes(env).hex()
    elif kind == "heater":
        decoded = {
            "name": name,
            "services": list(adv.service_uuids or []),
        }
    now = time.time()
    ent = devices.get(addr)
    if ent is None:
        ent = {
            "address": addr,
            "kind": kind,
            "label": label,
            "name": name,
            "first_seen": now_iso(),
            "count": 0,
            "rssi_last": None,
            "rssi_best": None,
            "decoded": None,
            "alt_frames": 0,
            "last_change": 0.0,
            "last_log": 0.0,
            "tp_prev_temp": None,
            "tp_pending": None,
        }
        devices[addr] = ent
        log_event({"event": "first_seen", "address": addr,
                   "kind": kind, "label": label, "name": name,
                   "rssi": adv.rssi, "decoded": decoded})
        ent["last_log"] = now
    if kind == "temppro":
        # ROOT CAUSE, proven 2026-12-30: this family's
        # company id VARIES with the temperature (the
        # temp low byte rides in it), so BlueZ's merged
        # manufacturer_data accumulates ONE ENTRY PER
        # TEMPERATURE the sensor has ever advertised -
        # and a naive first-entry decode pins forever
        # at the oldest (the Pi sat at 17.4 C for an
        # hour while the sensor stood at 18.4). The
        # first fix (decode the entry whose key is NEW
        # since the previous advertisement) cured the
        # climb and failed the fall, the same evening:
        # descending through temperatures advertised
        # on the way up, no key is ever new again, and
        # the value pinned at the peak (76.8 F) while
        # the cabin fell to the band floor and the
        # master, reading a fresh-aged lie, held the
        # heater off. A probe that evening proved the
        # merged dictionary carries no recency signal
        # at all (39 keys, static order). The durable
        # road is the raw HCI socket below: every
        # advertising report, unmerged - the phone's
        # view. The key-set path remains only as the
        # degraded fallback for when the raw socket
        # cannot open.
        mfr = mfr or {}
        c2 = {}
        for cid, val in mfr.items():
            p = cid.to_bytes(2, "little") + bytes(val)
            if len(p) >= 7 and p[0] == 0xC2:
                c2[cid] = p
        if c2:
            # Key sets live OUTSIDE the device entry: a
            # set inside it crashed write_inventory's
            # json.dump (not serializable) and looped
            # the service 25 times on 2026-12-30.
            if "raw-hci" in (uuids or []):
                # A single unmerged frame from the
                # raw road: it IS the current
                # reading, no key archaeology.
                cid0, p0 = next(iter(c2.items()))
                _seat_tp(ent, addr, kind, p0, cid0)
            else:
                last_keys = TP_KEYS.get(addr) or set()
                new_keys = [k for k in c2
                            if k not in last_keys]
                if new_keys:
                    _seat_tp(ent, addr, kind,
                             c2[new_keys[-1]],
                             new_keys[-1])
                TP_KEYS[addr] = set(c2.keys())
            decoded = ent.get("tp_current") or decoded
            # Zero-crossing watch (safety batch): flag
            # outdoor readings near/below freezing so the
            # negative encoding can be pinned from them.
            if (addr == OUTDOOR_ADDR and decoded
                    and decoded.get("temp_c") is not None
                    and decoded["temp_c"] <= 2.0):
                ent["zero_watch"] = True
    ent["count"] += 1
    ent["last_seen"] = now_iso()
    ent["last_seen_epoch"] = now
    if name:
        ent["name"] = name
    ent["rssi_last"] = adv.rssi
    if adv.rssi is not None and (
        ent["rssi_best"] is None or adv.rssi > ent["rssi_best"]
    ):
        ent["rssi_best"] = adv.rssi
    if decoded is not None and decoded.get("decode") == "other_frame":
        # Counted, never stored over the last good readout,
        # never logged per-frame (they arrive at full
        # advertisement rate).
        ent["alt_frames"] += 1
        ent["alt_frame_head"] = decoded.get("frame_head")
        decoded = None
    if decoded is not None and \
            decoded.get("decode") == "implausible":
        # Same discipline as other_frame: counted,
        # never seated over the last good readout,
        # never forwarded. (The 2026-12-30 15:22
        # garbage frame carried volts -27.5 into a
        # forward batch; the collector refused the
        # whole batch and the kept batch starved
        # the leg for 25 minutes.)
        ent["implausible_frames"] = \
            ent.get("implausible_frames", 0) + 1
        decoded = None
    changed = decoded is not None and decoded != ent["decoded"]
    if decoded is not None:
        ent["decoded"] = decoded
    if changed or now - ent["last_log"] >= HEARTBEAT_S:
        row = {"event": "reading", "address": addr,
               "kind": kind, "rssi": adv.rssi,
               "decoded": ent["decoded"],
               "alt_frames": ent["alt_frames"]}
        if ent.get("zero_watch"):
            row["zero_watch"] = True
        log_event(row)
        fwd = build_forward_row(ent)
        if fwd is not None:
            _forward_pending.append(fwd)
        ent["last_log"] = now


def write_inventory():
    table = sorted(
        devices.values(), key=lambda e: e["address"]
    )
    snap = {"written": now_iso(), "devices": table}
    tmp = f"{STATE_DIR}/inventory.json.tmp"
    with open(tmp, "w") as f:
        # default=str: a listener must never die on its
        # own bookkeeping (2026-12-30 crash loop).
        json.dump(snap, f, indent=1, default=str)
    import os
    os.replace(tmp, f"{STATE_DIR}/inventory.json")


# ---------- forwarding (the third collector) ----------
# Chad's principle (2026-12-30): the master device
# forwards its information; every device uploads to
# the server and all of it compiles into one
# timeline. Each decoded-change event (the same
# trigger that writes the sightings log's reading
# rows, heartbeat included) also queues a forward
# row in the phone's posted shapes with src "pi";
# a loop posts the queued rows to the same upload
# road the brain's rows travel every 20 seconds.
# IT owns the merge (2026-12-30): timestamp dedupe
# with the phone winning inside a 50-second window,
# pi rows filling where the phone is silent. Row
# timestamps are the readings' own local stamps.
# Battery rows carry the bank temperature under
# bank_temp_f beside the phone shape's tc field
# (the 2026-12-26 convention: the Victron temp is
# the bank's own, never the display temperature).
# Forwarding never touches the radio path, and a
# failed post keeps the batch for the next cycle
# (capped).

FORWARD_URL = piconfig.upload_url(
    "https://example.com/upload")
FORWARD_TOKEN_PATH = piconfig.token_path(
    "/etc/homestead-pi/upload-token.txt")
HOME_ADDR = dict(_ADDR_PAIRS)["00:00:00:00:00:20"]
SECOND_ADDR = dict(_ADDR_PAIRS)["00:00:00:00:00:21"]
HEATER_ADDR = dict(_ADDR_PAIRS)["00:00:00:00:00:10"]
_forward_pending = []
pending_victron_hex = {}


def build_forward_row(ent):
    dec = ent.get("decoded")
    if not dec:
        return None
    seen = ent.get("last_seen_epoch") or 0
    if not seen:
        return None
    ts = datetime.fromtimestamp(seen).astimezone().isoformat(
        timespec="seconds")
    t_ms = int(seen * 1000)
    addr = ent.get("address")
    kind = ent.get("kind")
    if kind == "victron" and dec.get("volts") is not None:
        if addr == HOME_ADDR:
            row = {"ts": ts, "v": dec["volts"], "src": "pi"}
            if dec.get("temp_c") is not None:
                row["tc"] = dec["temp_c"]
            if dec.get("temp_f") is not None:
                row["bank_temp_f"] = dec["temp_f"]
            return row
        if addr == SECOND_ADDR:
            row = {"ts": ts, "mac": addr,
                   "volts": dec["volts"], "src": "pi"}
            if dec.get("temp_c") is not None:
                row["temp_c"] = dec["temp_c"]
            if pending_victron_hex.get(addr):
                row["data_hex"] = \
                    pending_victron_hex[addr]
            return row
        return None
    if kind == "temppro" and dec.get("temp_f") is not None:
        return {
            "kind": "temppro", "t": t_ms, "ts": ts,
            "mac": addr, "name": ent.get("name"),
            "rssi": ent.get("rssi_last"), "src": "pi",
            "raw": "",
            "mfr": ent.get("tp_mfr") or {},
            "svc": {}, "uuids": [],
            "decoded": {
                "temp_c": dec.get("temp_c"),
                "temp_f": dec.get("temp_f"),
                "humidity": dec.get("humidity"),
                "tail": dec.get("tail_hex"),
                "t": t_ms,
            },
        }
    if kind == "heater":
        return {
            "kind": "heater", "t": t_ms, "ts": ts,
            "mac": addr,
            "name": dec.get("name") or "the heater",
            "rssi": ent.get("rssi_last"), "src": "pi",
        }
    return None


def post_forward(rows):
    import urllib.request
    with open(FORWARD_TOKEN_PATH) as f:
        token = f.read().strip()
    body = json.dumps(rows).encode()
    req = urllib.request.Request(
        FORWARD_URL, data=body, method="POST")
    req.add_header("Content-Type", "application/json")
    req.add_header("X-Upload-Token", token)
    with urllib.request.urlopen(req, timeout=20) as resp:
        return resp.status == 200


async def forward_loop():
    while True:
        await asyncio.sleep(20)
        if not _forward_pending:
            continue
        rows = list(_forward_pending)
        try:
            ok = await asyncio.to_thread(post_forward, rows)
        except Exception as e:
            if getattr(e, "code", None) == 400 and \
                    len(rows) > 1:
                # A 400 is the collector refusing a
                # row, not a road failure: keeping
                # the whole batch would starve the
                # leg on one bad row forever (the
                # 2026-12-30 stall). Shed the oldest
                # half - the shed readings stay in
                # the sightings log - and let the
                # newer half retry on the next pass.
                shed = len(rows) // 2
                del _forward_pending[:shed]
                log_event({"event": "forward_shed",
                           "rows": shed,
                           "reason": "http_400"})
                print(f"forward refused (400); shed "
                      f"{shed} oldest rows", flush=True)
            else:
                print(f"forward failed ({e}); batch kept",
                      flush=True)
            continue
        if ok:
            del _forward_pending[:len(rows)]
            log_event({"event": "forwarded",
                       "rows": len(rows)})
        if len(_forward_pending) > 480:
            del _forward_pending[:-480]


def radio_care():
    for cmd in (
        ["/usr/sbin/rfkill", "unblock", "bluetooth"],
        ["/usr/bin/bluetoothctl", "power", "on"],
    ):
        try:
            r = subprocess.run(cmd, capture_output=True,
                               text=True, timeout=20)
            log_event({"event": "radio_care",
                       "cmd": " ".join(cmd),
                       "rc": r.returncode,
                       "out": (r.stdout or r.stderr or "")
                       .strip()[:200]})
        except Exception as e:
            log_event({"event": "radio_care",
                       "cmd": " ".join(cmd), "error": str(e)})


async def drain_queue():
    while True:
        while AD_QUEUE:
            addr, name, mfr, uuids, rssi = AD_QUEUE.popleft()
            try:
                process_advert(addr, name, mfr, uuids, rssi)
            except Exception as e:
                log_event({"event": "process_error",
                           "address": addr,
                           "error": str(e)[:200]})
        await asyncio.sleep(0.1)


def _hci_temppro_thread():
    """Raw HCI advertising reports for the TempPro
    family. Opens an HCI socket on the house
    adapter and reads LE Advertising Report events
    directly - bluetoothd owns the scan; this
    socket only listens, the btmon road. Each
    report for a known TempPro address is enqueued
    as a single-entry manufacturer dict marked
    'raw-hci', indistinguishable downstream from
    the phone's raw frames. Any failure leaves the
    bleak merged path in place (degraded, and the
    failure is logged, never silent)."""
    import socket
    import struct
    import threading  # noqa: F401  (thread started by caller)
    tp_addrs = {a for a, (k, _l) in KNOWN.items()
                if k == "temppro"}
    try:
        s = socket.socket(socket.AF_BLUETOOTH,
                          socket.SOCK_RAW, 1)
        # hci_filter: event packets only, LE Meta
        # event (0x3E) unmasked.
        flt = struct.pack(
            "<LLLHxx", 1 << 4, 0, 1 << (0x3E - 32), 0)
        s.setsockopt(socket.SOL_HCI, 2, flt)
        try:
            s.bind((0,))
        except Exception:
            s.bind(0)
    except Exception as e:
        log_event({"event": "hci_raw_unavailable",
                   "error": str(e)[:120]})
        return
    log_event({"event": "hci_raw_started",
               "addrs": sorted(tp_addrs)})
    while True:
        try:
            pkt = s.recv(4096)
        except Exception as e:
            log_event({"event": "hci_raw_error",
                       "error": str(e)[:120]})
            return
        if len(pkt) < 4 or pkt[0] != 0x04 \
                or pkt[1] != 0x3E or pkt[3] != 0x02:
            continue
        body = pkt[3:3 + pkt[2]]
        n = body[1]
        off = 2
        for _ in range(n):
            if off + 9 > len(body):
                break
            dlen = body[off + 8]
            data = body[off + 9:off + 9 + dlen]
            tail = off + 9 + dlen
            rssi = body[tail] - 256 if tail < len(body) \
                and body[tail] > 127 else \
                (body[tail] if tail < len(body) else 0)
            addr = ":".join(
                "%02X" % b
                for b in reversed(body[off + 2:off + 8]))
            off = tail + 1
            if addr not in tp_addrs:
                continue
            i = 0
            while i + 1 < len(data):
                ln = data[i]
                if ln == 0 or i + 1 + ln > len(data):
                    break
                if data[i + 1] == 0xFF and ln >= 3:
                    val = data[i + 2:i + 1 + ln]
                    cid = val[0] | (val[1] << 8)
                    payload = bytes(val)
                    if payload and payload[0] == 0xC2 \
                            and len(payload) >= 7:
                        RAW_TP_LIVE[addr] = time.time()
                        if AD_QUEUE is not None:
                            AD_QUEUE.append((
                                addr, "",
                                {cid: payload[2:]},
                                ["raw-hci"], rssi))
                i += 1 + ln


async def main():
    import os
    global AD_QUEUE
    import collections
    AD_QUEUE = collections.deque(maxlen=5000)
    import threading
    threading.Thread(target=_hci_temppro_thread,
                     daemon=True).start()
    os.makedirs(STATE_DIR, exist_ok=True)
    radio_care()
    asyncio.ensure_future(drain_queue())
    asyncio.ensure_future(forward_loop())
    # Straight to active, exactly the construction the
    # one-off diagnostic scans use: the passive attempt
    # (which always fails on this BlueZ) left a
    # half-registered session that wedged this sensor's
    # stream at its first frame (proven 2026-12-30:
    # listener pinned at the sequence's first value
    # across restarts while fresh diagnostic sessions
    # heard the full rotating sequence).
    scanner = BleakScanner(detection_callback=on_advert,
                           scanning_mode="active")
    await scanner.start()
    log_event({"event": "scan_started", "mode": "active"})
    # Recycle the scan session every 5 minutes: every
    # working receiver of the house's TempPro stream
    # duty-cycles its scanner (the phone scans 15 s in
    # 60), and a continuous BlueZ session was proven
    # live 2026-12-30 to wedge on this sensor's cached
    # advertisement - fresh values stopped arriving
    # while last_seen stayed fresh. A fresh session
    # hears the live stream (verified by one-off scans).
    started = time.time()
    try:
        while True:
            await asyncio.sleep(15)
            write_inventory()
            if time.time() - started >= 300:
                await scanner.stop()
                scanner = BleakScanner(
                    detection_callback=on_advert,
                    scanning_mode="active")
                await scanner.start()
                started = time.time()
                log_event({"event": "scan_recycled",
                           "mode": "active"})
    finally:
        await scanner.stop()


if __name__ == "__main__":
    try:
        asyncio.run(main())
    except KeyboardInterrupt:
        sys.exit(0)
