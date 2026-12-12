# Miuix Sample

**English** | [简体中文](README.zh-CN.md)

A sample Android app built with [Miuix](https://github.com/compose-miuix-ui/miuix) — a runnable, copy-paste-friendly guide to the HyperOS-style Compose UI library.

![Device info](docs/status-card-granted.png)
![Settings](docs/settings-095.png)
![About](docs/about-page.png)

## Why this sample

Most UI libraries ship docs and screenshots; what developers actually need is a small but complete app showing how the pieces fit together — theme + navigation + preferences + blur + back handling — without a 100-file architecture.

This repo is exactly that: one Activity, a handful of source files, every screen readable in a couple of minutes.

## What it demonstrates

| Feature | Miuix / AndroidX API | Where |
| --- | --- | --- |
| HyperOS-style top bar | `SmallTopAppBar` | `MiuixDemoApp.kt` |
| Bottom tab bar | `NavigationBar` / `NavigationBarItem` | `MiuixDemoApp.kt` |
| Settings rows | `SwitchPreference` / `OverlayDropdownPreference` / `ArrowPreference` / `BasicComponent` | `DeviceInfoPage.kt` |
| Cards & section titles | `Card` / `SmallTitle` | `DeviceInfoPage.kt` |
| Light / dark / follow-system | `ThemeController` + `ColorSchemeMode` | `MiuixDemoApp.kt`, `ThemeMode.kt` |
| Frosted top & bottom bars | `rememberLayerBackdrop` + `Modifier.drawBackdrop { blur(...) }` | `MiuixDemoApp.kt` |
| Variable-weight icons | `MiuixIcons.Symbol.*`, `toImageVector()`, `rememberSymbolPainter()` | `MiuixDemoApp.kt`, `StatusCard.kt` |
| Predictive back | `PredictiveBackHandler` + `android:enableOnBackInvokedCallback` | `MiuixDemoApp.kt`, `AndroidManifest.xml` |
| Device info via root | `su` + `/proc/cmdline` parsing | `device/DeviceInfoCollector.kt` |
| Process-level cache | one-shot collection, reused across tab switches | `AppState.kt` |

Secondary pages (About) hide the tab bar and get a back arrow — see the `SubPage` enum.

## Requirements

- JDK 17+ (built and tested with JDK 21)
- Android SDK **37.2** (`compileSdk = 37`, `compileSdkMinor = 2`)
- Gradle **9.8+**

## Build

```bash
git clone https://github.com/Firef1yfly/miuix-sample.git
cd miuix-sample

# point to your SDK
echo "sdk.dir=$HOME/Android/Sdk" > local.properties

gradle assembleDebug           # or: gradle wrapper && ./gradlew assembleDebug
# output: app/build/outputs/apk/debug/app-debug.apk
```

The Gradle wrapper JAR is intentionally not committed; run `gradle wrapper --gradle-version 9.8.1` once to generate it.

## Version matrix (2026-12)

| Component | Version | Note |
| --- | --- | --- |
| AGP | 9.4.1 | needs `android.newDsl=false` + `android.builtInKotlin=false` to keep the standalone Kotlin plugin |
| Kotlin | 2.5.0 | matches Miuix 0.9.5's `kotlin-stdlib` |
| Compose BOM | 2026.12.00 | Compose 1.13.1 |
| Miuix | 0.9.5-rc06 | `miuix-ui` + `miuix-preference` + `miuix-blur` + `miuix-icons-symbol` |
| compileSdk / targetSdk | 37.2 | Miuix 0.9.5 AAR requires `minCompileSdk=37.2` |
| minSdk | 33 | `miuix-blur` requires minSdk 33 |

## Project structure

```
app/src/main/kotlin/top/yukonga/miuix/demo/
├── MainActivity.kt               # single Activity, edge-to-edge
├── MiuixDemoApp.kt               # theme, blur, predictive back, tab + sub-page navigation
├── DeviceInfoPage.kt             # device info list, settings list, About page
├── StatusCard.kt                 # KSU-style root status card (check / cross watermark)
├── ThemeMode.kt                  # theme mode enum + SharedPreferences
├── AppSettings.kt                # bar-blur & predictive-back toggles
├── AppState.kt                   # process-level device info cache
└── device/DeviceInfoCollector.kt # root command collection + cmdline panel parsing
```

## Gotchas when moving to Miuix 0.9.x

1. **Modules were split.** `top.yukonga.miuix.kmp:miuix-android` stops at 0.8.8; 0.9.x uses `miuix-ui`, `miuix-preference`, `miuix-blur`, `miuix-icons-symbol`.
2. **The old icon artifact is stale.** `miuix-icons` stops at 0.9.5-rc02 and still references the removed `MiuixIcons.Regular`, which crashes with `ClassNotFoundException` on 0.9.5-rc06. Use `miuix-icons-symbol` (`MiuixIcons.Symbol.*`) instead — `toImageVector()` for APIs that require an `ImageVector`, `rememberSymbolPainter()` for `Icon(painter = ...)`.
3. **Blur is pixel-based.** `blur(radiusX: Float)` takes pixels: `24f * LocalDensity.current.density`.
4. **AGP 9 vs. Kotlin plugin.** Without `android.newDsl=false` + `android.builtInKotlin=false`, applying `org.jetbrains.kotlin.android` fails.
5. **Content must scroll under the bars.** Use `contentPadding` for the bottom inset, not `Modifier.padding`, otherwise the backdrop captured under the bar is always empty and the blur is invisible.
6. **`NavigationBar` paints its own background.** Put the blur + translucent color on an outer container and set `NavigationBar(color = Color.Transparent)` so the gesture-inset strip uses the same layer.

## About the device info

The first tab reads system data through root (`su`): OS version, Android version, kernel, build fingerprint, SELinux state, `dtbo` writability, codename, and the active display panel parsed from `/proc/cmdline`:

```
msm_drm.dsi_display0=qcom,mdss_dsi_o10u_42_02_0a_dsc_vid
→ xiaomi o10u 42 02 0a dsc video mode dsi
```

Without root it degrades gracefully ("Root not granted") instead of crashing.

## License

[Apache-2.0](LICENSE) — same as Miuix.

## Credits

- [Miuix](https://github.com/compose-miuix-ui/miuix) — all UI components used here
- [Jetpack Compose](https://developer.android.com/compose) — declarative UI toolkit

---

Made by [@Firef1yfly](https://github.com/Firef1yfly)
