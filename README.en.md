# Open DTBO

[中文说明](README.md)

A tool to inspect, tune and repack the DTBO partition on rooted Android devices, with optional temporary display overclocking backed by a KO adaptation repository. Built with Kotlin, Jetpack Compose and [Miuix](https://github.com/miuix-kotlin-multiplatform/miuix) in a HyperOS-style UI.

> **Warning**: reading the DTBO partition, flashing images and loading kernel modules all require root. Flashing is a system-level write; wrong panel parameters can cause a black screen or a device that no longer boots, and wrong charging parameters can cause charging faults or overheating. Kernel modules may cause display instability. Make sure you have a recovery path (fastboot / EDL) and keep a backup before flashing.

## Features

- **Device info**: system build, hardware details and root status. The home status card shows the current access mode — `Working [Full]`, `Working [Temp OC]` or `Working [Read-only]` — and opens DTBO partition management on tap.
- **Screen**: active panel, resolution and refresh rate.
- **Refresh rate**: read the active panel's DFPS steps, max refresh rate and panel clock rate; multi-timing panels allow picking the target timing node. Tap an entry to edit it in a dialog, add or remove DFPS steps. Edits stay in memory until packed and flashed from the home status card.
- **Temporary display overclocking**: downloads a SHA-256-verified module from the public [OpenDtbo-KO](https://github.com/Firef1yfly/OpenDtbo-KO) repository, matched strictly by device codename and `uname -r`; shows **Unsupported** when no entry exists. The catalog, KO modules and profile files try raw GitHub, jsDelivr and the GitHub Contents API in order; the first successful source is used, and a per-source diagnosis is shown when all fail. Tap the status card to open the overclocking page and pick among KO builds for the same device by timestamp, refresh rate and verification status (one card per build on the selector page; experimental builds are hidden by default). Support is checked against the cloud once before the first enable and cached locally afterwards; pull down to refresh on demand. A collapsible **Developer options** entry offers two switches, both off by default: "Allow loading modules built for a different kernel" (experimental) and "Show experimental modules". Uses the existing `su` channel to `insmod`/`rmmod` and apply vendor refresh-rate settings; enabling or disabling triggers a brief userspace restart (~30 s), and disabling may require a full reboot depending on the profile. No KSU module installation, no partition writes, and the effect is lost on reboot.
- **Battery & charging**:
  - Active charging protocol: port type (SDP/CDP/DCP/PD/HVDCP), negotiated type (PD/PD_PPS), fast-charge tier and adapter ID/SVID.
  - Live status: voltage, capacity, temperature, health and charging current refreshed every 2 seconds; charging current shown as absolute value in mA/A.
  - Thermal wall: hard limits from the DTBO device tree (charger IC / adapter temperature, OVP, connector anti-burn), shown next to the live temperatures; editable entries open a dialog with physical-range validation.
  - Thermal current table: `wired_thermal` 15 levels × 10 columns (mA) with the current runtime level and power-tier labels derived from the platform driver; tapping a level edits its 10 mA values.
  - Full-speed range: fast-charge temperature ranges (`temp_para`) with current limit, FV and normal/FFC voltage-current curves; curves open in a dialog chart where nodes can be dragged to adjust the max current.
  - Shutdown voltage: stored in the DTBO device tree, editable, takes effect only after packing and flashing.
  - Charging parameters (unverified): temperature protection items are editable; negotiated power declarations and current limits are read-only.
  - All DTBO edits stay in a pending patch and take effect only after returning to the home screen, packing and flashing from DTBO partition management, then rebooting.
- **DTBO partition**: loads the dtbo partition into app memory via root on demand when a page needs partition data; back up, pack the modified image, then flash it (3-second countdown before writing, current partition backed up automatically first); duplicate official backups are suppressed under lock. Backups can be rolled back. Backup images, the index, pre-flash backups and exported images all live under `Open_dtbo` in internal storage (falling back to app-private storage if that path is not writable).
- **DTBO unpack**: AVB verification, version, table header and overlay entry summary.
- **Update check**: silent check on startup with a dialog when a newer version is found; "ignore" lasts only for the current process. Settings offer an update channel (Stable / Dev, default Stable) so only releases from the chosen channel trigger prompts.
- **Support development**: the home page offers an Afdian donation link, a GitHub issue link and an About page entry.
- **Settings**: appearance (system / light / dark), frosted top and bottom bars, liquid glass, floating bottom bar with drag-to-switch tabs, predictive back, update channel, about page.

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

1. Install the APK, launch it and grant root access; the first launch presents the risk notice and the welcome flow offers to save an official stock snapshot. The dtbo partition is read on demand when a page needs partition data.
2. Under **Screen → Refresh rate** edit the DFPS steps, max refresh rate or panel clock rate; or under **Battery & charging** view live status and the active protocol, open the Thermal wall, Thermal current table, Full-speed range and Charging parameters pages, and adjust shutdown voltage and thermal limits.
3. Return to the home screen and tap the status card to manage the DTBO partition and pack the modified image.
4. When ready, flash it — the write happens only after the countdown finishes. The current partition is backed up to `Open_dtbo` in internal storage first and can be rolled back later.
5. If your device and kernel have an entry in [OpenDtbo-KO](https://github.com/Firef1yfly/OpenDtbo-KO), use **Temp display OC** to enable or disable temporary overclocking. Both paths trigger a brief userspace restart (~30 s), and disabling may require a full reboot depending on the profile; the effect is lost on reboot.

> AVB note: only unsigned (or unlocked, signature-free) images can have their digest recomputed. Signed images cannot be forged; the pack result will say so explicitly.

## License

[Apache-2.0](LICENSE)
