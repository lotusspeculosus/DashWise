# Android Auto: the manual

How to get DashWise on your car screen, and how to use it there.

**Not on the car screen yet?** Do the [three steps](#set-it-up-once). **Did them and still nothing?** Go to
[DashWise is not on the car screen](#dashwise-is-not-on-the-car-screen).

## How it fits together

```
car's OBD2 port  →  Bluetooth adapter  →  your phone (DashWise)  →  Android Auto  →  car screen
```

- The OBD2 adapter connects to your **phone**. Don't pair it with the car radio.
- DashWise runs on your phone. Android Auto only shows it on the car screen, so there is nothing to
  install in the car.
- Android Auto hides every app that isn't from Google Play until you turn on one switch, called
  **Unknown sources**. That switch is the step most people miss.

**You need**

- A car or radio with **Android Auto**, by cable or wireless. Cars with Google built in (Android
  Automotive) can't run DashWise themselves, and Apple CarPlay is not supported.
- An Android phone with DashWise installed and **connected to your adapter once**
  ([manual, steps 1 to 3](MANUAL.md)). Do that first: the car screen uses the adapter you picked on the phone.

## Set it up (once)

Do this at home or parked. In DashWise on your phone, open **Settings → Android Auto**. The card
**Set up Android Auto** shows which step is next, and the blue button does it with you.

<img src="screenshots/aa_setup_card.png" width="320" alt="The Set up Android Auto card: step 1 ticked, step 2 is next">

### Step 1: install Android Auto

Most phones already have it, and then this step is ticked. If not, the button opens it in the Play Store.

### Step 2: turn on Unknown sources

This is a switch in the **Android Auto app**, not in Android's own settings. It sits in a hidden menu
that you unlock first:

1. Tap **Do it now**, then **Open Android Auto**. Android Auto's settings open.
2. Scroll all the way down to **Version** and tap it about **10 times**, until a question about developer
   settings appears. Tap **OK**. (On some phones, tapping Version first opens a line below it: then tap that line.)
3. Tap **⋮** (the three dots, top right) and choose **Developer settings**.
4. Scroll to **Unknown sources** and tick it. Leave everything else as it is.
5. Go back to DashWise and tap **I did it**.

<img src="screenshots/aa_unknown_sources.png" width="320" alt="The same five steps, as DashWise shows them on the phone">

### Step 3: open DashWise on the car screen

1. If the phone is connected to the car, **disconnect it and connect it again**. Android Auto only looks
   at the switch when it starts.
2. Open the **app list** on the car screen (the round button or the grid of dots).
3. Tap **DashWise**.

The step ticks itself as soon as the car has opened DashWise. You're done: from now on it is in the app
list every time you drive.

## Two icons: which one do I tap?

The app list shows DashWise twice. Both belong to the same app.

| | **DashWise** | **DashWise Dash** |
|---|---|---|
| What you see | Tiles or a list with 4 to 10 values | A full-screen dashboard with one big gauge |
| Google Maps | **Keeps giving directions** | **Directions pause** while it is open |
| Best for | Every day, next to your navigation | When you want the gauges and don't need a route |

**Why do the directions stop?** Android Auto only lets navigation apps draw a full screen, so DashWise Dash
has to count as one, and only one navigation app can be active. DashWise itself never navigates. Open
Google Maps again to get your route back.

You can switch without the app list: tap **Dashboard** on the tiles, or **Tiles** on the dashboard.

### DashWise: tiles or a list

<p>
  <img src="screenshots/car_tiles.png" width="400" alt="Tiles: six live gauges with name and status, and the buttons Dashboard and More">
  <img src="screenshots/car_list.png" width="400" alt="List: the same values as rows with a coloured status word">
</p>

- **Tap a value** to see it now, and its lowest and highest of this trip.
- **Colours**: green is normal, yellow needs attention, red is a warning, blue is still cold. Grey with
  *Not supported by this car* means your engine doesn't report that value.
- **More → Log** starts or stops a recording. Drives are also recorded by themselves.
- **More → Trouble codes** shows the stored fault codes. DashWise can't clear them, because it only reads.

### DashWise Dash: the full-screen dashboard

<img src="screenshots/car_dashboard.png" width="500" alt="Dashboard: rpm on the left, a big boost gauge in the middle, speed on the right and four values below">

- The buttons **Tiles**, **Log** and **Codes** are at the top. Android Auto hides them after a few seconds:
  **tap the screen** to bring them back.
- The yellow mark on the big gauge is the highest value so far, and the line at the top is a shift light.

## Choose what the car shows

On the phone: **Settings → Android Auto**. Changes appear in the car straight away, and the page shows a
preview. While you drive, settings on the phone are locked.

| Setting | What it does |
|---|---|
| **Car screen layout** | Tiles or a list |
| **Tile size** | Normal, Bigger or Biggest |
| **Number of tiles** | 4, 5, 6, 8 or 10. Most cars fit four or five in a row, so 5 or 10 fills the rows |
| **1. RPM, 2. Speed …** | Tap one to put another value there |
| **DashWise Dash** | Tap a gauge or a value in the preview to change it |
| **Warnings on the car screen** | On by default: a message when the engine gets too hot or the battery stops charging. Each problem shows once, until you tap **OK** |
| **Open DashWise when Android Auto starts** | Off by default. Shows **Tap to open DashWise** on the car screen. Android Auto doesn't let an app open by itself, so one tap is always needed |

<img src="screenshots/app_aa_settings.png" width="260" alt="The DashWise Dash settings with a live preview">

## Every drive after that

1. Start the car and let the phone connect to Android Auto.
2. Open DashWise from the app list. It connects to your adapter by itself.

After you park, DashWise lets go of the adapter so it doesn't drain the car battery, and it connects again
the next time.

## Something isn't working

### DashWise is not on the car screen

Try these in order, and look at the car screen after each one:

1. **Disconnect the phone from the car and connect it again.** With wireless Android Auto, switch Bluetooth
   on the phone off and on.
2. **Look through the whole app list.** It can be longer than one page.
3. **Check that Unknown sources is still ticked** (step 2 above).
4. **Check that the app isn't hidden**: Android Auto's settings on the phone → **Customize launcher** →
   DashWise must be ticked.
5. **Restart the phone.**
6. **Last resort.** Some Android Auto versions only show apps that look as if Google Play installed them.
   In DashWise: **Settings → Android Auto → Still not on the car screen? → Fix it on this phone, step by
   step**. Four steps of about 5 minutes in total, no computer needed. Your settings and trips stay.

   <img src="screenshots/aa_fix_on_phone.png" width="260" alt="Fix it on this phone: install Shizuku, start Shizuku, install UnknownAuto, reinstall DashWise">

   Have a computer with `adb`? Then this one line does the same, with the name of the file you downloaded:
   `adb install -r -i com.android.vending DashWise.apk`

### It was there, but it disappeared

This can happen after an update of DashWise or Android Auto. Check **Unknown sources** again and reconnect
the phone. If that doesn't help, do the last resort above once more.

### What the car screen says

| Message | What to do |
|---|---|
| **Not connected** | Tap **Connect** (on the dashboard, tap the screen first). If it says to pick your adapter on the phone first, do that in **Settings → Connection** |
| **Connecting…** and it stays there | Is the adapter in the OBD2 port? Close other OBD apps, because most adapters talk to one app at a time |
| **ECU not answering** | Switch the ignition on, or start the engine. DashWise keeps trying |
| **Adapter rejects commands** | Unplug the adapter for 10 seconds and plug it back in |
| **Not supported by this car** | Your engine doesn't report that value. Pick another one in **Settings → Android Auto** |

### Google Maps stopped giving directions

**DashWise Dash** is open. Tap **Tiles**, or open Google Maps again.

### Still stuck?

[Open an issue](https://github.com/lotusspeculosus/DashWise/issues/new) with your phone, your car or radio,
the Android Auto version and the step where it stops. Issues are public, so leave out your VIN and number
plate. You can also write from the app: **Settings → Feedback & ideas**.

---

Building DashWise yourself, or testing with the Desktop Head Unit? See
[Android Auto for developers](ANDROID_AUTO_DEV.md).
