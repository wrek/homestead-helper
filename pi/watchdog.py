#!/usr/bin/env python3
"""The hearing watchdog (Pi 1.2.6).

Born of the night of 2026-12-30/31: the listener's scan
wedged at 00:19 with the process alive, the adapter powered
and the journal silent, and nothing noticed for nine and a
half hours - the radio guard watches the adapter's POWER,
and the power never dropped. This watchdog watches the
HEARING itself: if the sightings log gains no new entry for
SILENCE_S seconds while the listener service is active, the
listener is restarted. A wedged scan cures on restart
(proven 2026-12-31 ~09:52, hearing restored in 45 s).

Discipline: at most one restart per COOLDOWN_S; a restart
that does not restore the flow within CURE_WAIT_S counts as
a failed cure; MAX_FAILED failed cures escalate (a loud log
line) and back off for BACKOFF_S - a dead adapter is a
human-tier fault, not a restart loop.
"""
import json
import os
import subprocess
import sys
import time

SIGHTINGS = "/var/log/homestead-pi/sightings.jsonl"
INVENTORY = "/var/log/homestead-pi/inventory.json"
LOG = "/var/log/homestead-pi/watchdog.log"
STATUS = "/var/log/homestead-pi/watchdog-status.json"
SILENCE_S = 300          # five silent minutes = wedged
CHECK_S = 60
COOLDOWN_S = 900         # one restart per 15 minutes
CURE_WAIT_S = 300        # flow must resume within 5 minutes
MAX_FAILED = 3
BACKOFF_S = 6 * 3600


def log(msg):
    line = "%s %s" % (time.strftime("%Y-%m-%dT%H:%M:%S"), msg)
    try:
        with open(LOG, "a") as f:
            f.write(line + "\n")
    except Exception:
        pass
    print(line, flush=True)


def silence_s():
    try:
        return time.time() - os.path.getmtime(SIGHTINGS)
    except OSError:
        return None  # no file at all: the caller's problem


def deaf_s():
    """Seconds since the listener last DECODED a device
    (1.2.14). The sightings file also carries the
    listener's own event rows (scan_started, radio care),
    whose writes kept the file - and the old mtime signal
    - fresh through the morning of 2027-01-02 while the
    adapter wedge left the inventory EMPTY and the cabin
    without truth for 53 minutes: the watchdog reported
    "hearing" throughout. The inventory is the listener's
    decoded-device list, rewritten on its own cadence; an
    empty or stale inventory is deafness, whatever the
    event file says. Returns (deaf_seconds, devices)."""
    try:
        with open(INVENTORY) as f:
            inv = json.load(f)
        devices = len(inv.get("devices") or [])
        written = inv.get("written_epoch")
        if written is None:
            written = os.path.getmtime(INVENTORY)
        age = time.time() - written
        if devices > 0:
            return 0.0, devices
        return max(age, 0.0), devices
    except Exception:
        sil = silence_s()
        return (sil if sil is not None else 1e9), -1


def listener_active():
    try:
        out = subprocess.run(
            ["systemctl", "is-active", "homestead-listener"],
            capture_output=True, text=True, timeout=15)
        return out.stdout.strip() == "active"
    except Exception:
        return False


def restart_listener():
    try:
        r = subprocess.run(
            ["systemctl", "restart", "homestead-listener"],
            capture_output=True, text=True, timeout=60)
        return r.returncode == 0
    except Exception:
        return False


def restart_bluetooth_and_listener():
    """The second rung (1.2.14): on 2027-01-02 a listener
    restart alone did NOT cure the wedge - the adapter
    itself had wedged below both services (the brain's
    GATT polls failed too) - and a bluetooth restart plus
    a listener restart restored hearing within a minute.
    When a listener restart has already failed once, the
    next cure climbs a rung."""
    ok = True
    try:
        r = subprocess.run(
            ["systemctl", "restart", "bluetooth"],
            capture_output=True, text=True, timeout=60)
        ok = r.returncode == 0
    except Exception:
        ok = False
    return restart_listener() and ok


def memory_view():
    """(mem_available_pct, dbus_rss_mb) for the system
    bus daemon, Nones where unreadable. The night of
    2026-12-31 the daemon reached ~1.1 GB (over half
    the Pi's RAM, still growing) on queued signal
    traffic for dead GATT-session connections, and
    nobody's instruments watched memory at all - Chad
    saw it in the app before the house did. This view
    exists so that never repeats. Report-only: the
    cure for a swollen bus is a human-gated act, so
    the watchdog flags and never touches it."""
    avail_pct = None
    try:
        info = {}
        with open("/proc/meminfo") as f:
            for line in f:
                k, _, v = line.partition(":")
                info[k] = int(v.split()[0])
        if info.get("MemTotal") and "MemAvailable" in info:
            avail_pct = round(
                100.0 * info["MemAvailable"]
                / info["MemTotal"], 1)
    except Exception:
        pass
    dbus_mb = None
    try:
        for pid in os.listdir("/proc"):
            if not pid.isdigit():
                continue
            try:
                with open("/proc/%s/cmdline" % pid,
                          "rb") as f:
                    cmd = f.read().replace(b"\0", b" ")
                if b"dbus-daemon" not in cmd \
                        or b"--system" not in cmd:
                    continue
                with open("/proc/%s/status" % pid) as f:
                    for line in f:
                        if line.startswith("VmRSS:"):
                            dbus_mb = round(
                                int(line.split()[1]) / 1024)
                break
            except Exception:
                continue
    except Exception:
        pass
    return avail_pct, dbus_mb


def memory_pressure(avail_pct, dbus_mb):
    return (avail_pct is not None and avail_pct < 20.0) \
        or (dbus_mb is not None and dbus_mb > 400)


def write_status(state, sil, restarts, failed, mem=None):
    try:
        row = {
            "ts": time.strftime("%Y-%m-%dT%H:%M:%S"),
            "state": state, "silence_s": sil,
            "restarts": restarts, "failed_cures": failed,
        }
        if mem is not None:
            row["mem_available_pct"] = mem[0]
            row["dbus_rss_mb"] = mem[1]
            row["memory_pressure"] = memory_pressure(*mem)
        json.dump(row, open(STATUS, "w"), indent=1)
    except Exception:
        pass


def evaluate():
    """One decision, no action: (verdict, silence).
    Silence is now DECODED silence (see deaf_s): the
    seconds since the listener last held a device."""
    sil, _devices = deaf_s()
    if sil <= SILENCE_S:
        return "hearing", sil
    if not listener_active():
        return "listener_inactive", sil
    return "wedged", sil


def main():
    if "--once" in sys.argv:
        verdict, sil = evaluate()
        print("verdict:", verdict, "| silence_s:", sil)
        return
    log("watchdog started (silence threshold %ds, check %ds)"
        % (SILENCE_S, CHECK_S))
    restarts = 0
    failed = 0
    last_restart = 0.0
    backoff_until = 0.0
    mem_pressure = False
    while True:
        try:
            now = time.time()
            mem = memory_view()
            mp = memory_pressure(*mem)
            if mp and not mem_pressure:
                log("MEMORY PRESSURE: MemAvailable %s%%, "
                    "dbus-daemon RSS %s MB - flagging for "
                    "a human; the watchdog does not touch "
                    "the bus" % (mem[0], mem[1]))
            elif mem_pressure and not mp:
                log("memory pressure cleared "
                    "(MemAvailable %s%%, dbus %s MB)"
                    % (mem[0], mem[1]))
            mem_pressure = mp
            verdict, sil = evaluate()
            if verdict == "wedged" and now >= backoff_until:
                if now - last_restart >= COOLDOWN_S:
                    # A previous restart that never cured?
                    if last_restart and failed < MAX_FAILED:
                        failed += 1
                        log("previous restart did not restore "
                            "hearing (failed cure %d/%d)"
                            % (failed, MAX_FAILED))
                    if failed >= MAX_FAILED:
                        log("ESCALATE: %d restarts failed to "
                            "restore hearing - human-tier fault; "
                            "backing off %ds" % (failed, BACKOFF_S))
                        backoff_until = now + BACKOFF_S
                        failed = 0
                    else:
                        if failed >= 1:
                            log("SILENCE %.0fs; a listener "
                                "restart already failed - "
                                "restarting bluetooth and "
                                "the listener" % sil)
                            cured = \
                                restart_bluetooth_and_listener()
                        else:
                            log("SILENCE %.0fs with the "
                                "listener active - restarting "
                                "it" % sil)
                            cured = restart_listener()
                        if cured:
                            restarts += 1
                            last_restart = now
                        else:
                            log("restart command failed")
                write_status("wedged", sil, restarts, failed, mem)
            elif verdict == "hearing":
                if last_restart and failed:
                    failed = 0  # a cure landed after all
                write_status("hearing", sil, restarts, failed, mem)
            else:
                write_status(verdict, sil, restarts, failed, mem)
        except Exception as e:
            log("watchdog error: %r" % (e,))
        time.sleep(CHECK_S)


if __name__ == "__main__":
    main()
