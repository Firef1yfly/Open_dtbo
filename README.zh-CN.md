# Miuix Sample

[English](README.md) | **简体中文**

用 [Miuix](https://github.com/compose-miuix-ui/miuix) 构建的示例 Android 应用 —— 一份可运行、可直接照抄的 HyperOS 风格 Compose UI 入门工程。

![设备信息](docs/status-card-granted.png)
![设置页](docs/settings-095.png)
![关于页](docs/about-page.png)

## 为什么做这个示例

多数 UI 库只给文档和截图，而开发者真正需要的是一个小而完整的工程，能看清这些东西怎么串起来：主题 + 导航 + 设置项 + 模糊 + 返回处理，而不是一百个文件的架构。

这个仓库就是这种工程：一个 Activity、几个源文件，每个界面几分钟就能读完。

## 演示了什么

| 能力 | Miuix / AndroidX API | 代码位置 |
| --- | --- | --- |
| HyperOS 风格顶栏 | `SmallTopAppBar` | `MiuixDemoApp.kt` |
| 底部导航栏 | `NavigationBar` / `NavigationBarItem` | `MiuixDemoApp.kt` |
| 设置项 | `SwitchPreference` / `OverlayDropdownPreference` / `ArrowPreference` / `BasicComponent` | `DeviceInfoPage.kt` |
| 卡片与分组标题 | `Card` / `SmallTitle` | `DeviceInfoPage.kt` |
| 浅色 / 深色 / 跟随系统 | `ThemeController` + `ColorSchemeMode` | `MiuixDemoApp.kt`、`ThemeMode.kt` |
| 顶栏与底栏毛玻璃 | `rememberLayerBackdrop` + `Modifier.drawBackdrop { blur(...) }` | `MiuixDemoApp.kt` |
| 可变字重图标 | `MiuixIcons.Symbol.*`、`toImageVector()`、`rememberSymbolPainter()` | `MiuixDemoApp.kt`、`StatusCard.kt` |
| 预测性返回手势 | `PredictiveBackHandler` + `android:enableOnBackInvokedCallback` | `MiuixDemoApp.kt`、`AndroidManifest.xml` |
| 用 root 读取设备信息 | `su` + 解析 `/proc/cmdline` | `device/DeviceInfoCollector.kt` |
| 进程级缓存 | 一次采集，切页复用 | `AppState.kt` |

二级页面（关于页）会隐藏底栏并在顶栏显示返回箭头，见 `SubPage` 枚举。

## 环境要求

- JDK 17+（开发与验证使用 JDK 21）
- Android SDK **37.2**（`compileSdk = 37`、`compileSdkMinor = 2`）
- Gradle **9.8+**

## 构建

```bash
git clone https://github.com/Firef1yfly/miuix-sample.git
cd miuix-sample

# 指向你的 SDK
echo "sdk.dir=$HOME/Android/Sdk" > local.properties

gradle assembleDebug           # 或先 gradle wrapper，再 ./gradlew assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

仓库没有提交 Gradle wrapper 的 jar，执行一次 `gradle wrapper --gradle-version 9.8.1` 即可生成。

## 版本矩阵（2026-12）

| 组件 | 版本 | 说明 |
| --- | --- | --- |
| AGP | 9.4.1 | 需 `android.newDsl=false` + `android.builtInKotlin=false` 才能继续用独立 Kotlin 插件 |
| Kotlin | 2.5.0 | 与 Miuix 0.9.5 的 `kotlin-stdlib` 一致 |
| Compose BOM | 2026.12.00 | 对应 Compose 1.13.1 |
| Miuix | 0.9.5-rc06 | `miuix-ui` + `miuix-preference` + `miuix-blur` + `miuix-icons-symbol` |
| compileSdk / targetSdk | 37.2 | Miuix 0.9.5 的 AAR 要求 `minCompileSdk=37.2` |
| minSdk | 33 | `miuix-blur` 要求 minSdk 33 |

## 目录结构

```
app/src/main/kotlin/top/yukonga/miuix/demo/
├── MainActivity.kt               # 单 Activity，edge-to-edge
├── MiuixDemoApp.kt               # 主题、模糊、预测性返回、Tab 与二级页面导航
├── DeviceInfoPage.kt             # 设备信息页、设置页、关于页
├── StatusCard.kt                 # KSU 风格 Root 状态卡（勾/叉水印）
├── ThemeMode.kt                  # 主题模式枚举 + 持久化
├── AppSettings.kt                # 毛玻璃与预测性返回开关
├── AppState.kt                   # 设备信息进程级缓存
└── device/DeviceInfoCollector.kt # root 命令采集 + cmdline 面板解析
```

## 迁移到 Miuix 0.9.x 的几个坑

1. **模块拆分了。** `top.yukonga.miuix.kmp:miuix-android` 只出到 0.8.8；0.9.x 要分别用 `miuix-ui`、`miuix-preference`、`miuix-blur`、`miuix-icons-symbol`。
2. **旧图标库已过期。** `miuix-icons` 停在 0.9.5-rc02，且仍引用已被删除的 `MiuixIcons.Regular`，在 0.9.5-rc06 上运行会 `ClassNotFoundException`。请改用 `miuix-icons-symbol`（`MiuixIcons.Symbol.*`）：需要 `ImageVector` 的 API 用 `toImageVector()`，`Icon(painter = ...)` 用 `rememberSymbolPainter()`。
3. **模糊半径是像素。** `blur(radiusX: Float)` 传的是 px：`24f * LocalDensity.current.density`。
4. **AGP 9 与 Kotlin 插件冲突。** 不加 `android.newDsl=false` + `android.builtInKotlin=false` 时，应用 `org.jetbrains.kotlin.android` 会直接失败。
5. **内容必须能滚到栏下面。** 底部 inset 用 `contentPadding`，不要用 `Modifier.padding`，否则栏后面永远没有内容，模糊就看不出来。
6. **`NavigationBar` 自带背景。** 把模糊和半透明底色放到外层容器，并设 `NavigationBar(color = Color.Transparent)`，手势条区域才会和图标行用同一层。

## 关于设备信息

第一个标签页通过 root（`su`）读取系统数据：系统版本、安卓版本、内核、系统指纹、SELinux 状态、`dtbo` 可写性、设备代号，以及从 `/proc/cmdline` 解析出的活跃面板：

```
msm_drm.dsi_display0=qcom,mdss_dsi_o10u_42_02_0a_dsc_vid
→ xiaomi o10u 42 02 0a dsc video mode dsi
```

没有 root 时会降级显示「Root 未授权」，不会崩溃。

## 开源协议

[Apache-2.0](LICENSE)，与 Miuix 保持一致。

## 致谢

- [Miuix](https://github.com/compose-miuix-ui/miuix) —— 本示例使用的全部 UI 组件
- [Jetpack Compose](https://developer.android.com/compose) —— 声明式 UI 工具包

---

作者：[@Firef1yfly](https://github.com/Firef1yfly)
