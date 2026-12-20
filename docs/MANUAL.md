# DashWise manual

From the download to your first drive. Every screen and setting in detail is in
[FEATURES.md](FEATURES.md).

1. [Install DashWise](#1-install-dashwise)
2. [Plug in the adapter](#2-plug-in-the-adapter)
3. [Connect DashWise to the adapter](#3-connect-dashwise-to-the-adapter)
4. [Android Auto](#4-android-auto)
5. [Your first drive](#5-your-first-drive)
6. [Save or share your drives](#6-save-or-share-your-drives)
7. [Updates](#7-updates)
8. [Problems](#8-problems)

The app uses your phone's language. This manual uses the English button names.

## 1. Install DashWise

1. On your phone, open the [latest release](https://github.com/lotusspeculosus/DashWise/releases/latest)
   and download the file that ends in **.apk**.
2. Open the file. Android asks whether your browser may install apps: allow it, go back and tap
   **Install**.

You need Android 8.0 or newer. DashWise is not in the Play Store, which is why Android asks.

## 2. Plug in the adapter

You need an **ELM327-compatible OBD2 adapter with Bluetooth**. The Vgate iCar Pro BLE is tested.

1. Put the adapter in the car's OBD2 port. It is usually under the dashboard on the driver's side.
2. Switch the **ignition on**, or start the engine.

## 3. Connect DashWise to the adapter

1. Open DashWise and go to **Settings → Connection**.
2. Allow Bluetooth when Android asks.
3. Which kind of adapter do you have?
   - **Bluetooth LE** (also called BLE or Bluetooth 4.0, such as the Vgate iCar Pro BLE): tap **Scan**, then
     tap your adapter. **Don't** pair it in Android's Bluetooth settings.
   - **Classic Bluetooth** (most cheap ELM327 adapters): pair it once in Android's Bluetooth settings, usually
     with PIN `1234` or `0000`. Then pick it under **Paired adapters**.
   - Not sure? Try **Scan** first.
4. Wait until the top of the screen says **Connected**. The first time can take a bit longer, because
   DashWise finds out how your car talks.

From now on DashWise connects to this adapter by itself.

## 4. Android Auto

To see DashWise on the car screen you turn on one switch in Android Auto, once. Without it, DashWise
doesn't appear in the car at all.

**→ [Android Auto: the manual](ANDROID_AUTO.md)**

## 5. Your first drive

Just drive. DashWise records each drive from engine start to engine stop. The four tabs:

| Tab | What it is for |
|---|---|
| **Car** | Battery, trouble codes, fuel trim, the last drive and maintenance |
| **Live** | The gauges. Tap one to change it; **Edit** adds, moves and removes them |
| **Logger** | Your trips and recordings |
| **Settings** | Everything else |

- A grey gauge with *Not supported by this car* means your engine doesn't report that value.
- Changing things is locked while the car moves.
- DashWise only **reads**. It can't clear codes or change anything in your car ([SAFETY.md](SAFETY.md)).

## 6. Save or share your drives

1. Go to **Logger → Export**.
2. Choose the last drive, today, the last 7 days, this month, everything, or **Pick dates**. For one day, tap
   that day once and then **Done**.
3. Untick the drives you don't want.
4. Tap **Save to phone** or **Share**.

You get one zip file with a CSV log per drive and an Excel file with a summary.

## 7. Updates

DashWise looks for new versions by itself. Android always asks before it installs one. To check now:
**Settings → About → Check now**. You can also install a newer APK from GitHub over the old one, and your
settings and drives stay.

If DashWise is gone from the car screen after an update, see
[It was there, but it disappeared](ANDROID_AUTO.md#it-was-there-but-it-disappeared).

## 8. Problems

| What you see | What to do |
|---|---|
| The adapter isn't in the list | Ignition on, adapter pushed in firmly, then **Scan** again. Look under **Other devices** too. Classic Bluetooth adapters have to be paired first (step 3) |
| **ECU not answering** | Switch the ignition on or start the engine |
| **Adapter rejects commands** | Close other OBD apps, and unplug the adapter for 10 seconds |
| It keeps reconnecting | Close other OBD apps. Most adapters talk to one app at a time |
| It still won't connect | Tap **Send connection report** if it is on the card. It opens a message to the developer with the error already filled in. Add your car's make, model and year, and send it |
| Not on the car screen | [Android Auto: something isn't working](ANDROID_AUTO.md#something-isnt-working) |

Something else? [Open an issue](https://github.com/lotusspeculosus/DashWise/issues/new), or use
**Settings → Feedback & ideas** in the app.
