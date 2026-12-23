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

Android 真机测帧可用 `./gradlew -PdyPerf=true :app:assemblePerf`，产物为 `app/build/outputs/apk/perf/app-perf.apk`。该包关闭调试并使用 release 依赖，沿用 debug 的包名、签名和数据。安装会覆盖调试版，正式版不受影响。需要调试接收器时重新安装 debug 包。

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

当前版本 **1.9.0 / 1000900**（Android / iOS / 鸿蒙三端版本声明一致）。

- **Android**：在 `1.8.4` 基线上新增「灵动光影」动效体系与设置内「灵动光影 / 简约省电」开关（`MotionStyle`），涵盖首页银幕揭幕 / 3D 轮播透视与伸缩胶囊 / 海报环境光融色 / 加载流光扫掠 / 长按预览浮卡（无霓虹环绕）、分类与发现顶部控件外透明与错峰展开、搜索实时源雷达岛与模糊渐清、详情共享元素海报飞入与收藏星屑爆发、在播剧集三柱频谱、「我的」35mm 全息折射门票与顶部紧凑布局；同步完成 120 Hz 渲染优化（`backdrop` 离屏层缓存与单次录制、`BottomDock` / `LiquidSegmentedControl` 静息零冗余模糊、停止离屏空转、窗口优选最高刷新率、新增 `-PdyPerf=true :app:assemblePerf` 测帧变体、跨多页直跳 `scrollToPage` 及移除分类 `Crossfade` 整层合成）。2026-12-23 完成 `:shared:jvmTest` 899 项、`:ui:testDebugUnitTest` 301 项、`:app:testDebugUnitTest` 66 项、`:app:assembleDebug` 与 `:app:assembleRelease`（`BUILD SUCCESSFUL in 1m 17s`）；`app-release.apk` 为 `35,492,777` B，固定 `CN=DengYing` 证书签名，SHA-256 `501DD2697BA036D8BDD09430F3F2DDB81B6E1B302B9667C50E5C2B109073C5C6`；`emulator-5554` 冷启冒烟 `569 ms` 零崩溃（`v1.9.0` Release APK 尚未在 vivo V2419A 物理真机覆装验收）。
- **iOS**：已同步三端 `1.9.0 / 1000900` 与上述跨平台 UI / `backdrop` 优化（21 路明文 HTTP 直播在 iOS 真机受 ATS 策略限制不可播）；`iosArm64` / `iosSimulatorArm64` klib 编译已验证通过；`DengYing-unsigned.ipa` 待 tag 触发 macOS CI 构建上传并经本机脚本同步至 Gitee；framework 链接、Xcode 构建、模拟器与真机运行未验证，需 macOS。
- **鸿蒙**：已同步三端 `1.9.0 / 1000900` 与上述改动；HAP 与 `libdengyui.so` 尚未按 `1.9.0` 重链重打包，现存产物仍是 `1.8.3` 的 `:ui:linkDebugSharedOhosX64`（`113,141,136` B）/ `:ui:linkDebugSharedOhosArm64`（`117,614,472` B）与 `DengYing-1.8.3-unsigned.hap`（`66,657,076` B）（入口为 `pages/ComposePage`，挂载 `ComposeArkUIViewController` 与共享 `DengYingNavHost`）；模拟器/真机上的页面交互、播放与大文件下载行为仍待 HDC 设备实测验证。
  - **DLNA 投屏通道**（`app/playback/cast/dlna`）：SSDP 发现 + 设备描述解析 + `SetAVTransportURI` / `Play` / `Seek` 下发 + `GetTransportInfo` 每 2 秒轮询状态；与原有 GMS Cast 由 `CompositeCastController` 合并成一路对上。国内电视/投影/机顶盒普遍没有 Cast 认证也不带 Play 服务，此前只走 GMS 的表现是「投屏按钮能点，一台设备都搜不到」。协议判定逻辑放在 `shared/.../cast/dlna`（`Ssdp` / `DlnaDescription` / `DlnaSoap`），可离线单测；socket 与 HTTP 留在 `:app`。**已完成真机联调：vivo V2505A 与电脑端自建 DLNA 渲染器（只验协议、不出画面），同网 10.15.191.0/24 下拉起设备 → SetAVTransportURI → Play → GetTransportInfo 轮询 → Stop 后回手机续播，全链路通过；真实电视 / 盒子 / 投影尚未验证。**
