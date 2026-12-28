import java.util.Properties

plugins {
    id("com.android.application")
    // AGP 9.0+ 内置 Kotlin 支持，不再需要 org.jetbrains.kotlin.android。
    id("org.jetbrains.kotlin.plugin.compose")
}

val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.soul.islandmiddle"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "io.github.yuelingyl.islandmiddle"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "1.1"
    }

    signingConfigs {
        create("release") {
            storeFile = rootProject.file(keystoreProps.getProperty("storeFile", "keystore/island-middle.jks"))
            storePassword = keystoreProps.getProperty("storePassword", "")
            keyAlias = keystoreProps.getProperty("keyAlias", "islandmiddle")
            keyPassword = keystoreProps.getProperty("keyPassword", "")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    // modern Xposed API 的入口声明放在 META-INF/xposed/，必须原样进 APK。
    packaging {
        resources {
            merges += "META-INF/xposed/*"
            excludes += "**"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.2")
    implementation("androidx.activity:activity-compose:1.10.1")

    // 不使用 compose-bom：其固定版本会与 miuix 0.9.5-rc01 的 rich 版本约束
    // （Compose 1.13.0-rc01）冲突。直接声明无版本坐标，由 miuix 约束统一解析。
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")

    // miuix-glass 依赖 miuix-ui / miuix-material / miuix-blur（传递），blur 在 Android 上要求 minSdk 33，
    // minSdk < 33 的宿主必须在 AndroidManifest 里 tools:overrideLibrary 并自行做 isRuntimeShaderSupported 兜底。
    implementation("top.yukonga.miuix.kmp:miuix-ui:0.9.5-rc01")
    implementation("top.yukonga.miuix.kmp:miuix-icons:0.9.5-rc01")
    implementation("top.yukonga.miuix.kmp:miuix-preference:0.9.5-rc01")
    implementation("top.yukonga.miuix.kmp:miuix-blur:0.9.5-rc01")
    implementation("top.yukonga.miuix.kmp:miuix-glass:0.9.5-rc01")
    implementation("androidx.navigationevent:navigationevent-android:1.1.2")
    implementation("androidx.navigationevent:navigationevent-compose-android:1.1.2")

    // libxposed API 102：现代 Xposed API，模块入口不打包 API，运行时由框架提供。
    compileOnly("io.github.libxposed:api:102.0.0")
    // App 端经 XposedService 写 RemotePreferences，SystemUI 侧 Hook 只读。
    implementation("io.github.libxposed:service:102.0.0")

    constraints {
        implementation("org.jetbrains.kotlin:kotlin-stdlib") {
            version { require("2.4.21") }
        }
        implementation("org.jetbrains.kotlin:kotlin-stdlib-jdk7") {
            version { require("2.4.21") }
        }
        implementation("org.jetbrains.kotlin:kotlin-stdlib-jdk8") {
            version { require("2.4.21") }
        }
    }

    debugImplementation("androidx.compose.ui:ui-tooling")
}

// AGP 已升级到 9.5.2，Compose 交回 miuix 0.9.5-rc01 的版本约束（1.13.0-rc01）解析。
// GlassNavigationRail 依赖 1.13 的 TextMeasurer.measure(String, TextStyle) 重载，
// 旧配置的 force 会把 ui-text-android 钉回 1.11.2，导致运行时 NoSuchMethodError。
