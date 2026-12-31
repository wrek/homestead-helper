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


def write_status(state, sil, restarts, failed):
    try:
        json.dump({
            "ts": time.strftime("%Y-%m-%dT%H:%M:%S"),
            "state": state, "silence_s": sil,
            "restarts": restarts, "failed_cures": failed,
        }, open(STATUS, "w"), indent=1)
    except Exception:
        pass


def evaluate():
    """One decision, no action: (verdict, silence)."""
    sil = silence_s()
    if sil is None:
        return "no_sightings_file", None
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
    while True:
        try:
            now = time.time()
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
                        log("SILENCE %.0fs with the listener "
                            "active - restarting it" % sil)
                        if restart_listener():
                            restarts += 1
                            last_restart = now
                        else:
                            log("restart command failed")
                write_status("wedged", sil, restarts, failed)
            elif verdict == "hearing":
                if last_restart and failed:
                    failed = 0  # a cure landed after all
                write_status("hearing", sil, restarts, failed)
            else:
                write_status(verdict, sil, restarts, failed)
        except Exception as e:
            log("watchdog error: %r" % (e,))
        time.sleep(CHECK_S)


if __name__ == "__main__":
    main()
