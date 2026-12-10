import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.library)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
}

/**
 * 本地液态玻璃光学引擎模块 —— 源自 Kyant0/AndroidLiquidGlass 2.0.2（Apache-2.0）。
 *
 * 为什么以本地 KMP 模块而非 Maven 坐标引入：
 * - Maven Central 上的 `io.github.kyant0:backdrop:2.0.2` 由 Kotlin 2.4.21 + Compose 1.13.0 编译，
 *   且不包含 `ohosArm64` / `ohosX64` 变体；本工程锁定 CPF 毕昇 Kotlin 2.2.21-1.2.0 + CMP 1.9.2-1.2.0。
 * - 将 Apache-2.0 源码纳入本模块后，Android（AGSL）与 iOS / 鸿蒙（Skiko SkSL）三端共享同一套
 *   `drawBackdrop` / `layerBackdrop` / `lens` / `blur` / `vibrancy` / `Highlight` / `Shadow` API。
 */
kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    androidTarget {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }

    iosArm64()
    iosSimulatorArm64()
    ohosArm64()
    ohosX64()

    sourceSets {
        commonMain.dependencies {
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.ui)
        }

        val skikoMain by creating {
            dependsOn(commonMain.get())
        }

        val iosMain by creating {
            dependsOn(skikoMain)
        }
        iosArm64Main.get().dependsOn(iosMain)
        iosSimulatorArm64Main.get().dependsOn(iosMain)

        val ohosMain by creating {
            dependsOn(skikoMain)
        }
        ohosArm64Main.get().dependsOn(ohosMain)
        ohosX64Main.get().dependsOn(ohosMain)
    }
}

android {
    namespace = "com.kyant.backdrop"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = false
    }
}
