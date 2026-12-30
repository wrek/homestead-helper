# Running your own server (optional)

The app is complete on the device alone: heater
control, sensing, history, and the thermostat law
all run on-device, and nothing is sent anywhere
until you designate a server. A server is an
optional extra — for syncing readings off the
phone, reading a live feed, serving the remote
configuration document, and hosting app updates.

You designate the source during setup: THIS
DEVICE, or YOUR SERVER. Either way the
designation is a configuration document (see
[configuration.md](configuration.md)); the app
reads its server routes from that document,
never from the source code.

## What a server provides

Four small HTTP surfaces, each a plain file or a
plain POST. A static host plus one tiny upload
endpoint is enough.

**1. Upload (POST).** The app posts JSON rows —
one object per reading or event, each carrying a
`kind` (`battery`, `temppro`, `heater`,
`heater-loop-state`, `heater-policy`,
`brain-heartbeat`, and friends) — to the
designated upload URL, with the header
`X-Upload-Token: <your token>`. Accept the rows
and append them to a store of your choosing;
the app clears its local queues only when the
post is accepted, so a server that is down
simply means the phone keeps its backlog.

**2. The live feed (GET `live.json`).** One JSON
document, refreshed by whatever collector you
run over the uploaded rows:

```json
{ "dash": {
    "battery":  { "volts": 0.0, "temp_f": 0.0 },
    "heater":   { "state": "off", "setpoint": 0 },
    "policy":   { "day_target_f": 71,
                  "night_target_f": 68,
                  "lease": { },
                  "master_holder": null },
    "brains":   { },
    "temppro":  { }
} }
```

The app reads the policy (targets, the control
lease, the master designation), the heater's
last reported state, and the brain board from
it. Every field is advisory to the phone: the
control law runs on the local policy seat, and
a feed that goes stale is shown with its age,
never obeyed as a stop.

**3. The configuration document (GET).** The
hh-config/1 document described in
[configuration.md](configuration.md) — the
installation's own facts (routes, device
addresses, sensor roles), with secrets carried
only over HTTPS to a designated reader and held
on-device in the encrypted cache.

**4. The update seat (GET `manifest.json`).**
For self-hosted app updates:

```json
{ "app": "Homestead Helper",
  "version_name": "1.2", "version_code": 3,
  "apk": "HomesteadHelper.apk",
  "sha256": "<sha-256 of the apk>",
  "size": 0 }
```

with the APK file beside it. The app checks the
manifest at most every few hours, downloads a
newer build, verifies it against the published
hash before the system installer ever opens,
and leaves the install itself in your hands.

## What is NOT in this repo

The reference deployment runs a hosted
dashboard page fed by its server. That dashboard
is a deployment's own extra, not part of the
public app: the app ships no dashboard, and no
build of it points at anyone else's. If you want
a web view of your own readings, your server's
feed (surface 2) is the data to build it from —
several builders render it from the same JSON
the app reads.
