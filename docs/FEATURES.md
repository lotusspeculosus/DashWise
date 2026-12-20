# Features

DashWise has four tabs: **Car · Live · Logger · Settings**. Everything that connects to the car only
*reads* (see [SAFETY.md](SAFETY.md)).

The app is translated into the 24 official EU languages and follows the phone's language (Android 13+
also lets you pick a language for DashWise alone in the system settings). Abbreviations such as RPM or
STFT stay as they are.

## Car (home screen)

- **Connection** – status and one button that fits the situation: *Allow Bluetooth*, *Connect to
  <your adapter>*, *Find your adapter*, *Stop*, or *Open Live* + *Disconnect*. The app reconnects to the
  last adapter by itself.
- **Car health**
  - *Battery*: live voltage (the ECU's own reading, PID 42, when the car has it), or the rest and
    cranking voltage of the last drive that measured it. The resting value is read before the ignition
    comes on when the adapter is already awake; otherwise it is shown as *ignition on* (fuel pump and
    ECU running make it read lower). "Weak – have it tested" when rest < 12.2 V (ignition on: < 11.8 V)
    or cranking < 9.6 V. No verdict without a measurement.
  - *Charging*: judged only while the engine runs, not in the first 30 s after each start, on the ECU
    voltage (13.2–15.0 V). Cars without PID 42 use the adapter's reading with wider limits
    (12.5–15.0 V), because it reads about 0.7 V low under load.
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
- Saved logs are grouped by day, with the time, distance and duration of the drive. Share or delete them.
- **Export** makes one zip of the drives you pick (last drive, today, last 7 days, this month, dates, or
  everything): the logs, an Excel file with a summary row per drive, and the scrubbed debug log if ticked.

## Settings

| Page | What it does |
|---|---|
| Connection | Bluetooth permission, scan for Bluetooth LE adapters, paired classic-Bluetooth adapters, known adapters, auto-connect, connection details. Debug builds add a **simulator** (a pretend car with moving values). **This car → Compatibility report** (see below). When the engine won't answer, the status card says whether it answered at all and has **Send connection report** (opens Feedback with the error, adapter and version filled in and the scrubbed debug log ticked) |
| Cloud backup | Optional uploads to your own server: Sign in with Google, last-drive upload status, auto-upload, Wi-Fi only, download or delete all your data |
| Driving | Automatic trips, turbo cool-down timer, warm-up guide, lock settings while driving |
| Android Auto | Only in builds with Android Auto. The values on the car screen, tiles or list, what **DashWise Dash** shows, warnings on the car screen, a preview, open DashWise when Android Auto starts ([ANDROID_AUTO.md](ANDROID_AUTO.md)) |
| Display | Night mode (auto / day / night), dim at night, metric or imperial for every gauge in one tap |
| Cars | Several cars, each with its own trips, fuel type, fuel price and maintenance. Recognised when you connect ("new car" / "recognised your other car") by a salted hash of the VIN – the VIN itself is never stored, only the maker code (VIN 1–3) and model year |
| Maintenance | Oil-change and service reminders by distance and/or months, service history, odometer (from the car via PID A6 when it has one, otherwise entered once and counted up by trips) |
| Your car | Which standard values your engine reports, mode 22 / data block status |
| Diagnosis | Stored trouble codes explained in plain words with a severity (generic SAE codes), emission readiness monitors. Freeze frames are prepared but stay off until mode 02 is on the whitelist ([SAFETY.md](SAFETY.md)) |
| Performance | 0–100 km/h, 80–120 km/h and 1/4-mile timers (only speed and rpm are read while the page is open, for accurate times) and a G-force meter |
| Privacy | What stays on the phone and what is uploaded (the app never uses GPS) |
| Advanced | **Scanner** (mode 22 DID sweep), **Decode**, adapter traffic log, debug log |
| Feedback & ideas | Send an idea, a problem or a question to the developer – anonymously (message, type, app/Android version; an e-mail only if you want a reply; a scrubbed debug log only if ticked). Needs a build with a server set up |
| About | Version, **app updates**, what you need, safety, legal |

## Compatibility report (Settings → Connection → This car)

Made automatically the first time DashWise connects to a car it hasn't seen (also: **Run again**).
It asks the adapter and the car with read-only requests only: `ATI`, `ATDPN`, the broadcast `01 00`
(every control unit that answers, by its ID), the supported-PID bitmaps `01 00 … 01 C0`, and the VIN
(`09 02`) – of which only the maker code (VIN 1–3) and the model year are kept.

- Every standard live value in green (supported) or grey, with a summary such as *"29 of 62 live values supported"*.
- Live tiles for values the car doesn't report are greyed out with *"Not supported by this car"*.
- **Swift features** (Suzuki engine data block / oil temperature, warm-up rpm limit, turbo cool-down)
  only run when the make is Suzuki (or unknown because the car gives no VIN); otherwise they show
  *"Not available for this car"* and the Suzuki-only request `21 00` is never sent.
- **Share report**: readable text plus the JSON file.
- **Share with the developer**: asked once after the first report. When allowed, the report is uploaded
  anonymously (report, app and Android version, adapter name, a random tester id, an optional
  nickname) through a queue that retries until the server has it – also after the app was closed.
  Never the full VIN, never a location. The simulator's reports are never uploaded.

## Help add your car (Settings → Connection → This car)

A read-only **deep scan** that finds where a car keeps its own (manufacturer) values, so they can be
named once and added for everyone with the same make. Offered once for a new car whose make has no
DashWise profile yet; the answer is remembered for that car.

- Only service `22` (read data by identifier), only to the control units that answered `01 00` on
  CAN `7E0`–`7E7` – engine (`7E0`) and gearbox (`7E1`) first. Airbag, ABS and body units are never
  asked. The VIN and serial-number DIDs (`F190`, `F18C`, `F1A0`–`F1A2`) are skipped, and any reply
  that contains the VIN or looks like one is dropped on the phone.
- **Phase A**: the common DID areas (about 5,000 per control unit, a few minutes). **Phase B**
  (optional): everything else in `0000`–`FFFF` (about an hour).
- Progress, values found and time left; **Pause / Continue**. It keeps running with the screen off
  (the connection notification shows the progress), survives the app being closed, and **pauses by
  itself** when the car moves or the battery drops below 12 V – park and keep the engine idling.
  Finding which values exist gains nothing from driving and would slow down the live values.
- **Cold-start recording** (optional, 15 minutes, driving allowed): the values found next to coolant,
  rpm, speed and the other standard values – that is what shows which number is which.
- Uploaded in parts through the same retrying queue, then *"Uploaded, thank you!"* with the **scan
  ID** (send it via Feedback to have the scan deleted). The simulator never uploads.
- Published profiles: when the developer has labelled a make's values, the app downloads that
  make's profile on start and uses it like the built-in DID database.

## App updates (Settings → About)

Only in builds with your own server. The app asks the server every few hours (and at start-up) whether
there is a newer build. It then downloads it, on Wi-Fi only unless you change that. A broken download
continues where it stopped. Before offering the build, the app checks its size, SHA-256, package name,
build number and signing key. When it's ready, a notification says "Tap to install", and Android shows
its own install screen. Nothing is installed without your OK. The first time, Android asks you to allow
DashWise to install apps.

"Check now" checks straight away and downloads on any network. A build installed this way no longer
carries the Play installer tag, so Android Auto may hide DashWise afterwards: install once over USB
with `adb install -i com.android.vending`, or turn on *Unknown sources* in Android Auto
([ANDROID_AUTO.md](ANDROID_AUTO.md)).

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

**Community decodes** (optional, builds with a server): if you opt in, the decodes you confirmed are
shared with drivers of the same kind of car. A "family" is a hash of VIN positions 1–8 and 10; the
serial number is never used. Decodes from others always show as guesses with the number of cars that
shared them, and become gauges only when you take one over yourself.

## Scanner (Settings → Advanced)

Sweeps a DID range with mode 22 on one control unit (7E0–7E7), resumable, saves every positive reply.
The VIN and serial-number DIDs are never asked, and a reply with a VIN in it is not saved.
Many engines refuse mode 22 in their default session (Suzuki engines too); the scanner then stops after
a run of "service not supported" answers.

## Debug log

Adapter commands and replies, connection and ECU state changes, supported PIDs, logger/recorder/scanner
events and crashes are written to `Android/data/com.dashwise/files/debug/debug_log.txt` (up to 16 MB
in four files, about 4 hours of driving). Share it from Settings → Advanced. Before a debug log is uploaded
or exported, Bluetooth addresses, device and car names, the phone model, a labelled VIN, e-mail addresses and
the server's address are removed.
