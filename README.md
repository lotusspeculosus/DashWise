# DashWise

**Live engine data, trip logging and car health for Android and Android Auto — over a cheap
Bluetooth LE OBD2 adapter, and strictly read-only.**

DashWise turns an ELM327-compatible Bluetooth LE adapter into a configurable dashboard on your phone
and on the car screen. It was built on a 2020 Suzuki Swift Sport (K14C 1.4 turbo) with a Vgate
iCar Pro BLE, and works with most cars whose OBD2 port uses CAN 11-bit at 500 kbit/s (roughly every
petrol and diesel car from about 2008 on).

![Android Auto – "Cards" design](docs/images/A_cards_wide.png)

## Highlights

- **Live gauges** – round, bar or big-number tiles with sparklines, your own limits
  (green → orange → red), min/max peaks, metric or imperial. About 60 standard OBD values to pick from;
  values your car doesn't report are greyed out.
- **Car health at a glance** – battery at rest and while cranking, stored trouble codes (mode 03),
  long-term fuel trim trend over your last warm trips.
- **Automatic trips** – start and stop with the engine: distance, time, average speed, max
  coolant / oil / boost, warnings, warm-up guide and turbo cool-down timer.
- **Android Auto** – a full-screen dashboard drawn by the app in four designs, or the classic
  Android Auto card grid. Live preview in the phone's settings.
- **Engine oil temperature on Suzuki engines** – read from the engine's own data block
  (`21 00`), which standard OBD doesn't offer. See [docs/ENGINE_BLOCK.md](docs/ENGINE_BLOCK.md).
- **Logger** – CSV with one row per poll cycle (the raw engine data block included), share or delete.
- **Decode tool** – find out what unknown manufacturer values mean: record them next to standard
  values and get suggestions, which stay guesses until you confirm them.
- **Safe by design** – the app can only send read requests. Writing, clearing codes, actuator
  tests and resets are blocked in the code and covered by unit tests. See [docs/SAFETY.md](docs/SAFETY.md).

## Documentation

| | |
|---|---|
| [docs/FEATURES.md](docs/FEATURES.md) | Every screen and setting, explained |
| [docs/ANDROID_AUTO.md](docs/ANDROID_AUTO.md) | The car screen: designs, auto-open, connect button, sideloading |
| [docs/SAFETY.md](docs/SAFETY.md) | Exactly what may be sent to the car, and how that is enforced |
| [docs/ENGINE_BLOCK.md](docs/ENGINE_BLOCK.md) | The Suzuki engine data block (21 00): oil temperature and more |
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | How the code is organised |

## What you need

- An Android phone or tablet with **Android 8.0+** (Android Auto optional).
- An **ELM327-compatible Bluetooth LE (4.0)** OBD2 adapter. Tested with the Vgate iCar Pro BLE.
  Classic-Bluetooth adapters are not supported.
- A car with **CAN 11-bit 500 kbit/s** OBD2.

## Building

Requirements: Android Studio (or its bundled JDK), Android SDK platform 37.

```bash
./gradlew assembleDebug testDebugUnitTest
# APK: app/build/outputs/apk/debug/app-debug.apk
```

The build uses AGP 9, Kotlin 2.3 with Jetpack Compose, Room, and the Android for Cars App Library 1.7.

### Optional: cloud backup

The app can upload trips and logs to your **own** server (Sign in with Google, per-user storage,
download/delete your data). The server is **not part of this repository**. Without it the app works
fully offline; the cloud card simply stays inactive. To point a build at your server, put its address
in `local.properties` (never committed):

```properties
dashwise.serverUrl=https://example.com/api/api.php
```

### Installing a sideloaded build so Android Auto shows it

Android Auto hides apps that weren't installed from Google Play. For your own builds, either install
through adb with Play as installer of record:

```bash
adb install -r -i com.android.vending app/build/outputs/apk/debug/app-debug.apk
```

or use a tool such as UnknownAuto (via Shizuku), which does the same on the phone. Also enable
Android Auto's developer settings → *Unknown sources*. A normal `adb install` resets the installer
and Android Auto hides the app again. Details: [docs/ANDROID_AUTO.md](docs/ANDROID_AUTO.md).

## Tests

`app/src/test` (JUnit + Robolectric) covers the command whitelist, the ELM327 / ISO-TP parser,
formulas, the decode analyzer (incl. the engine data block), the PID catalog with real bitmaps,
privacy scrubbing of uploaded logs, the Android Auto screens, and renders every dashboard design
to PNG (`app/build/dash_previews`).

## Disclaimer

DashWise is an independent project, not affiliated with or endorsed by any car maker, Vgate or Google.
Values are for information only and no replacement for a workshop diagnosis. Keep your eyes on the road.
