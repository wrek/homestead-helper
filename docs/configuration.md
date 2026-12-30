# One tree, configuration-driven — inventory and design

the owner's architecture ruling (2026-12-30, via the developer):
"we need to change our app so that it gets all of
these settings from the app it's installed on or
from a remote server that I can designate during
the installation process. So that we can update the
GitHub repository with the same source code that I
run and it gets my settings off of my phone or my
device."

Tickets 895 (house) and 902 (public Helper). This is
the first deliverable: every baked-in setting
inventoried, then the configuration layer's design,
then the staged migration. Nothing in the live
system changes until the stages below run in order.

## PART 1 — THE INVENTORY (house build v3.75, by grep)

### Class S — secrets (move to config; Keystore-wrapped on device)

| Setting | Where it lives today |
|---|---|
| Upload token | BuildConfig.UPLOAD_TOKEN, generated at build time from android/upload.properties; used in Uploader.kt (5 sites) |
| Victron home-bank key | SharedPreferences "key_hex", PLAIN (Store.kt) |
| Victron cabin-1 key | SharedPreferences "second_key_hex", PLAIN (Store.kt) |
| Heater PIN (0000) | HeaterProtocol.kt auth frame — a factory-default device credential; becomes config with 0000 as the shipped default |

### Class I — installation facts (move to config)

Server and seats (the reference deployment's, generalized):
- Upload URL — BuildConfig.UPLOAD_URL (Uploader, 5 sites)
- Config endpoint — DERIVED by string surgery on the
  upload URL ("the upload route" -> "the config route",
  Uploader.kt): an implicit setting, made explicit
- Feed (live.json) URL — hardcoded in HeaterBrain
  .feedAgeS and MainActivity.fetchHeaterState (2 sites)
- Dashboard URL — MainActivity (~L376), the WebView tab
- Update seat URL — Updater.kt SEAT const

Device addresses (house hardware, in code):
- Heater MAC 00:00:00:00:00:10 — BleService.HEATER_MAC
  (HeaterGatt dials it); advertised name of the heater unit
- Cabin truth sensor 00:00:00:00:00:30 (TP357S) —
  ~10 sites across MainActivity, TempProDecoder
  header, HeaterBrain truth plumbing
- Outdoor sensor 00:00:00:00:00:31 — same spread;
  HeaterBrain.OUTDOOR_MAC
- Victron home bank 00:00:00:00:00:20 — TWICE:
  BleService.MAC and Store.HOME_MAC (the same value
  in two homes; the config layer ends that)
- Victron second bank 00:00:00:00:00:21 — MainActivity
- Tracker watch address a user-chosen watch address —
  MainActivity.mysteryMac (a house-personal device;
  config "tracker_watch_address", empty by default)

Bank and policy defaults:
- ChargeMath bank shape: 24 V / 1200 Ah bank,
  TRUE_FULL 28.8 V, the resting SoC curve table
  (the owner's governing curve) — one household's bank,
  in code
- Policy fallback defaults: day target 71 / night
  68 (HeaterBrain consts + MainActivity fallbacks) —
  fallbacks only; the policy seat governs in force
- Sensor label defaults ("TP357S cabin", "IBC
  outdoor") — display strings keyed to the MACs

### Class L — product law (STAYS in code, named so nobody chases it)

The thermostat's rules are the product, not an
installation's facts: the 475 F ceiling, stale-truth
600 s, the 60 s manual TTL, lease tenures and the
step clamp, early-catch and feed-forward constants
and tables, the accounting/suspension law, decoder
payload layouts (whose data-driven home is Stage
3's decoding-scheme store — addresses are config,
schemes are that store's), BLE UUIDs and protocol
frames, the day/night hours (06:00/20:00 — carried
on the policy record itself, as the seat already
serves them).

### Class B — build-time profile (not runtime config)

applicationId (house com.homesteadhelper / public
com.homesteadhelper), the app label (Homestead
Monitor / Homestead Helper), the signing keystore
reference. Two profiles live in the repo carrying
ids and labels only; keystores never enter the
repo. (The house's durable release key is already
queued for the owner from the Everyman triage; the
profile work touches it and decides nothing.)

### The Pi side (sibling config, same document shape)

brain.py / listener.py bake: FEED_URL, TRUTH /
OUTDOOR / HEATER_ADDR, CHAD_PHONE_IP + MAC
(presence), UPLOAD_URL, TOKEN_PATH, the Victron
keys (/etc/homestead-pi/keys.json). The Pi's
"installation" designates a config FILE
(/etc/homestead-pi/config.json, root-only) in the
same schema; its token already arrives by file.

## PART 2 — THE CONFIG DESIGN

### The document (schema "hh-config/1", JSON)

  server:  { upload_url, upload_token (S),
             config_url, feed_url, dashboard_url,
             update_manifest_url }
  devices: { heater: { address, name, pin (S) },
             sensors: [ { address, label, role:
               indoor|outdoor|none, family } ],
             victron: [ { address, label,
               key_hex (S) } ],
             tracker_watch_address }
  bank:    { nominal_v, capacity_ah,
             charger_target_v,
             soc_curve: [[volts, pct], ...] }
  policy:  { day_target_f, night_target_f }
             (fallbacks; the seat governs)
  meta:    { schema, version, issued_ts }

Roles on sensors carry the Stage 3 sensor-role law
(at most one indoor, one outdoor) — config and the
device registry are the same fact at two moments:
the registry is where the installer assigns; the
config document is what the assignment is stored
as.

### Sources — designated at installation

First run (and Settings -> Configuration after)
asks one question: where do this install's settings
live?
  - ON THIS DEVICE: entered/imported on the device
    (form, file, or QR), stored app-private.
  - MY SERVER: a URL (and a token, if the server
    wants one) the installer designates; the app
    fetches the document from it.
Secrets (marked S) are envelope-encrypted on device
with an AndroidKeyStore AES key — framework JCA
only, no AndroidX in this build, the envelope is
plain KeyStore + Cipher + a wrapped prefs file. A
remote document may carry secrets only over HTTPS
to the designated server, and the setup screen
says so in plain words. The app CACHES the last
good document on device (secrets wrapped) and runs
from cache whenever the server is unreachable: the
heater brain never depends on the server being up
(the headless law). A fetched document older than
the cached version is refused; a failed fetch
changes nothing.

### Reading discipline

The brain and the collectors read the seated config
the way they read policy: a Config object loaded
from the cache, refreshed at setup, on demand, and
by a daily opportunistic re-fetch for remote
sources — never blocking a control cycle. A config
change needs no reinstall and no rebuild; the
update seat and the feed URL are config too, so
even the app's own lifelines move with the install.

### Designating the source

Each deployment designates its source at installation: the
reference deployment serves its document from its own server
and designates that server on both of its phones; the public
default remains on-device, and any deployment may choose
either.

### THE OFFLINE CONDITION (binding)
### THE OFFLINE CONDITION (the owner, binding, 2026-12-30)

His words: "this app has to function if there's no
internet. Only Wi-Fi connections and Bluetooth.
available but no internet. Although rare it does
happen." Recorded as a HARD ACCEPTANCE CONDITION
on this design and on the wider system:

With the internet down, the app functions FULLY on
local Wi-Fi and Bluetooth alone. The offline path
is explicit, in layers, never a silent assumption:

  1. CONTROL: the heater brain's law runs on the
     phone from Bluetooth and the local policy seat,
     as it has since v3.68's offline auto — no
     server is a decision dependency, with or
     without internet. Collection and manual control
     are Bluetooth-local by construction.
  2. CONFIGURATION: the working copy is the
     on-device Keystore-wrapped cache of the last
     good document. A config fetch is an
     opportunistic refresh, never a requirement;
     its failure changes nothing.
  3. THE LAN FALLBACK SEAT: "no internet" still
     leaves the house LAN alive, so the designation
     carries TWO sources, tried in order — the
     remote (the server) first, then a local seat: the
     Pi serves the last config document and the
     newest policy row it has seen on its LAN
     address (a small read-only seat), stamped with
     the fact's age. A phone that cannot reach New
     York takes the Pi's copy when it is newer than
     its own cache/seat — the standing sync rule
     (newer wins) — so a config or policy change
     made on one device can still reach the others
     through the Pi while the internet is down.
  4. THE FLOOR: with internet down AND the Pi down,
     each phone runs on its own local seats alone —
     the v3.68 law, unchanged. Nothing in the system
     may treat a missing feed as a reason to stop
     controlling; staleness is displayed, never
     obeyed as a stop.

What degrades offline, stated plainly: the hosted
dashboard and the update seat are internet
surfaces; uploads queue on the phone and drain
when a road returns (the standing queue law);
the feed's facts age in place with their ages
shown. Stage B's verification must include an
INTERNET-DOWN PROOF — the system run with the WAN
unreachable (LAN and Bluetooth alive) for a stated
window, the brain cycling on cache and local
seats, a config change landing through the Pi's
LAN seat, and clean resumption when the internet
returns — not merely a normal night.

## PART 3 — THE STAGED MIGRATION (the live system never breaks)

Stage A — the layer, behind today's values: a
  Config.kt in the house tree; every Class I/S
  reader re-pointed at it; when no config document
  exists it falls back to a baked table that is
  EXACTLY today's values. Behavior identical by
  construction; proven by the brain's own loop-state
  rows across the change (same decisions, same
  truths, same seats).
Stage B — seed the designated source: the NY config
  endpoint extended to the full document (IT touch,
  the victron-config pattern) OR the on-device
  import, per the owner's designation; the app fetches,
  wraps, caches. Verification: a full night of
  normal cycling on the config-driven build, seat
  rows continuous, decisions unchanged in kind.
Stage C — the baked values leave: the fallback
  table and the BuildConfig URL/token generation
  are deleted; upload.properties dies. The tree now
  contains no house values. The secrets sweep (the
  standing denylist + the MAC/key shape sweeps)
  runs over the whole tree as PROOF — expected zero
  by construction, and any hit is a build defect,
  not a cleanup item.
Stage D — one tree, two profiles: the public repo
  syncs from this tree with the public build
  profile (id, label); the house build is the same
  tree with the house profile. The setup wizard
  (designate the source) becomes the first-run face
  on both. From here, repo updates are a straight
  source sync — the scrub pass is retired, and
  everything current rides it: the safety batch,
  the Pi-witness ask gating, the master-brain
  designation, manual precedence.

Guardrail for every stage: no build reaches the owner's
phone until its stage's verification has passed on
the real system, and Stage C never starts before
Stage B's verified night.
