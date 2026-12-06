# Architecture

Single-module Android app (`app/`), package `com.dashwise`, Kotlin + Jetpack Compose.
`ObdApp` creates one `AppContainer` with all long-lived objects; a foreground service keeps the
process alive while connected.

```
Bluetooth LE  →  ELM327 link  →  OBD session  →  LiveEngine (polling)  →  UI / Android Auto / logger / trips
   ble/            elm/              elm/            obd/
                          every command passes safety/CommandGuard
```

## Packages

| Package | Responsibility |
|---|---|
| `ble/` | BLE scanning and the GATT link (`BleTransport`); friendly adapter names |
| `elm/` | ELM327 command queue (`ElmLink`), reply parsing incl. ISO-TP multi-frame (`ElmReply`), session/init and header handling (`ObdSession`) |
| `safety/` | `CommandGuard` – the whitelist (see [SAFETY.md](SAFETY.md)) |
| `obd/` | Signals and the ~60-entry PID catalog, units, the engine data block (`EngineBlock`), and `LiveEngine`: demand-driven polling (only what's on screen, on the car display or needed by trips), supported-PID detection, history and min/max |
| `drive/` | `DriveMonitor`: automatic trips, warm-up guide, turbo cool-down, car health checks, trip summaries |
| `log/` | `CsvLogger` (one row per poll cycle + raw engine block) |
| `scan/` | Mode 22 scanner, DID poller for the Decode tool, the one-off service-21 test (debug builds) |
| `decode/` | Recording format, `Analyzer` (correlates unknown bytes with standard values), formula language, DID database |
| `auto/` | Android Auto: car app service/session, `DashboardScreen` (draws on the car surface), `DashRenderer` (all designs, also used for previews and tests), classic template screens, auto-open |
| `cloud/` | Optional uploads to your own server (Google sign-in, upload queue) |
| `sim/` | Simulator: a pretend car for debug builds (also answers the engine data block) |
| `ui/` | Compose screens: car, live, logger, settings, decode, scanner, connection |
| `data/` | Room database (scan results, user-confirmed DIDs, known adapters) |

## Design notes

- **Demand-driven polling.** Fast values (rpm, speed, boost) every cycle, slow ones (temperatures,
  trims, battery) every 5th; the engine data block at most every 2 s. Values nobody needs aren't read.
- **One drawing engine for the car.** `DashRenderer` draws with plain `android.graphics`, so the same
  code renders the car screen, the preview in Settings and the PNGs in `DashPreviewTest`.
- **Guesses stay guesses.** Decode suggestions never become gauges without the user's confirmation;
  the DID database ships empty.
- **Privacy.** No GPS. Uploads are optional and opt-in; debug logs are scrubbed before upload.
