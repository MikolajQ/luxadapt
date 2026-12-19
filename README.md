# LuxAdapt

Automatic brightness that learns how bright *you* like the screen — for Android 9+ without
Google's proprietary "Adaptive Brightness" (LineageOS and other AOSP-based systems).

## Why

Android's automatic brightness maps ambient light to screen brightness with a curve chosen by the
phone maker. Moving the slider only adds a short-term correction: once the screen has been off for
a while and the light changes, Android drops it and the factory curve is back. AOSP records every
correction (`BrightnessTracker`) and accepts a replacement curve (`BrightnessConfiguration`), but
ships nothing that learns from one and writes the other — on Pixels that is a closed-source
component. LuxAdapt is an open one.

On the phone it was written for, a month of corrections asked for 3–7 nits indoors where the
factory curve gave 40–90. Trained on the earlier corrections, the learned curve misses the last two
weeks' corrections by ×1.2 on average, the factory curve by ×5.1.

## How it learns

`ln(wanted / factory(lux)) = a(lux) + b(hour of day)`

* `a` is a smooth function of log-lux, `b` a smooth 24-hour cycle; both are kernel averages fitted
  together (backfitting) and shrunk towards zero, i.e. the factory curve, where there is no data —
  sunlight stays as bright as the maker intended until you correct it there.
* Only the last event of a slider drag counts; recent corrections weigh more (30-day half-life);
  slips are dropped by a Tukey biweight; the result is made monotonic as Android requires.
* The curve for the current hour is applied through `DisplayManager.setBrightnessConfiguration`
  (Android keeps it across reboots). A non-waking alarm re-learns and switches the curve at the
  next hour where it differs, at most every 6 hours otherwise. A new curve is not applied within
  10 minutes of a manual correction while the screen is on, because applying it resets the slider.

The model is plain Java (`Learner.java`) with JVM unit tests.

## Install (F-Droid repository)

Release builds are published in the author's own F-Droid repository (Android 9 or newer).

<p align="center">
  <a href="https://mikolajq.github.io/luxadapt/repo?fingerprint=8BF0F107596C985E8F8DA1113B4377B2CE229378CD01D07C14D911A4D64237D4">
    <img width="260" src="docs/fdroid-repo-qr.png" alt="QR code of the LuxAdapt F-Droid repository" />
  </a>
</p>

Repository address:

```
https://mikolajq.github.io/luxadapt/repo?fingerprint=8BF0F107596C985E8F8DA1113B4377B2CE229378CD01D07C14D911A4D64237D4
```

1. Install [F-Droid](https://f-droid.org/) or another client for F-Droid repositories, such as
   Droid-ify or Neo Store.
2. Scan the QR code with the phone, or in F-Droid open **Settings → Repositories → +** and paste
   the address above. Menu names differ between clients and versions.
3. Check that the fingerprint is
   `8BF0F107596C985E8F8DA1113B4377B2CE229378CD01D07C14D911A4D64237D4`, add the repository and
   refresh.
4. Search for **LuxAdapt**, install it, then grant the two permissions below.

The repository key changed on 19 December 2026. If you added the repository before that, remove it
and add it again; the app itself is signed with the same key as before.

## Permissions

`CONFIGURE_DISPLAY_BRIGHTNESS` and `BRIGHTNESS_SLIDER_USAGE` are `signature|privileged|development`:

* **Any install (F-Droid, APK):** grant once over USB debugging — no root:

  ```
  adb shell pm grant io.github.mikolajq.luxadapt android.permission.CONFIGURE_DISPLAY_BRIGHTNESS
  adb shell pm grant io.github.mikolajq.luxadapt android.permission.BRIGHTNESS_SLIDER_USAGE
  ```

* **In a ROM:** build it as a privileged app (below); `aosp/privapp-permissions-luxadapt.xml`
  grants both.

The system APIs are called by reflection, so the same source builds against the public SDK with
Gradle and inside a platform tree with Soong.

## Building

Gradle (F-Droid):

```
./gradlew assembleRelease
```

AOSP / LineageOS: put the repository at `packages/apps/LuxAdapt` and add to the device or vendor
makefile:

```
PRODUCT_PACKAGES += LuxAdapt
```

It installs to `system_ext/priv-app` with its privapp-permissions file.

## Privacy

Corrections (time, ambient light, chosen brightness) stay in the app's private storage. The app has
no network permission.

## License

GPL-3.0-or-later.
