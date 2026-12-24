<h1 align="center">灯影 · DengYing</h1>

<p align="center">专注观影本身的跨平台影视播放器。</p>

<p align="center">无广告 · 无账号 · 无埋点<br/>Android · iOS · HarmonyOS</p>

---

## 项目介绍

灯影是一款以本地播放体验为核心的影视播放器。简洁的操作、统一的播放与收藏体验，以及细腻的界面动效，让用户把注意力放在内容上。项目使用 Kotlin Multiplatform 与 Compose Multiplatform 构建。

## 核心功能

- 本地播放：无广告、无账号、无埋点。
- 影视浏览：搜索、详情、收藏、播放历史。
- 投屏：Android 支持 DLNA 与 Google Cast；设备兼容性以实际测试为准。
- 界面：液态玻璃组件、动效与简约省电模式。
- 共享核心：Android、iOS、鸿蒙复用业务与 UI，平台能力独立适配。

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

当前 README 基线为 1.9.0 / 1000900。

| 平台 | 实现与验证状态 |
|---|---|
| Android | 支持本地播放器与三端共享 UI，已有 1.9.0 构建和单元测试记录；正式版真机覆装仍需验收。DLNA 协议已进行设备联调，真实电视及投影兼容性待验证。 |
| iOS | 共享代码已完成设备与模拟器 KLIB 编译验证；framework 链接、Xcode 构建和真机运行需 macOS 环境继续验证。 |
| HarmonyOS | 存在可编译的平台壳及共享 UI；当前 1.9.0 的 HAP 和 native 库仍需重新打包、签名及真机验收。 |

发布文件与版本说明以 [Releases](https://github.com/xiao-hans/DengYing/releases) 为准。请注意系统、设备及媒体来源的兼容性。

## 第三方许可

`backdrop/` 源自 Kyant0/AndroidLiquidGlass 2.0.2，采用 Apache-2.0，见 [backdrop/LICENSE](backdrop/LICENSE)。
