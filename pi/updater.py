#!/usr/bin/env python3
"""Git-based auto-update for the Pi's services
(the owner's direction, 2026-12-30: "using git
will simplify the pi updates as well").

The checkout tracks the project's GitHub
repository — the source of truth for the app,
these services, and the public alike — on its
main branch. The checkout's root is this file's
grandparent directory (the services live in the
repo's pi/ subtree). Each run:

  1. git fetch. A fetch failure is NOT an error:
     updates are not control-critical, and when
     the internet is down they simply wait for
     connectivity. The run logs "deferred" and
     exits; the control services never touch this
     path.
  2. If origin/main equals HEAD, the run stamps
     the VERSION file with the standing commit and
     reports "current".
  3. If origin/main is ahead: reset --hard to it,
     compile-check every module (a tree that does
     not compile is refused and rolled back),
     stamp VERSION with the new commit, restart
     the listener and brain, and health-check
     after 75 s (both services active and the
     listener's inventory fresh). Any failure
     rolls the whole update back to the previous
     commit and restarts on it.

The running version a service reports is the
commit it stands on: VERSION carries
"<version>+<short sha>", stamped here at
checkout time, and the brain's heartbeat build
string reads it. Runtime configuration never
comes from this tree — it is read from the
designated config document (piconfig.py).

Status lands in update-status.json + update.jsonl
under /var/log/homestead-pi, as before.
"""

import json
import os
import subprocess
import sys
import time
from datetime import datetime
from zoneinfo import ZoneInfo

TZ = ZoneInfo("America/New_York")
ROOT = os.path.dirname(os.path.dirname(
    os.path.abspath(__file__)))
PI_DIR = os.path.join(ROOT, "pi")
STATE_DIR = "/var/log/homestead-pi"
STATUS = os.path.join(STATE_DIR, "update-status.json")
LOG = os.path.join(STATE_DIR, "update.jsonl")
SERVICES = ["homestead-listener", "homestead-brain"]
MODULES = ["listener.py", "brain.py", "heater_gatt.py",
           "effectiveness.py", "piconfig.py", "updater.py"]


def now_iso():
    return datetime.now(TZ).isoformat(timespec="seconds")


def git(*args, timeout=180):
    return subprocess.run(
        ["git", "-C", ROOT, *args],
        capture_output=True, text=True,
        timeout=timeout)


def head_sha():
    r = git("rev-parse", "HEAD")
    return r.stdout.strip() if r.returncode == 0 else ""


def stamp_version(sha):
    try:
        with open(os.path.join(PI_DIR, "VERSION")) as f:
            base = f.read().strip().split("+")[0]
        with open(os.path.join(PI_DIR, "VERSION"), "w") as f:
            f.write(f"{base}+{sha[:7]}\n")
    except Exception:
        pass


def compile_tree():
    for m in MODULES:
        r = subprocess.run(
            [sys.executable, "-m", "py_compile",
             os.path.join(PI_DIR, m)],
            capture_output=True, text=True)
        if r.returncode != 0:
            return f"{m}: {r.stderr.strip()[:200]}"
    return None


def restart_services():
    for s in SERVICES:
        subprocess.run(["systemctl", "restart", s],
                       capture_output=True, timeout=60)


def healthy():
    for s in SERVICES:
        r = subprocess.run(["systemctl", "is-active", s],
                           capture_output=True, text=True)
        if r.stdout.strip() != "active":
            return False
    try:
        age = time.time() - os.path.getmtime(
            os.path.join(STATE_DIR, "inventory.json"))
        return age < 120
    except Exception:
        return False


def record(status, **kw):
    row = {"ts": now_iso(), "status": status, **kw}
    try:
        with open(LOG, "a") as f:
            f.write(json.dumps(row) + "\n")
        tmp = STATUS + ".tmp"
        with open(tmp, "w") as f:
            json.dump(row, f, indent=1)
        os.replace(tmp, STATUS)
    except Exception:
        pass
    print(json.dumps(row), flush=True)
    return row


def main():
    prev = head_sha()
    if not prev:
        return record("error", detail="no HEAD in checkout")
    r = git("fetch", "origin", timeout=120)
    if r.returncode != 0:
        # No connectivity (or the remote is down):
        # updates wait. Not an error, never a
        # control concern.
        return record(
            "deferred", at=prev,
            detail=(r.stderr.strip()[:160] or "fetch failed"))
    remote = git("rev-parse", "origin/main").stdout.strip()
    if remote == prev:
        stamp_version(prev)
        return record("current", at=prev)
    # Update available: move, verify, restart, prove.
    git("reset", "--hard", "origin/main")
    landed = head_sha()
    bad = compile_tree()
    if bad:
        git("reset", "--hard", prev)
        stamp_version(prev)
        restart_services()
        return record("rolled_back", **{"from": prev},
                      to=landed, detail=f"compile: {bad}")
    stamp_version(landed)
    restart_services()
    time.sleep(75)
    if healthy():
        return record("updated", **{"from": prev}, to=landed)
    git("reset", "--hard", prev)
    stamp_version(prev)
    restart_services()
    return record("rolled_back", **{"from": prev},
                  to=landed, detail="health check failed")


if __name__ == "__main__":
    main()
