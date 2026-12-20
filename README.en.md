# Open DTBO

[中文说明](README.md)

A small tool to inspect, tune and repack the DTBO partition on rooted Android devices. Built with Kotlin, Jetpack Compose and [Miuix](https://github.com/miuix-kotlin-multiplatform/miuix) in a HyperOS-style UI.

> **Warning**: reading the DTBO partition and flashing images both require root. Flashing is a system-level write; wrong panel parameters can cause a black screen or a device that no longer boots, and wrong charging parameters can cause charging faults or overheating. Make sure you have a recovery path (fastboot / EDL) and keep a backup before flashing.

## Features

- **Device info**: system build, hardware details and root status.
- **Screen**: active panel, resolution and refresh rate.
- **Refresh rate**: read the active panel's DFPS steps, max refresh rate and panel clock rate; tap an entry to edit it in a dialog, add or remove DFPS steps. Edits stay in memory until you pack the image.
- **Battery & charging**:
  - Active charging protocol: port type (SDP/CDP/DCP/PD/HVDCP), negotiated type (PD/PD_PPS), fast-charge tier and adapter ID/SVID.
  - Live status: voltage, capacity, temperature, health and charging current refreshed every 2 seconds; charging current shown as absolute value in mA/A.
  - Tunables live in the DTBO device tree and take effect only after packing and flashing: charging current limits (per-protocol input current, `div_max_curr`/`div_single_curr` split currents, QC3/QC3+ battery current), temperature protection (IC/adapter temp, FFC range, `wired_thermal` table) and shutdown voltage.
  - Note: `max_power` is the negotiated charger power declaration; changing it usually does not change real charging speed — edit the current limits instead.
- **DTBO partition**: with your consent, dump the partition via root into the app cache and parse it; re-read at any time, pack the modified image, then flash it (3-second countdown before writing, current partition backed up to app-private storage first); backups can be rolled back.
- **DTBO unpack**: image version, table entries and AVB verification (streaming digest).
- **Update check**: silent check on startup; home page notifies when a new version is found; "ignore" lasts only for the current process.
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

## Usage

1. Install the APK, launch it and grant root access; on first launch you will be asked whether to dump the dtbo partition.
2. Open **DTBO partition** to inspect the partition; re-read it if needed.
3. Under **Screen → Refresh rate** edit the DFPS steps, max refresh rate or panel clock rate; or under **Battery & charging** adjust current limits, temperature protection and shutdown voltage, and view live status and the active protocol.
4. Go back to **DTBO partition** and pack the modified image.
5. When ready, flash it — the write happens only after the countdown finishes. The current partition is backed up to app-private storage first and can be rolled back later.

> AVB note: only unsigned (or unlocked, signature-free) images can have their digest recomputed. Signed images cannot be forged; the pack result will say so explicitly.

## License

[Apache-2.0](LICENSE)
