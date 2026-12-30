# Homestead Helper

An Android app for watching and minding an off-grid
homestead's power and heat from the phone in your pocket:

- **Battery sense.** It listens for Victron Energy
  Bluetooth advertisements (Smart Battery Sense and
  kin), decrypts them on the phone with the device's own
  advertisement key, and tracks bank voltage, temperature,
  and a voltage-only state-of-charge estimate.
- **Temperature sensors.** It decodes ThermoPro TP35x
  Bluetooth thermometer advertisements (temperature and
  humidity) from raw advertisement bytes.
- **Heater control.** It speaks the BLE protocol of
  Hcalory-style diesel air heaters (levels 1–10, power,
  status) and can run the heater as a thermostat: a
  daytime and a nighttime target temperature, a band of
  ±2 °F around the target in force, an early catch that
  starts the heater ahead of a falling temperature, and a
  hard case-temperature ceiling that cuts the heater at
  475 °F.
- **A dashboard and history**, fed by the readings the
  phone collects, with optional sync to a server you run
  yourself.

The app is native Kotlin on framework APIs only (no
Compose, no AndroidX), built with a manual
aapt2/kotlinc/d8 pipeline — see `build-apk.sh`.

## Screenshots

The battery bank at a glance, with its resting
state-of-charge band:

![Battery](docs/screenshots/battery.png)

Seven days of voltage and cabin temperature,
gaps shown as gaps:

![Battery history](docs/screenshots/battery-history.png)

The heater: state, cabin truth against the band,
and the master control list:

![Heater](docs/screenshots/heater.png)

## What's new in 1.2

- **The core stands alone.** The hosted
  dashboard is a deployment extra, not part of
  this app: the core ships complete without it,
  and a build that has one layers it in as a
  module. Nothing in this tree carries a
  dashboard.
- **Your own server, documented.**
  `docs/your-server.md` describes the four
  surfaces a server you designate can provide
  (upload, live feed, configuration document,
  update seat), with the shapes the app speaks.
- **A SERVER (OPTIONAL) section in Settings**
  says the same thing in the product: the app
  runs fully on the device, and nothing is sent
  anywhere until you designate a server.

## What's new in 1.1

- **Master-brain designation.** When more than one
  device can run the thermostat (two phones, a desktop
  logger, a small always-on computer), exactly one is
  the designated master at a time, chosen in the app
  from a radio list that shows each candidate's real
  eligibility. Manual adjustments from any authorized
  device always take precedence over the automatic
  brain, whoever is master. The design is written up in
  [docs/master-designation.md](docs/master-designation.md).
- **A configuration layer.** Every installation fact —
  server addresses, device addresses, sensor labels,
  bank shape, secrets — now reads through one layer
  (`Config.kt`), with an `hh-config/1` JSON document
  that can be seated from a source you designate at
  installation (on-device, or a server you run).
  Secrets sit encrypted at rest on the device. The app
  must work with no internet at all — local Wi-Fi and
  Bluetooth only — and the design holds it to that:
  [docs/configuration.md](docs/configuration.md).
- **Safety hardening.** A queued manual heater command
  dies after one minute instead of executing stale;
  manual commands pass the same safety gates as
  automatic ones (case ceiling, fault state, stale
  truth) before any frame is sent; sensor decoders
  reject implausible readings (temperature outside
  −40…+85 °C, humidity over 100%) at the decoder; and
  the upload queue drops exactly the rows the server
  accepted, never the whole file.
- **Status dots.** Every tracked device — the
  temperature sensors, both battery banks, the heater,
  the tracker, and the master-board candidates —
  carries a green/red dot showing whether it has been
  seen or reached inside its freshness window.
- **Session reliability.** A failed heater session is
  retried inside the same judging cycle before it is
  reported, the "could not reach the heater" ask no
  longer repeats on one persisting episode, and the
  app's diagnostics now count its heater sessions
  (successes, failures, the last error).

## Hardware it talks to

- Victron Energy Bluetooth battery sensors (encrypted
  advertisements; you supply each device's key).
- ThermoPro TP357S and family temperature/humidity
  sensors (unencrypted advertisements).
- Hcalory MVP2-style diesel heaters over BLE GATT
  (service 0xBD39).

## Configure your own instance

This source ships with **placeholder configuration** —
no real addresses, endpoints, or keys:

- **Device addresses.** The Bluetooth MAC addresses in
  the source are example values (`00:00:00:00:00:10` and
  neighbours). Set them to your own devices' addresses —
  the heater, your battery sensors, and your indoor and
  outdoor temperature sensors — in the fallback table in
  `Config.kt` (search the source for `00:00:00:00:00:`),
  or seat a whole configuration document instead (see
  [docs/configuration.md](docs/configuration.md)). A
  device-picker with automatic decoder detection is the
  project's next feature; until it lands, addresses are
  configuration.
- **Your server (optional).** The core app — Bluetooth
  monitoring, on-phone history, and the heater brain —
  runs entirely on the phone and needs no server of any
  kind. Readings can also sync to a server you operate:
  copy your endpoint and token into
  `android/upload.properties` (`upload.url`,
  `upload.token`); the build bakes them into the app.
  The server convention is four sibling routes —
  `/upload`, `/config`, `/sightings`, `/ble-sightings` —
  under one base you choose. With the shipped
  `example.com` values, sync simply fails quietly and
  the app works locally. The full setup guide is
  [docs/your-server.md](docs/your-server.md). Two
  extras lean on a server today, and are absent
  without one: the long history behind the
  drill-down graphs (the phone keeps its recent
  past itself), and the away-ask, which needs a
  server to carry the question home. Making the
  first fully on-phone is on the roadmap. One
  thing is deliberately not in this app at all: a
  hosted web dashboard. The reference deployment
  runs one on its own server as its own extra;
  if you want a web view of your readings, the
  feed your server serves is the data to build
  it from.
- **Self-update (optional).** The in-app updater reads a
  manifest from the update URL in `Config.kt`; point it
  at your own hosting, or ignore it and sideload builds.
- **Bank shape.** The battery defaults (24 V LiFePO4,
  1200 Ah, charger targets) live in `ChargeMath.kt`;
  adjust them to your bank.

## Build

You need a JDK 17, an Android SDK (build-tools 34.0.0,
platform android-35), and Kotlin's command-line compiler.
Then:

```
./build-apk.sh
```

It produces `HomesteadHelper.apk`, debug-signed with a
keystore it generates on first run. Sideload it, grant
Nearby devices and Notifications, set the app's battery
usage to Unrestricted (automatic heater control must be
able to wake with the phone asleep), and add your
devices' keys and addresses as above.

## A note on the thermostat

The heater law is deliberately conservative: it starts
at the band floor, steps one level at a time no more
often than every five minutes, never raises the level
at or above the band top, adopts changes you make
yourself instead of fighting them, and cuts the heater
outright if the case temperature reaches the ceiling.
Presence matters: automatic starts happen only while a
known phone is home.

## License

Copyright (C) 2026 Chad Kovac.

Homestead Helper is free software, licensed under the
GNU General Public License v3.0 — see the `LICENSE`
file for the full text.
