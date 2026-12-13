# Open DTBO

在已 Root 的 Android 设备上查看、调整并重新打包 DTBO 分区的工具。使用 Kotlin、Jetpack Compose 与 [Miuix](https://github.com/miuix-kotlin-multiplatform/miuix) 构建，界面为 HyperOS 风格。

> **风险提示**：读取 DTBO 与刷入镜像都需要 Root 权限。刷入属于系统级写操作，错误的面板参数可能导致黑屏、花屏或无法开机。请先确认设备有可用的救砖手段（fastboot / 9008），并保留刷入前的备份。

## 功能

- **设备信息**：系统版本、硬件信息、Root 状态一览。
- **屏幕**：当前活跃面板、分辨率与刷新率。
- **刷新率管理**：读取活跃面板的 DFPS 档位、最高刷新率与面板时钟频率；点击条目弹窗修改，DFPS 档位可增删；改动只在内存中暂存，打包时才写入镜像。
- **DTBO 分区**：首次启动征得同意后用 Root 将 dtbo 分区读取到应用缓存并解析；可随时重新读取、打包修改后的镜像、刷入分区（3 秒倒计时强确认，刷入前尝试备份当前分区到应用私有目录）。
- **dtbo 解包**：展示镜像版本、分区表项，并对镜像做 AVB 校验（流式计算摘要）。
- **设置**：外观（跟随系统 / 浅色 / 深色）、顶栏与底栏毛玻璃、预测性返回手势、关于页。

## 环境要求

- Android 13（API 33）及以上。
- 设备已 Root，`su` 可用。
- 面板参数仅针对高通平台 `qcom,mdss-dsi-*` 属性；其他平台会读不到可调项。

## 构建

依赖：JDK 21、Android SDK 37（compileSdk 37，Build Tools 37）、Gradle 9.8.1。

```bash
# 配置 Android SDK 路径
echo "sdk.dir=/path/to/android-sdk" > local.properties

# 单元测试 + Debug APK
./gradlew testDebugUnitTest assembleDebug
```

产物：`app/build/outputs/apk/debug/app-debug.apk`。

## 使用流程

1. 安装 APK 并启动，允许应用获取 Root 权限；首次启动会询问是否读取 dtbo 分区。
2. 在「DTBO 分区」页查看分区信息，必要时重新读取。
3. 在「屏幕 → 刷新率管理」里修改 DFPS 档位、最高刷新率或面板时钟频率。
4. 回到「DTBO 分区」页执行「打包 dtbo 镜像」，生成修改后的镜像。
5. 确认无误后「刷入」，倒计时结束后才会真正写入分区。刷入前应用会尝试把当前分区备份到应用私有目录。

> AVB 校验说明：只有未签名（或已解锁、不含 AVB 签名）的镜像才能重算摘要；带签名的镜像无法伪造摘要，打包结果会明确提示。

## 许可

[Apache-2.0](LICENSE)
