# Android Auto

## Switched off by default

Android Auto is **not in a normal build**. The car service, its Bluetooth wake-up receiver and the
Android Auto metadata only get into the app when you build with the Gradle property
`enableAndroidAuto=true`:

```bash
./gradlew installDebug -PenableAndroidAuto=true
```

Without it (the default in `gradle.properties`), `src/noAndroidAuto/AndroidManifest.xml` also removes
the helper components the Car App Library adds by itself. Android Auto then never lists or starts
DashWise, and Settings has no Android Auto page. The phone/tablet app works the same either way.
`BuildConfig.ENABLE_ANDROID_AUTO` tells the code which build it is.

## What the car screen shows

DashWise is a plain **template app** in Android Auto's IOT category. It is *not* a navigation app:
it doesn't draw on the car's display surface and asks for no navigation permissions. (Earlier
builds did, and that crashed Android Auto on a real head unit.)

- **Six tiles with large values.** Default: RPM, speed, LTFT, coolant, oil temperature, boost.
  Change them in Settings → Android Auto on the phone. The number is drawn as the tile's picture,
  white when normal, yellow at a warning, red at an alarm, grey with *Not supported by this car*
  when the engine doesn't report that value.
- **Log** (or **Stop log**) starts or stops a CSV log, the same as on the Logger tab.
- **Codes** reads the stored trouble codes (mode 03, read-only).
- **Not connected / Connecting… / ECU not answering**: a clear message with a **Connect** or
  **Disconnect** button (it uses the last adapter picked on the phone).
- After hard driving the **turbo cool-down** countdown pops up by itself.

Android Auto lays out the grid itself; on an 800 × 480 screen all six tiles fit without scrolling.

### Staying under Android Auto's limits

- The screen asks Android Auto for an update **at most every 1.5 seconds**, and only when a shown
  value (or its colour) actually changed. Once a minute the log says how many updates were sent.
- Every template, button and background task is wrapped: if something fails, it is logged and the
  car shows a short message instead of crashing Android Auto.

### Debugging

Everything on the car side logs with the tag `DashWiseCar`:

```bash
adb logcat -s DashWiseCar CarApp CarAppService AndroidRuntime
```

Test with the Desktop Head Unit **2.1** (DHU 2.0 crashes current Android Auto versions):
Android Auto → developer settings → *Start head unit server*, then

```bash
adb forward tcp:5277 tcp:5277
desktop-head-unit.exe -c config/default.ini       # 800 × 480
desktop-head-unit.exe -c config/default_720p.ini  # 1280 × 720
```

## Opening DashWise when Android Auto starts

- If DashWise isn't on the car screen a few seconds after Android Auto starts, it adds
  **"Tap to open DashWise"** to the car's notifications. Android Auto only lets an app open after a
  tap on the car screen; there is no silent way.
- This needs DashWise running on the phone at that moment. With wireless Android Auto the phone's
  Bluetooth connection to the car wakes it.
- Switch: Settings → Android Auto → *Open DashWise when Android Auto starts*.

## Installing your own build so Android Auto lists it

**In the app:** Settings → Android Auto → *Set up Android Auto* – three steps with one **Do it now**
button for the next one: install Android Auto (opens the Play Store), turn on *Unknown sources* in
Android Auto's developer settings (opens Android Auto's settings and says what to tap), open DashWise
on the car screen (ticks itself once the car has opened it). Tested with the DHU: with *Unknown
sources* on, Android Auto lists DashWise even when it was installed from a browser download
(installer "none"), so the Google Play installer trick below is only a last resort – the card shows it
under *Still not on the car screen?*.


Android Auto only shows apps it trusts – normally apps from Google Play. For a sideloaded build:

```bash
adb install -r -i com.android.vending app/build/outputs/apk/debug/app-debug.apk
```

This records Google Play as the *installer of record*. Tools like UnknownAuto (through Shizuku) do the
same on the phone. Also turn on Android Auto's developer settings → *Unknown sources*.

Without a computer: Settings → Android Auto → *Set up Android Auto* → *Still not on the car screen?* →
**Fix it on this phone, step by step**. Four guided steps, each with one button; installed apps tick
themselves when you come back:

1. *Install Shizuku* – opens [Shizuku](https://shizuku.rikka.app/) in the Play Store.
2. *Start Shizuku* – opens it, with plain instructions (Wireless debugging, pairing code once, Wi-Fi).
3. *Install UnknownAuto* – DashWise downloads one fixed release of
   [UnknownAuto](https://github.com/GitMag/UnknownAuto) (v1.6, 66 KB) from GitHub, checks its SHA-256
   and only then opens Android's installer. A changed file is never installed. The request carries no
   user data. Android asks once to allow installs from DashWise.
4. *Reinstall DashWise* – DashWise hands its own installed APK to UnknownAuto, which reinstalls it with
   Google Play as the installer (settings and trips stay).
A plain `adb install` resets the installer and Android Auto hides the app again.

The same applies to an update installed from inside the app (Settings → About → App updates): Android
records its package installer as the installer. If DashWise disappears from the car screen after such
an update, install it once more with the `adb` command above, or keep *Unknown sources* on in Android
Auto's developer settings. The app shows this hint on the update card.

## Known limits

- Android Auto decides the tile size and the font of the names; only the big number is drawn by
  DashWise. Very long names are cut off with "…".
- If the phone app is killed or reinstalled while Android Auto stays connected, Android Auto simply
  opens a new session (tested in the DHU).
