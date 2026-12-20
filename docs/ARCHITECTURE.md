# Architecture

Single-module Android app (`app/`), package `com.dashwise`, Kotlin + Jetpack Compose.
`ObdApp` creates one `AppContainer` with all long-lived objects; a foreground service keeps the
process alive while connected.

```
Bluetooth      →  ELM327 link  →  OBD session  →  LiveEngine (polling)  →  UI / Android Auto / logger / trips
   ble/            elm/              elm/            obd/
                          every command passes safety/CommandGuard
```

## Packages

| Package | Responsibility |
|---|---|
| `ble/` | Adapter scanning and the link (`BleTransport`): Bluetooth LE (GATT) or classic Bluetooth (RFCOMM/SPP), reconnect with backoff; friendly adapter names |
| `elm/` | ELM327 command queue (`ElmLink`), reply parsing incl. ISO-TP multi-frame (`ElmReply`), session/init and header handling (`ObdSession`) |
| `safety/` | `CommandGuard` – the whitelist (see [SAFETY.md](SAFETY.md)) |
| `obd/` | Signals and the ~60-entry PID catalog, units, fuel types, trouble-code texts and readiness (`Diagnostics`), the engine data block (`EngineBlock`), and `LiveEngine`: demand-driven polling (only what's on screen, on the car display or needed by trips), supported-PID detection, history and min/max |
| `drive/` | `DriveMonitor`: automatic trips, warm-up guide, turbo cool-down, car health checks, trip summaries; performance timers and the G-force meter |
| `log/` | `CsvLogger` (one row per poll cycle + raw engine block), `DriveExport` + `DriveSheet` (zip with logs and an Excel summary) |
| `scan/` | Mode 22 scanner, DID poller for the Decode tool, the one-off service-21 test (debug builds) |
| `decode/` | Recording format, `Analyzer` (correlates unknown bytes with standard values), formula language, DID database |
| `auto/` | Android Auto (only with `-PenableAndroidAuto=true`): template car app in the IOT category, tiles or status list (`CarTiles` text, `CarScreenModel` items shared with the phone preview), details and warning screens (`CarAlerts`), throttled updates, codes and cool-down screens, auto-open. Logs with tag `DashWiseCar` |
| `cloud/` | Optional link to your own server: Google sign-in, upload queue, feedback, community decodes, update check/download |
| `update/` | App updates: `Updater` (check, resumable download, SHA-256 / package / build number / signing-key checks, install via Android's installer), `UpdateJobService` (JobScheduler, every 6 h) |
| `garage/` | Several cars (`GarageStore`, recognised by a salted VIN hash – the VIN is never stored), maintenance reminders, odometer |
| `compat/` | Compatibility reports (`CompatManager`, `CompatReport`): made on the first connection to a new car, kept in `files/compat`, uploaded only after consent |
| `deepscan/` | "Help add your car": `DeepScanPlan` (targets, DID ranges, VIN filter), `DeepScanManager` (resumable scan with auto-pause, cold-start recording, chunked upload), `ProfileStore` (published brand profiles merged into the DID database) |
| `contrib/` | `Outbox`: file-backed queue for contributions to the server (compatibility reports, deep scans), retry with backoff, `OutboxJobService` sends after the app was closed |
| `community/` | Shared decodes: car family from the VIN (no serial number), always shown as guesses |
| `i18n/` | `t("English text")` lookups in `assets/i18n/<lang>.tsv` (24 EU languages, placeholders checked when loading) |
| `sim/` | Simulator: a pretend car for debug builds (also answers the engine data block) |
| `ui/` | Compose screens: car, live, logger, settings, decode, scanner, connection |
| `data/` | Room database (scan results, user-confirmed DIDs, known adapters) |

## Design notes

- **Demand-driven polling.** Fast values (rpm, speed, boost) every cycle, slow ones (temperatures,
  trims, battery) every 5th; the engine data block at most every 2 s. Boost, rpm and speed are read in
  between (`PollPlan`). Values nobody needs aren't read.
- **The car screen can't crash Android Auto.** The tiles ask for at most four
  updates a second, the dashboard draws at most 30 frames a second, and every template, click and coroutine is wrapped and logged (`DashWiseCar`).
- **Guesses stay guesses.** Decode suggestions never become gauges without the user's confirmation;
  the DID database ships empty.
- **Privacy.** No GPS. Uploads are optional and opt-in; debug logs are scrubbed before upload. The VIN
  is only held in memory while connected: cars are recognised by a salted hash, reports keep the
  maker code and model year, and a reply that holds the VIN (`09 02` or a service 22 value) is never written to the traffic log.
- **Make-specific requests stay on that make.** `21 00` and the Swift features only run when the VIN
  says Suzuki (or there is no VIN).
- **Translations.** Texts are looked up by their English wording. A translation whose placeholders
  don't match the English text is ignored when the file is loaded, so a translation mistake can never
  crash a screen. Unknown languages fall back to English.
- **Updates never surprise.** The app only downloads; installing always goes through Android's own
  confirmation screen. A build signed with a different key is refused before it is offered.
