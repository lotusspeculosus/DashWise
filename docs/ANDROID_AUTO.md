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

DashWise shows live engine data on the car screen in two ways, switchable on the phone in
**Settings → Android Auto** (the car screen changes straight away):

1. **Full-screen dashboard** – drawn by DashWise itself on the car's display surface, in four designs.
2. **Classic grid** – six cards in Android Auto's own template layout.

The settings page shows a **preview**: with the car connected it uses your live values (the same
drawing code as the car), otherwise clearly labelled example values. Switch the preview between a
*Standard* (2:1) and a *Wide* (≈ 2.6:1) screen.

## Full-screen designs

| Cards | Cockpit |
|---|---|
| ![Cards](images/A_cards_wide.png) | ![Cockpit](images/B_cockpit_wide.png) |
| **Big numbers** | **Sport** |
| ![Big numbers](images/C_bignumbers_wide.png) | ![Sport](images/D_sport_wide.png) |

- **Cards** – eight cards (4 × 2), each in the style it has on the phone's Live screen (arc, bar or
  number with a sparkline). A card turns orange/red when its value passes its limits.
- **Cockpit** – a large ring in the middle (value 1 around value 2, e.g. rpm around speed), three cards on
  each side.
- **Big numbers** – six huge numbers on black, no boxes: easiest to read at night.
- **Sport** – a shift-light bar from value 1 (flashes red near the limit), big revs and speed, four cards.

Pick the eight values per slot in Settings → Android Auto. Designs with fewer cards use the first ones.
Without live data the dashboard dims and says *Not connected*, *Connecting…* or *Engine not answering*.

### On the car screen

Tap the screen to show the buttons (they hide again after a few seconds):
**Connect / Disconnect** (last adapter used on the phone), **design** (cycles through the four),
**trouble codes**, **trip**. After hard driving the **turbo cool-down** countdown pops up by itself.

## Classic grid

![Classic grid preview](images/F_classic_std.png)

Six cards chosen in Settings, with a short state line under each (*Normal*, *Check*, *Charging OK* …),
plus *Codes* and *Trip* buttons. Android Auto arranges these itself.

## Opening DashWise when Android Auto starts

- DashWise registers as a **navigation app** (that's what gives it a drawing surface). Android Auto reopens
  the last navigation app it showed, so usually the dashboard is simply there when the car starts.
- If another navigation app was used last, DashWise adds **"Tap to open the dashboard"** to the car's
  notifications a few seconds after Android Auto starts. Android Auto only lets an app open after a tap
  on the car screen; there is no silent way.
- This needs DashWise running on the phone at that moment. With wireless Android Auto the phone's
  Bluetooth connection to the car wakes it.
- Switch: Settings → Android Auto → *Open DashWise when Android Auto starts*.

## Installing your own build so Android Auto lists it

Android Auto only shows apps it trusts – normally apps from Google Play. For a sideloaded build:

```bash
adb install -r -i com.android.vending app/build/outputs/apk/debug/app-debug.apk
```

This records Google Play as the *installer of record*. Tools like UnknownAuto (through Shizuku) do the
same on the phone. Also turn on Android Auto's developer settings → *Unknown sources*.
A plain `adb install` resets the installer and Android Auto hides the app again.

The same applies to an update installed from inside the app (Settings → About → App updates): Android
records its package installer as the installer. If DashWise disappears from the car screen after such
an update, install it once more with the `adb` command above, or keep *Unknown sources* on in Android
Auto's developer settings. The app shows this hint on the update card.

The full-screen dashboard uses the navigation category and drawing surface. That's fine for your own
use; an app published on Google Play would have to follow Google's Android Auto quality rules for
its category.

## Known limits

- If the phone app is killed or reinstalled while Android Auto stays connected, Android Auto keeps
  handing over a dead drawing surface until it reconnects. DashWise asks for a new one once, then shows
  the classic grid with a message instead of a frozen picture.
- Hardware-accelerated drawing on the car surface could crash the app in that situation, so the
  dashboard draws in software (5 frames per second is plenty).
