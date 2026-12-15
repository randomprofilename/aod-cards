<div align="center">

<img src="assets/app-icon.svg" alt="AOD Cards app icon" width="96">

# AOD Cards

**The AOD notifications your phone should’ve come with. 🌙**

Notification and music cards for Samsung Always On Display.

**Android 16+ · Good Lock / LockStar**

<img src="screenshot.png" alt="AOD Cards showing notification cards on Samsung Always On Display" width="320">

</div>

> I built AOD Cards with AI assistance and tested it on my Galaxy Z Fold8. Compatibility varies by device, firmware, and LockStar version.

## At a glance

- **Beautiful notification cards on your Always On Display**, with native One UI background blur.
- Match your phone’s light or dark mode, or choose a fixed theme for your cards.
- Choose full text, sender only, or app only. Hide notifications from selected apps.
- Wake the screen for new notifications. This is off by default and respects silent channels and Do Not Disturb.

<p align="center">
  <img src="preview.png" alt="In-app preview with demo notification cards and an overflow counter" width="520">
</p>

## Get started

1. Install the APK and open **AOD Cards**.
2. On the **Access** tab, grant notification access and disable battery optimization to allow the app to run in the background.
3. Open **Good Lock → LockStar → Always On Display** and add **AOD Cards**.
4. Customize the appearance on the **Widget** tab and excluded apps on the **Filter** tab.

## Things to know

- **Widget dimming.** LockStar applies a 60% black overlay to the entire widget on AOD. Even pure white text appears gray (`#666666`). AOD Cards can’t adjust or disable this overlay.
- **Widget gestures.** LockStar can mistake a swipe across the widget for a tap and trigger the unlock prompt if **Unlock on tap** is enabled. Long-pressing the widget to open LockStar can also be inconsistent.
- **Google Play Protect warning.** Google Play Protect may flag the provided APK as dangerous. If you don’t trust the provided APK, you can [build it from source](#build).

## Privacy

AOD Cards processes notifications on your device and has no analytics or tracking. The widget may show different details than your lock screen. Use the widget’s content and image settings to hide sensitive information.

## Build

Use **JDK 17+** (verified locally with JDK 20), **Android SDK Platform 37**, and **Build Tools 37.0.0**. Set `ANDROID_HOME` or `sdk.dir` in `local.properties`.

```sh
./gradlew assembleDebug
```

APK: `app/build/outputs/apk/debug/app-debug.apk`. On Windows, use `gradlew.bat`.

<details>
<summary>Checks</summary>

```sh
./gradlew assembleDebugAndroidTest lintDebug
```

Run the regression suite on a connected Android 16+ device. Keep the screen unlocked and the app visible for UI checks.

```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -e wake_test_window true com.aodcards.test/com.aodcards.RegressionInstrumentation
```

Test AOD behavior and battery usage separately on a Samsung device.

</details>
