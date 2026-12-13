# 灯影 DengYing

无广告、无账号、无埋点的本地影视播放器。一套 Kotlin 代码，同时覆盖 Android、iOS 与鸿蒙三端。

A local video player with no ads, no account, and no tracking — one Kotlin codebase across Android, iOS and HarmonyOS.

## 功能

- 无广告、无账号、无埋点，本地播放
- 搜索、详情、播放、收藏、历史、投屏（Android：DLNA + Google Cast）
- 一套代码三端共用：Android 出 APK，iOS 出 framework，鸿蒙出 native 库

## 快速开始

前置：JDK 17+、Android SDK Platform 36 + Build-Tools 36.0.0。

```bash
# Android
./gradlew :app:assembleDebug
```

## 构建

| target | 产物 | 壳 |
|---|---|---|
| `androidTarget` | `app-debug.apk` | `app/`（Activity、ExoPlayer 装配、DLNA / GMS 投屏） |
| `iosArm64` / `iosSimulatorArm64` | `DengYing.framework` | `iosApp/`（SwiftUI + Xcode） |
| `ohosArm64` / `ohosX64` | `libdengyui.so` | `harmony/`（ArkTS + DevEco/hvigor） |

```bash
# 鸿蒙 native 库（先出 .so，再交给 hvigor 打包 HAP）
./gradlew :ui:linkDebugSharedOhosX64      # → ui/build/bin/ohosX64/debugShared/libdengyui.so
./gradlew :ui:linkDebugSharedOhosArm64

# iOS：Windows 上先补 Apple 平台库，再验 klib 级编译
pwsh -File runscript/prepareApplePlatformLibs.ps1
./gradlew :shared:compileKotlinIosArm64 :ui:compileKotlinIosArm64
# framework 链接 / 模拟器 / 真机只能在 macOS：
#   ./gradlew :ui:linkDebugFrameworkIosSimulatorArm64
```

构建用 CPF（毕昇）定制的 Kotlin 发行版（`CPF 2.2.21-1.2.0` + `CMP 1.9.2-1.2.0`），鸿蒙 target 只存在于该发行版中。`settings.gradle.kts` 把 eazytec Nexus 放在最前，只放行 `org.jetbrains.(kotlin|compose|kotlinx|androidx|skiko).*`，避免 mavenCentral 的官方构件盖掉定制版。

### 鸿蒙侧打包

```bash
# 1) 把 .so 放到壳工程 thirdparty，走 CMake 单通道打包
#    （不要放 entry/libs/x86_64/：与 CMake 中间产物重复，hvigor 00306049 拒打）
cp ui/build/bin/ohosX64/debugShared/libdengyui.so harmony/entry/src/main/cpp/thirdparty/

# 2) hvigor 打包（需 DevEco 的 JDK 与 SDK）
export JAVA_HOME="D:/DevEco Studio/jbr"
export DEVECO_SDK_HOME="D:/DevEco Studio/sdk"
"D:/DevEco Studio/tools/hvigor/bin/hvigorw.bat" --mode module \
  -p product=default -p module=entry@default -p buildMode=debug assembleHap --no-daemon
```

`harmony/entry/libs/compose.har` 是社区 CMP-ohos 运行时，不可替换成别的版本。

## 项目结构

```
app/      Android 壳：Activity、ExoPlayer 装配、DLNA / GMS 投屏
backdrop/ 跨平台液态玻璃引擎（Kyant0/AndroidLiquidGlass 2.0.2，Apache-2.0，Android AGSL + iOS/鸿蒙 SkSL）
shared/   跨平台逻辑：core / domain / data / player / platform
ui/       跨平台 Compose UI：pages / components / navigation / theme / viewmodel
iosApp/   iOS 壳工程（Xcode），Run Script 调 :ui:embedAndSignAppleFrameworkForXcode
harmony/  鸿蒙壳工程（DevEco Studio / hvigor），不参与 Gradle 构建
```

依赖方向单向：`app → ui → shared`，`ui → backdrop`。

`local.properties` 不入库。

## 当前状态

当前版本 **1.8.1 / 1000801**（Android / iOS / 鸿蒙三端版本声明一致）。

- **Android**：在 `1.8.0` 高并发下载引擎与全屏投屏基线上，修复跳转进度/切换全屏时的暂停态保留，将编译期直播频道扩充至 **33** 路（含 **12** 路官方广电 HTTPS 流）并新增 2 路大陆直连 HTTPS 点播源（麒麟资源、FreeOK）；2026-12-13 实测 `:shared:jvmTest` 841 例、`:shared:testDebugUnitTest` 206 例、`:ui:testDebugUnitTest` 213 例、`:app:testDebugUnitTest` 58 例（共 **1,318** 例）全绿，`:app:assembleRelease` 成功（固定 `CN=DengYing` 证书签名）；物理真机 vivo V2419A 已完成关 VPN 大陆直连实播验收（33 频道列表、延边卫视 / CCTV+ 1 / 浙江卫视、麒麟资源 / FreeOK 均零错误零崩溃）及 `1.8.1` Release 原地覆盖升级与冷启核验（`289 ms`，DLNA/GMS 真实接收端投屏与 6 小时前台服务配额超时未在本版单独复验）。
  - DLNA 投屏通道：SSDP 发现、设备描述解析、AVTransport 播放控制与状态轮询；与 GMS Cast 由 `CompositeCastController` 合并成一路，协议判定逻辑可离线单测，socket 与 HTTP 留在 `:app`。
- **iOS**：已同步三端 `1.8.1 / 1000801`、暂停态保留及 12 路 HTTPS 直播与 2 路 HTTPS 点播源（21 路明文 HTTP 直播在 iOS 真机受 ATS 策略限制不可播）；Windows 侧经 `prepareApplePlatformLibs.ps1` 验证 `:shared` 与 `:ui` 的 `iosArm64`/`iosSimulatorArm64` klib 编译通过；framework 链接、Xcode 构建、模拟器与真机运行未验证，需 macOS。
- **鸿蒙**：已同步三端 `1.8.1 / 1000801`、`OhosPlayerEngine` 暂停态保留与全部内置源清单；`:ui:linkDebugSharedOhosArm64`（`117,198,144` B）与 `:ui:linkDebugSharedOhosX64`（`112,738,584` B）串行链接通过并经 `llvm-nm` 确认 5 项导出符号完整，经 hvigor 打包 `1.8.1 / 1000801` 未签名 HAP（`66,416,916` B，入口为 `pages/ComposePage`，挂载 `ComposeArkUIViewController` 与共享 `DengYingNavHost`）；模拟器/真机上的页面交互、播放与大文件下载行为仍待 HDC 设备实测验证。
  - **DLNA 投屏通道**（`app/playback/cast/dlna`）：SSDP 发现 + 设备描述解析 + `SetAVTransportURI` / `Play` / `Seek` 下发 + `GetTransportInfo` 每 2 秒轮询状态；与原有 GMS Cast 由 `CompositeCastController` 合并成一路对上。国内电视/投影/机顶盒普遍没有 Cast 认证也不带 Play 服务，此前只走 GMS 的表现是「投屏按钮能点，一台设备都搜不到」。协议判定逻辑放在 `shared/.../cast/dlna`（`Ssdp` / `DlnaDescription` / `DlnaSoap`），可离线单测；socket 与 HTTP 留在 `:app`。**已完成真机联调：vivo V2505A 与电脑端自建 DLNA 渲染器（只验协议、不出画面），同网 10.15.191.0/24 下拉起设备 → SetAVTransportURI → Play → GetTransportInfo 轮询 → Stop 后回手机续播，全链路通过；真实电视 / 盒子 / 投影尚未验证。**
