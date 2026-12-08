# Changelog

All notable changes to DashWise. Newest first.

## Unreleased

### Fixed
- **Battery false alarms in the car check** (found on real drives):
  - "Battery voltage … while driving" came from the last seconds of a trip after the engine had
    stopped. Voltage now only counts while the engine runs.
  - "Charging voltage out of range (13.1 V)" came from the adapter, which reads about 0.7 V low under
    load. Charging is now judged on the ECU's own voltage (PID 42, 13.9–14.0 V on the same drive), and
    on the adapter only with wider limits when a car has no PID 42.
  - The first 30 s after **every** engine start are left out (the alternator isn't charging yet), not
    only after the trip started.
  - The resting voltage is read before the ignition comes on when the adapter is already awake. A
    value taken with the ignition on is labelled *ignition on* and judged with lower limits.

## 1.2.1 – 2026-12-08

### New
- **Send connection report.** When the engine won't answer, Settings → Connection has a button that
  opens Feedback with the error, the adapter and the app version filled in and the (scrubbed) debug
  log attached – you only add the car.
- **Fix it on this phone, step by step** (Settings → Android Auto → *Still not on the car screen?*):
  for people who have never heard of Shizuku or UnknownAuto. Four guided steps that tick themselves:
  install Shizuku (Play Store), start it (plain instructions), install UnknownAuto (DashWise downloads
  a fixed, SHA-256-checked release), then reinstall DashWise through UnknownAuto as if from Google
  Play. Settings and trips stay. Also reachable after setup is done.

### Changed
- **Slow engines behind some adapters.** If the car answers the direct request but the broadcast
  `0100` gets no answer, DashWise asks once more with the adapter's adaptive timing off (`ATAT0`) and the
  longest wait (`ATST FF`). If the engine answers, it keeps a wait just long enough for that car.
- Clearer message when the engine answers but refuses the standard OBD request – it no longer asks
  "Is the ignition on?" then. The error stays on screen (with the report button) while DashWise retries.

### Safety
- `ATAT0` added to the allowed adapter commands (adapter-only, nothing goes on the bus). Every other
  adaptive-timing mode stays blocked; covered by `CommandGuardTest`.

## 1.2 – 2026-12-07

### New
- **Compatibility report** (Settings → Connection → This car). Made automatically the first time
  DashWise connects to a car. It shows the adapter, protocol, which control units answered, and every
  live value as supported (green) or not (grey), with "N of M live values supported". *Share report*
  sends it as text plus JSON.
- **Brand detection.** The Swift features (Suzuki engine data block with oil temperature, warm-up rpm
  limit, turbo cool-down) are only offered on Suzuki engines, or when the make is unknown. On other
  cars they show "Not available for this car" and `21 00` is never sent.
- **Live tiles your car doesn't support** are greyed out with "Not supported by this car".
- **Help add your car** (Settings → Connection → This car). A read-only deep scan finds where your
  car keeps its own values (service 22 on the engine and gearbox control units). It looks in the common
  areas first, and *Scan everything* covers the full range.
  - It pauses by itself while the car moves or the battery is below 12 V, and resumes once parked.
  - It survives the app being closed and shows its progress in the notification.
  - An optional 15-minute **cold-start recording** reads the values it found next to coolant
    temperature, rpm and speed, which shows which number is which.
- **Brand profiles.** Once values for a make are named and published, DashWise downloads that profile
  and shows the extra values for every car of that make.
- **Optional anonymous sharing** of compatibility reports and deep scans, asked once. Uploads wait in
  a queue until the phone is online. Each deep scan gets a scan ID you can quote to have it deleted.
- **Set up Android Auto** card (Settings → Android Auto). Three steps for a build that isn't from the
  Play Store: install Android Auto, turn on *Unknown sources* in Android Auto's developer settings,
  and open DashWise on the car screen. *Do it now* runs or explains the next step. The last step ticks
  itself once the car has opened DashWise. A *Still not on the car screen?* help covers the rest.

### Changed
- **Android Auto is now a simple template app**: six large values in Android Auto's own grid, with
  Log and Codes buttons. The custom-drawn dashboard and the navigation category are gone.
  - The car screen is redrawn at most every 1.5 s, and only when a shown value changed.
  - Any error shows a message instead of crashing Android Auto.
- **Android Auto is behind a build flag** (`-PenableAndroidAuto=true`). Default builds contain no car
  service at all.
- If DashWise isn't open when Android Auto starts, the car screen shows "Tap to open DashWise".

### Privacy
- **The full VIN is no longer stored.** Cars are recognised by a salted hash. VINs saved by older
  versions are migrated on first start. VIN replies are masked in logs.
- Uploads only ever contain the maker code (VIN characters 1–3) and model year. They never contain
  the full VIN or your location.
- The deep scan drops VIN and serial-number replies (and anything that looks like a VIN) on the
  phone, before anything is stored or sent.

### Safety
- The command whitelist is unchanged: only services 01, 03, 09 and 22, plus `21 00` to the engine.
- The deep scan's requests go through the same guard. New unit tests prove that writes, routines,
  session changes, resets and security access are rejected.

## 1.1 – 2026-12-06

### New
- **App updates from your own server.**
  - Checks in the background and downloads in a way that can resume.
  - Checks the SHA-256, package name, build number and signing key, then installs through
    Android's own screen.
- **All 24 official EU languages**, following the phone's language (per-app language on Android 13+).
- **Several cars**, maintenance reminders, and an odometer read from the car.
- **Diagnosis**: trouble codes explained with a severity, and emission readiness.
- **Performance**: 0–100 km/h, 80–120 km/h and 1/4-mile timers, and a G-force meter. Fuel use and cost
  per trip.
- Classic Bluetooth adapters, community decodes (always marked as guesses), anonymous feedback.

### Fixed
- The upload queue no longer stops on an unreadable file or an odd server answer.
- A gauge range with min ≥ max, or "NaN", no longer breaks gauges or crashes on save. The same fix
  applies to the fuel price.
- Classic Bluetooth connect timeout now really fires.
- Update downloads keep going on a flaky connection.
- Notifications reopen the existing screen. Connection texts and settings titles are translated.

## 1.0 – 2026-12-06

- First version: live gauges, automatic trips, car health, logger, decode tool, Suzuki oil temperature
  from the engine data block, and Android Auto.
- Read-only by design. Only read requests can reach the car, enforced by a whitelist and unit tests.
