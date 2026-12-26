# Open DTBO

[中文说明](README.md)

A tool to inspect, tune and repack the DTBO partition on rooted Android devices, with optional temporary display overclocking backed by a KO adaptation repository. Built with Kotlin, Jetpack Compose and [Miuix](https://github.com/miuix-kotlin-multiplatform/miuix) in a HyperOS-style UI.

> **Warning**: reading the DTBO partition, flashing images and loading kernel modules all require root. Flashing is a system-level write; wrong panel parameters can cause a black screen or a device that no longer boots, and wrong charging parameters can cause charging faults or overheating. Kernel modules may cause display instability. Make sure you have a recovery path (fastboot / EDL) and keep a backup before flashing.

## Features

- **Device info**: system build, hardware details and root status. The home status card shows the current access mode — `Working [Full]`, `Working [Temp OC]` or `Working [Read-only]` — and opens DTBO partition management on tap.
- **Screen**: active panel, resolution and refresh rate.
- **Refresh rate**: read the active panel's DFPS steps, max refresh rate and panel clock rate; multi-timing panels allow picking the target timing node. Tap an entry to edit it in a dialog, add or remove DFPS steps. Edits stay in memory until packed and flashed from the home status card.
- **Temporary display overclocking**: downloads a SHA-256-verified module from the public [OpenDtbo-KO](https://github.com/Firef1yfly/OpenDtbo-KO) repository, matched strictly by device codename and `uname -r`; shows **Unsupported** when no entry exists. Tap the green status card to open a second-level page and pick among KO builds for the same device by timestamp and filename. Uses the existing `su` channel to `insmod`/`rmmod` and apply vendor refresh-rate settings; enabling or disabling triggers a brief userspace restart (~30 s). No KSU module installation, no partition writes, and the effect is lost on reboot.
- **Battery & charging**:
  - Active charging protocol: port type (SDP/CDP/DCP/PD/HVDCP), negotiated type (PD/PD_PPS), fast-charge tier and adapter ID/SVID.
  - Live status: voltage, capacity, temperature, health and charging current refreshed every 2 seconds; charging current shown as absolute value in mA/A.
  - Shutdown voltage and temperature protection live in the DTBO device tree and take effect only after packing and flashing; power/current items are unverified and disabled (greyed out).
- **DTBO partition**: with your consent, load the dtbo partition into app memory via root; back up, pack the modified image, then flash it (3-second countdown before writing, current partition backed up to app-private storage first); backups can be rolled back.
- **DTBO unpack**: AVB verification, version, table header and overlay entry summary.
- **Update check**: silent check on startup with a dialog when a newer version is found; "ignore" lasts only for the current process. Settings offer an update channel (Stable / Dev, default Stable) so only releases from the chosen channel trigger prompts.
- **Settings**: appearance (system / light / dark), frosted top and bottom bars, predictive back, update channel, about page.

## Requirements

- Android 13 (API 33) or newer.
- Rooted device with a working `su`.
- Panel tuning targets Qualcomm `qcom,mdss-dsi-*` properties; other platforms expose no tunable entries.
- Temporary overclocking requires a matching device + kernel entry in [OpenDtbo-KO](https://github.com/Firef1yfly/OpenDtbo-KO).

## Build

Requires JDK 21, Android SDK 37 (compileSdk 37, Build Tools 37) and Gradle 9.8.1.

```bash
echo "sdk.dir=/path/to/android-sdk" > local.properties
./gradlew testDebugUnitTest assembleDebug
```

Output: `app/build/outputs/apk/debug/app-debug.apk`.

## Usage

1. Install the APK, launch it and grant root access; on first launch you will be asked whether to read the dtbo partition.
2. Under **Screen → Refresh rate** edit the DFPS steps, max refresh rate or panel clock rate; or under **Battery & charging** adjust shutdown voltage and temperature protection, and view live status and the active protocol.
3. Return to the home screen and tap the green status card (**Manage DTBO partition**) to pack the modified image.
4. When ready, flash it — the write happens only after the countdown finishes. The current partition is backed up to app-private storage first and can be rolled back later.
5. If your device and kernel have an entry in [OpenDtbo-KO](https://github.com/Firef1yfly/OpenDtbo-KO), use **Temp display OC** to enable or disable temporary overclocking. Enabling triggers a brief userspace restart (~30 s); disabling restores the original refresh rate and reboots the device; the effect is lost on reboot.

> AVB note: only unsigned (or unlocked, signature-free) images can have their digest recomputed. Signed images cannot be forged; the pack result will say so explicitly.

## License

[Apache-2.0](LICENSE)
