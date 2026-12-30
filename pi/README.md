# pi/ — the always-on stand-in services

Python services for a small always-on computer
(a Raspberry Pi in the reference deployment):

- `listener.py` — a BLE listener that hears and
  decodes the same advertisements the phone app
  does (Victron battery senses, ThermoPro
  sensors, the heater), keeping a rolling
  inventory and an event log.
- `brain.py` — the thermostat brain: the phone
  app's law, mirrored. It judges every minute,
  claims the control lease when it is the
  designated master (see
  ../docs/master-designation.md), and actuates
  the heater over BLE GATT (`heater_gatt.py`).
- `effectiveness.py` — fits the heater's measured
  effect on the cabin from the recorded history
  and advises the brain's stepping.
- `piconfig.py` — the configuration layer: the
  services read their runtime configuration from
  the hh-config/1 document designated at
  installation, never from this source (see
  ../docs/configuration.md).
- `updater.py` — the git auto-update: this repo
  is the source of truth; the deployment's
  checkout tracks it, and the updater fetches,
  compile-checks, restarts, health-checks, and
  rolls back on failure. When the internet is
  down an update simply waits — updates are not
  control-critical.

State lives outside the checkout (logs and the
effectiveness table under the deployment's state
directory); the Victron keys and the config
document live root-only beside each other,
outside the repo entirely.
