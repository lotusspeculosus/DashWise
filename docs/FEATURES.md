# Features

DashWise has four tabs: **Car · Live · Logger · Settings**. Everything that connects to the car only
*reads* (see [SAFETY.md](SAFETY.md)).

## Car (home screen)

- **Connection** – status and one button that fits the situation: *Allow Bluetooth*, *Connect to
  <your adapter>*, *Find your adapter*, *Stop*, or *Open Live* + *Disconnect*. The app reconnects to the
  last adapter by itself.
- **Car health**
  - *Battery*: live voltage, or the rest and cranking voltage of the last drive that measured it.
    "Weak – have it tested" when rest < 12.2 V or cranking < 9.6 V. No verdict without a measurement.
  - *Trouble codes*: stored codes (mode 03), read at every engine start or on demand.
  - *Long-term fuel trim*: average over the last warm trips, with "slightly high" / "high" hints.
- **Last drive** – distance, time, average speed, max coolant, max oil, max boost and warnings. Tap for
  the full summary.
- **Shortcuts** – cloud backup status and "what your car supports".

## Live

- Gauge tiles in three styles: **round** (arc), **bar** and **number** (with a sparkline).
- Tap a tile to change it:
  - *Value* – searchable picker with ~60 standard OBD values plus your confirmed decoded values.
    Values your engine doesn't report are greyed out and hidden behind a toggle.
  - *Settings* – units (metric/imperial per gauge), decimals (Auto, 0, 1, 2), your own range, and your
    own warning/alarm limits above and below (orange/red). Peaks (min/max) on or off.
- **Edit layout** – add, remove, move, resize, change style; save named layouts.
- **Read DTCs** – stored trouble codes on demand.
- Banners: warm-up guide (keep revs low while cold, "full power available" when warm) and the turbo
  cool-down timer after hard driving.
- Editing is locked while driving (can be switched off).

## Logger

- Pick the values to record; one CSV row per poll cycle (`.` as decimal sign in every language).
- The last column, `engine_block_2100`, holds the raw Suzuki engine data block (hex) whenever a new one
  arrived (about every 2 s) – for finding more values later ([ENGINE_BLOCK.md](ENGINE_BLOCK.md)).
- Trips are recorded automatically (start/stop with the engine) and listed with their summary.
- Share or delete files.

## Settings

| Page | What it does |
|---|---|
| Connection | Bluetooth permission, scan for adapters, known adapters, auto-connect, connection details. Debug builds add a **simulator** (a pretend car with moving values) |
| Cloud backup | Optional uploads to your own server: Sign in with Google, last-drive upload status, auto-upload, Wi-Fi only, download or delete all your data |
| Driving | Automatic trips, turbo cool-down timer, warm-up guide, lock settings while driving |
| Android Auto | Full screen or classic grid, the four designs, which values go where, live preview, open DashWise when Android Auto starts ([ANDROID_AUTO.md](ANDROID_AUTO.md)) |
| Display | Night mode (auto / day / night), dim at night, metric or imperial for every gauge in one tap |
| Your car | Which standard values your engine reports, mode 22 / data block status |
| Privacy | What stays on the phone and what is uploaded (the app never uses GPS) |
| Advanced | **Scanner** (mode 22 DID sweep), **Decode**, adapter traffic log, debug log |
| About | Version, what you need, safety, legal |

## Decode tool (Settings → Advanced)

For values that the standard OBD list doesn't have.

1. **Pick what to decode** – DIDs found by the mode 22 scanner, or on Suzuki engines the
   **engine data block 21 00** (it appears in the list by itself).
2. **Live bytes** – raw bytes with min/max and a glow when they change. For the engine block only the
   bytes that change are shown, numbered (byte 8 = oil temperature …).
3. **Record** – the raw bytes are recorded next to coolant, intake air, rpm, speed, MAP, throttle,
   battery and fuel trims. Best: a cold start, warm-up, then some driving.
4. **Suggestions** – per DID (or per changing byte of the engine block) the analyzer suggests what it is
   (temperature, rpm, pressure, switch, …) with a formula and a confidence. These are **guesses** until you
   confirm them.
5. **Confirm** – a confirmed value becomes a normal gauge on Live, in the logger and on Android Auto.

The bundled DID database (`app/src/main/assets/did_database.json`) ships **empty** on purpose:
only values you confirm yourself end up as gauges.

## Scanner (Settings → Advanced)

Sweeps a DID range with mode 22 on one control unit (7E0–7E7), resumable, saves every positive reply.
Many engines refuse mode 22 in their default session (Suzuki engines too); the scanner then stops after
a run of "service not supported" answers.

## Debug log

Adapter commands and replies, connection and ECU state changes, supported PIDs, logger/recorder/scanner
events and crashes are written to `Android/data/com.dashwise/files/debug/debug_log.txt` (rolls over at
2 MB). Share it from Settings → Advanced. Before a debug log is uploaded, Bluetooth addresses, names of
nearby devices, the phone model and a labelled VIN are removed.
