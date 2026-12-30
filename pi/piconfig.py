"""Runtime configuration for the Pi services.

The services' runtime configuration never comes
from this source tree (the owner's direction,
2026-12-30: updates ride git, configuration rides
the config layer). It is read from the document
designated at installation —
/etc/homestead-pi/config.json, in the hh-config/1
shape the phone app's config layer also reads —
seated outside the repo, root-only beside the
Victron keys. This module loads it once per
process; every accessor falls back to the
caller's standing constant when the document is
absent or silent, so a missing document changes
nothing (the config migration's Stage A
discipline: identical by construction). Secrets
ride the document or their own root-only files,
never the repo.
"""

import json

CONFIG_PATH = "/etc/homestead-pi/config.json"

_doc = None


def load():
    global _doc
    if _doc is None:
        try:
            with open(CONFIG_PATH) as f:
                _doc = json.load(f)
        except Exception:
            _doc = {}
    return _doc


def _dig(*path):
    cur = load()
    for key in path:
        if not isinstance(cur, dict):
            return None
        cur = cur.get(key)
    return cur


def feed_url(default):
    return _dig("server", "feed_url") or default


def upload_url(default):
    return _dig("server", "upload_url") or default


def token_path(default):
    return _dig("server", "upload_token_path") or default


def heater_addr(default):
    return _dig("devices", "heater", "address") or default


def sensor_addr(role, default):
    for s in _dig("devices", "sensors") or []:
        if isinstance(s, dict) and s.get("role") == role \
                and s.get("address"):
            return s["address"]
    return default


def victron_addr(label_word, default):
    for v in _dig("devices", "victron") or []:
        if isinstance(v, dict) and \
                label_word in (v.get("label") or "") \
                and v.get("address"):
            return v["address"]
    return default


def presence_phone(default_ip, default_mac):
    p = _dig("presence", "primary_phone") or {}
    return p.get("ip") or default_ip, p.get("mac") or default_mac
