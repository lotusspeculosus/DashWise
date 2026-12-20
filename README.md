# DashWise

**Live engine data, trip logging and car health for Android and Android Auto, over a cheap
Bluetooth OBD2 adapter. Strictly read-only.**

DashWise turns an ELM327-compatible Bluetooth adapter into a configurable dashboard on your phone and
on the car screen. It was built on a 2020 Suzuki Swift Sport (K14C 1.4 turbo) with a Vgate iCar Pro
BLE. It finds the car's OBD2 protocol by itself: CAN 11-bit or 29-bit (roughly every petrol and diesel
car from about 2008 on), and the older K-line (ISO 9141-2, KWP2000) and J1850 protocols. The app speaks the 24 official EU languages and follows the phone's
language.

## Get started

**[⬇ Download the latest APK](https://github.com/lotusspeculosus/DashWise/releases/latest)** (Android 8.0+)
 · **[📖 Manual](docs/MANUAL.md)** · **[🚗 Android Auto manual](docs/ANDROID_AUTO.md)**

1. **Install**: open the downloaded APK on your phone and allow the install when Android asks.
2. **Connect**: plug your OBD2 adapter into the car, switch the ignition on, and pick the adapter in
   DashWise under Settings → Connection.
3. **Car screen**: follow the Android Auto steps below.

Later versions arrive through the app itself (Settings → About). What changed in each version:
[CHANGELOG.md](CHANGELOG.md).

## Android Auto in three steps

DashWise isn't in the Play Store, so **Android Auto hides it until you turn on one switch**. You do this
once, on your phone. In DashWise, **Settings → Android Auto → Set up Android Auto** takes you through it:

1. **Install Android Auto**, if your phone doesn't have it yet.
2. **Turn on Unknown sources in the Android Auto app**: open Android Auto's settings, tap **Version** at the
   bottom about 10 times, then **⋮ → Developer settings → Unknown sources**.
3. **Disconnect the phone from the car and connect it again**, then open DashWise from the app list on the
   car screen.

<p>
  <img src="docs/screenshots/aa_setup_card.png" width="300" alt="The Set up Android Auto card in DashWise">
  <img src="docs/screenshots/aa_unknown_sources.png" width="300" alt="DashWise explains how to turn on Unknown sources">
</p>

You then see **two icons**:

- **DashWise** shows tiles or a list. Google Maps keeps giving directions.
- **DashWise Dash** is a full-screen dashboard. Android Auto pauses Google Maps' directions while it is open.

**Not on the car screen?** → [What to try, in order](docs/ANDROID_AUTO.md#dashwise-is-not-on-the-car-screen)

## Screenshots

Taken with the built-in simulator (a pretend car in test builds), so no real car data is shown.

**On the phone**: live gauges, the logger, and the Android Auto settings with a live preview.

<p>
  <img src="docs/screenshots/app_live.png" width="260" alt="Live gauges with warm-up and turbo cool-down cards">
  <img src="docs/screenshots/app_logger.png" width="260" alt="Logger recording a CSV log">
  <img src="docs/screenshots/app_aa_settings.png" width="260" alt="Android Auto settings: choose what the dashboard shows, with a live preview">
</p>

**On the car screen** (Android Auto): the tiles and the full-screen dashboard as the app's own preview draws
them, a one-time warning, and the details of one value.

<p>
  <img src="docs/screenshots/car_tiles.png" width="400" alt="Car screen: six live gauges with name and status">
  <img src="docs/screenshots/car_dashboard.png" width="400" alt="Car screen: full-screen dashboard with a big boost gauge">
</p>
<p>
  <img src="docs/screenshots/car_warning.png" width="400" alt="Car screen: coolant warning with OK and Show values">
  <img src="docs/screenshots/car_details.png" width="400" alt="Car screen: details with now and this trip's lowest and highest">
</p>

## Highlights

- **Live gauges**: round, bar or big-number tiles with sparklines, your own limits
  (green → orange → red), min/max peaks, metric or imperial. About 60 standard OBD values to pick from;
  values your car doesn't report are greyed out.
- **Car health at a glance**: battery at rest and while cranking, stored trouble codes explained in
  plain words with a severity, emission readiness, and the long-term fuel trim trend over your last warm trips.
- **Automatic trips**: they start and stop with the engine. Each trip records distance, time, average
  speed, fuel used and cost, max coolant / oil / boost and warnings. A warm-up guide and a turbo
  cool-down timer run alongside.
- **Several cars**: each car has its own trips, fuel type and price, and maintenance, and is recognised
  by its VIN when you connect.
- **Maintenance**: oil-change and service reminders by distance or time, with an odometer that can come
  from the car itself.
- **Performance**: 0–100 km/h, 80–120 km/h and 1/4-mile timers, plus a G-force meter.
- **Android Auto**: four to ten live gauges as tiles or a status list, with a
  More menu (Log, Trouble codes), a details screen per value, a warm-up hint and one-time warnings
  (engine hot, not charging), built so it can't crash Android Auto. A second icon, **DashWise Dash**,
  opens a full-screen dashboard with a big boost gauge. Google Maps keeps navigating next to the
  tiles; Android Auto pauses its directions while the dashboard is open. A three-step setup card in the app gets a
  sideloaded build onto the car screen.
- **Compatibility report**: made automatically on the first connection. It shows exactly which live
  values your car supports. Suzuki-only features switch themselves off on other makes.
- **Help add your car**: a read-only deep scan finds where your car keeps its own values, with an
  optional cold-start recording to tell them apart. Once a make's values are named, every car of that
  make gets them through a downloaded brand profile.
- **Engine oil temperature on Suzuki engines**, read from the engine's own data block
  (`21 00`), which standard OBD doesn't offer. See [docs/ENGINE_BLOCK.md](docs/ENGINE_BLOCK.md).
- **Logger**: CSV with one row per poll cycle (the raw engine data block included). Export the drives you pick
  as one zip with an Excel summary, or share and delete files one by one.
- **Decode tool**: find out what unknown manufacturer values mean. It records them next to standard
  values and suggests what they are. Suggestions stay guesses until you confirm them.
- **Updates from your own server** (optional): the app downloads new builds by itself and checks the
  checksum and signing key. Android's own install screen asks before anything is installed.
- **Safe by design**: the app can only send read requests. Writing, clearing codes, actuator
  tests and resets are blocked in the code and covered by unit tests. See [docs/SAFETY.md](docs/SAFETY.md).

## What you need

- An Android phone or tablet with **Android 8.0+**. Android Auto is optional.
- An **ELM327-compatible OBD2 adapter** with Bluetooth LE or classic Bluetooth (classic adapters are
  paired once in Android's Bluetooth settings). Tested with the Vgate iCar Pro BLE.
- A car with OBD2 (EOBD). Suzuki extras such as oil temperature need CAN 11-bit, which most cars from
  about 2008 on use.

## Documentation

| | |
|---|---|
| [docs/MANUAL.md](docs/MANUAL.md) | **Start here**: install, connect, first drive, export, problems |
| [docs/ANDROID_AUTO.md](docs/ANDROID_AUTO.md) | **The Android Auto manual**: set it up, use it, fix it |
| [docs/FEATURES.md](docs/FEATURES.md) | Every screen and setting, explained |
| [docs/SAFETY.md](docs/SAFETY.md) | Exactly what may be sent to the car, and how that is enforced |
| [docs/ENGINE_BLOCK.md](docs/ENGINE_BLOCK.md) | The Suzuki engine data block (21 00): oil temperature and more |
| [docs/ANDROID_AUTO_DEV.md](docs/ANDROID_AUTO_DEV.md) | For developers: how the car screen works, testing with the DHU |
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | How the code is organised |
| [CHANGELOG.md](CHANGELOG.md) | What changed in each version |

## Building

Requirements: Android Studio (or its bundled JDK) and the Android SDK, platform 37.

```bash
./gradlew assembleDebug testDebugUnitTest
# APK: app/build/outputs/apk/debug/app-debug.apk
```

The published APKs are release builds: `./gradlew -PenableAndroidAuto=true assembleRelease`
(`app/build/outputs/apk/release/app-release.apk`). Those can't be debugged, have no simulator or other
test tools, and only let Android Auto itself connect to the car screens. Both builds are signed with the
debug key of the computer that builds them, so your own build can't be installed over a published one
without uninstalling it first.

In your own builds Android Auto is off by default. Add `-PenableAndroidAuto=true` to build it in
([docs/ANDROID_AUTO_DEV.md](docs/ANDROID_AUTO_DEV.md)).

The build uses AGP 9, Kotlin 2.3 with Jetpack Compose, Room, and the Android for Cars App Library 1.7.
Every build gets a higher `versionCode` (minutes since 2026-01-01 UTC), so a newer build always counts
as an update.

### Optional: your own server

The app can work with your **own** server for these features:

- cloud backup of trips and logs (Sign in with Google, per-user storage, download or delete your data)
- anonymous feedback
- shared community decodes
- app updates
- anonymous compatibility reports and deep scans (only after the user agrees), and the brand profiles
  made from them

The server is **not part of this repository**. Without it the app works fully offline and these cards
stay inactive. To point a build at your server, put its address in `local.properties` (never
committed):

```properties
dashwise.serverUrl=https://example.com/api/api.php
```

For a one-off test build you can also pass it on the command line:
`./gradlew assembleDebug -Pdashwise.serverUrl=http://127.0.0.1:8099/api/api.php`. Debug builds allow
plain HTTP to 127.0.0.1 only; use `adb reverse tcp:8099 tcp:8099`.

## Tests

`app/src/test` (JUnit + Robolectric) covers:

- the command whitelist
- the ELM327 / ISO-TP parser and the decode formulas
- the decode analyzer, including the engine data block
- the PID catalog, checked against real bitmaps
- trouble-code texts and emission readiness
- fuel calculation and the performance timers
- the garage (VIN recognition) and community decodes
- update answers from the server
- privacy scrubbing of uploaded logs, and that the full VIN is never stored
- the compatibility report JSON
- the deep scan (which control units it asks, plan coverage, guard, VIN filtering, resume state)
- every translation file, and that every label shown on screen has a translation
- the Android Auto screens (template rules, the chosen values, the 0.25 s update limit, error handling)
- which apps may connect to the car screens in a published build.

## Disclaimer

DashWise is an independent project, not affiliated with or endorsed by any car maker, Vgate or Google.
Values are for information only and no replacement for a workshop diagnosis. Keep your eyes on the road.
