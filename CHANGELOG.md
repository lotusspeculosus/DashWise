# Changelog

All notable changes to DashWise. Newest first.

## 1.2.10 – 2026-12-20

### Changed
- DashWise is now published as a **release build** instead of a debug build. The download is about 30 %
  smaller (12.6 instead of 18 MB). It is signed with the same key, so it installs as a normal update and
  keeps your data.

### Privacy
- The app's private files, such as your sign-in, can no longer be read over USB debugging.
- Only Android Auto itself can connect to the car screens; before, any app could.

## 1.2.9 – 2026-12-20

### Fixed
- **Export drives** could save an empty zip when Android closed DashWise behind the save screen. The
  drives you chose are now kept.
- A finished log shows its duration right away.
- The debug log of a drive past midnight is exported completely.
- Switching off auto-upload also drops the files it still had waiting.

### Privacy
- The scanner no longer asks for the VIN or serial numbers, doesn't keep a reply with a VIN in it, and
  removes one that an earlier version saved. Such replies also stay out of the debug log.
- The server's address no longer shows in error messages or the debug log.
- Adapter and car names are removed from a debug log before it is uploaded or exported.

## 1.2.8 – 2026-12-20

### New
- **Export drives** (Logger → Export): the last drive, today, the last 7 days, this month, dates you
  pick, or everything; untick the drives you don't want. You get one zip with the logs and an Excel
  file with a summary row per drive, saved on the phone or shared. The debug log can be added.
- Saved logs are grouped by day and show the time, distance and duration of the drive.

### Changed
- **Rpm and speed update about twice as often** (about every 0.5 s instead of 1.1 s) while boost keeps
  its pace of about 5 times a second. Values that are only on the phone's own screen are read less
  often while the app is not open there.
- The debug log keeps about 4 hours of driving instead of 40 minutes: a command and its answer share
  one line, and up to 16 MB is kept.

### Fixed
- The warm-up time of a drive was missing when the app connected with the engine already running.

## 1.2.7 – 2026-12-18

### New
- Choose what **DashWise Dash** shows: any value on the left, big and right gauge and in the four
  places below. Settings → Android Auto → *DashWise Dash*. The peak and the scale follow the value on
  the big gauge. If you change nothing, it stays as it was.
- The same page has a live **preview of the dashboard**; tap a gauge or value in it to change it.

### Changed
- The preview of the tiles shows the buttons the car has now (Dashboard and More).

## 1.2.6 – 2026-12-18

### New
- **Full-screen dashboard on Android Auto**: a big boost gauge with peak mark, rpm and speed rings, a
  shift light strip and four values. Switch with **Dashboard** (on the tiles) and **Tiles** (on the
  dashboard).
- **Two modes, because of Google Maps.** With the **tiles** on screen Google Maps keeps navigating.
  The **dashboard** has to be a navigation app to be allowed to draw, so Android Auto pauses Google
  Maps' directions while it is open; open Maps again to get your route back. The app list in the car
  therefore shows two icons, **DashWise** and **DashWise Dash**.
- **Live gauges on the tiles**: a ring that fills with the value and the number in big type, coloured
  by status (blue cold, green fine, yellow or red for a warning).
- Choose how many tiles the car screen shows (4, 5, 6, 8 or 10) and how big they are (Normal, Bigger
  or Biggest).
- **Boost first** (Settings → Connection, on by default): boost is read between the other values. In
  the simulator that is about 5 times a second, against about 1.5 measured in a car before.

### Changed
- Android Auto: the tiles refresh up to every 0.25 s instead of 1.5 s.
- Android Auto: Log and Trouble codes moved to a **More** menu on the tiles screen.

## 1.2.5 – 2026-12-16

### New
- **Disconnect when parked.** After you switch the engine off, DashWise lets go of the adapter so it
  can sleep instead of draining the car battery, and the phone stops retrying:
  - after 2 minutes with the engine off (choose Off, 30 s, 2 min or 5 min in Settings → Connection),
  - 30 seconds after Android Auto closes with the engine off,
  - straight away when you walk out of range with the engine off.

  Nothing happens while Android Auto is on screen or while the ignition is on (the engine computer
  still answers). Starting Android Auto or opening DashWise connects again.

## 1.2.4 – 2026-12-16

### Changed
- Android Auto no longer shows a **"Tap to open DashWise"** notification on the car screen every time it
  starts. You can switch it back on in Settings → Android Auto → *Open DashWise when Android Auto
  starts*.
- **Saves battery when the adapter can't be reached.** DashWise used to retry every 15 seconds
  forever. It now slows down to once a minute and stops after 30 minutes; opening the app or starting
  Android Auto tries again, and the connection screen has a *Try again* button.
- Published builds no longer show the simulator test car or the service 21 test card.

### New
- **Clearer messages for difficult adapters:**
  - An adapter that answers "?" to every command is reported as such (not as "Is the ignition
    on?"), with tips: close other OBD apps, unplug the adapter for 10 seconds.
  - Carista adapters get a note that they often only work with the Carista app.
- Devices that are clearly not OBD adapters (GPS lap timers, watches, headphones, speakers) are hidden
  from the scan list behind a button and marked *not an OBD adapter* in the paired list.
- The debug log now shows the first raw bytes each adapter sends after connecting, to help with odd
  adapters.

## 1.2.3 – 2026-12-10

### New
- **Every OBD2 protocol.** When a car doesn't answer on 11-bit CAN, DashWise lets the adapter search
  all protocols: CAN 29-bit, K-line (ISO 9141-2, KWP2000) and J1850. The protocol it finds is
  remembered per adapter, so the next connect is quick. Cars on 11-bit CAN connect as before,
  without the search.
- The connection screens show which protocol is used (for example *ISO 9141-2 (K-line)*).

### Fixed
- A car whose engine answers but refuses standard OBD on every protocol no longer makes the app
  reset the adapter forever: it stops after 3 tries and asks for a connection report.
  *Re-initialize* starts again.
- The update check and the server settings no longer run when the app is started in the
  background (Bluetooth wake-up), where Android often has no network yet ("Unable to resolve host").

### Safety
- Command whitelist: protocol selection `ATSP0`–`ATSP9` and headers off `ATH0` added (adapter
  settings only, approved 2026-12-10). The car still only receives services 01, 03, 09, 22 and 21 00.

## 1.2.2 – 2026-12-08

### New
- **New car screen** (Android Auto). Pick **Tiles** or **List** in Settings → Android Auto:
  - Tiles: the name on top, the value below, and an icon coloured by status.
  - List: two sections (Engine, Electrical & codes), each value with *Normal* / *Attention* /
    *Warning* in colour, plus a Trouble codes row.
  - Tap a value for details: now, and the lowest and highest of this trip.
  - Warm-up mode inside the main screen: the temperature turns blue with *cold*, the RPM
    shows the limit (*max 3000*).
  - **Warnings on the car screen**: engine hot (coolant 110 °C, oil 135 °C), battery not charging,
    voltage too high. Each problem shows once and stays until you tap OK. Can be switched off.
  - Amber accent on the car screen.
  - **Car screen preview** in Settings → Android Auto: header with Log and Codes, the icons, colours
    and warm-up state, in the chosen layout, with live values when connected. Drawn from the same
    data as the car screen, so the two always match.

### Changed
- The car screen no longer draws the numbers as pictures. It uses Android Auto's own text, which
  follows Google's rules for car apps.
- Car-screen tiles use Android Auto's default size, so both rows fit on an 800 × 480 screen.
- The turbo cool-down text on the car screen is shorter, so it is no longer cut off.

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
