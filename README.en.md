# Open DTBO

[中文说明](README.md)

A small tool to inspect, tune and repack the DTBO partition on rooted Android devices. Built with Kotlin, Jetpack Compose and [Miuix](https://github.com/miuix-kotlin-multiplatform/miuix) in a HyperOS-style UI.

> **Warning**: reading the DTBO partition and flashing images both require root. Flashing is a system-level write; wrong panel parameters can cause a black screen or a device that no longer boots. Make sure you have a recovery path (fastboot / EDL) and keep a backup before flashing.

## Features

- **Device info**: system build, hardware details and root status.
- **Screen**: active panel, resolution and refresh rate.
- **Refresh rate**: read the active panel's DFPS steps, max refresh rate and panel clock rate; tap an entry to edit it in a dialog, add or remove DFPS steps. Edits stay in memory until you pack the image.
- **DTBO partition**: with your consent, dump the partition via root into the app cache and parse it; re-read at any time, pack the modified image, then flash it (3-second countdown before writing, current partition backed up to app-private storage first).
- **DTBO unpack**: image version, table entries and AVB verification (streaming digest).
- **Settings**: appearance (system / light / dark), frosted top and bottom bars, predictive back, about page.

## Requirements

- Android 13 (API 33) or newer.
- Rooted device with a working `su`.
- Panel tuning targets Qualcomm `qcom,mdss-dsi-*` properties; other platforms expose no tunable entries.

## Build

Requires JDK 21, Android SDK 37 (compileSdk 37, Build Tools 37) and Gradle 9.8.1.

```bash
echo "sdk.dir=/path/to/android-sdk" > local.properties
./gradlew testDebugUnitTest assembleDebug
```

Output: `app/build/outputs/apk/debug/app-debug.apk`.

## License

[Apache-2.0](LICENSE)
