import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.beichen.guider"
    compileSdk = 36
    ndkVersion = "25.1.8937393"

    defaultConfig {
        applicationId = "com.beichen.guider"
        minSdk = 24
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // AUSBC 3.2.x USBMonitor builds a PendingIntent without FLAG_IMMUTABLE.
        // With targetSdk >= 31 that throws IllegalArgumentException while registering the camera,
        // so keep this at 30. Sideload installs are unaffected.
        targetSdk = 30
        val propVersionCode = project.findProperty("appVersionCode")?.toString()?.toIntOrNull()
        val propVersionName = project.findProperty("appVersionName")?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        versionCode = propVersionCode ?: 187
        versionName = propVersionName ?: "0.2.4"
        // 与 tools/cnb/versioning.py 共享。仅在明确放弃覆盖安装、重建两份清单时递增。
        resValue("integer", "update_generation", "0")
        val defaultChannel = if (versionName!!.startsWith("0.") || '-' in versionName!!) "beta" else "stable"
        val channel = providers.gradleProperty("appUpdateChannel").getOrElse(defaultChannel)
        require(channel == "stable" || channel == "beta")
        resValue("string", "update_channel", channel)
        // 仅接受构建时指定的公开 HTTPS 源。未部署时不向任何地址发送数据。
        val feedback = providers.gradleProperty("feedbackOrigin").orNull.orEmpty().trim().trimEnd('/')
        if (feedback.isNotEmpty()) {
            val uri = URI(feedback)
            require(uri.scheme == "https" && uri.host != null && uri.rawUserInfo == null &&
                uri.rawPath.isEmpty() && uri.rawQuery == null && uri.rawFragment == null &&
                (uri.port == -1 || uri.port in 1..65535) && '%' !in feedback) {
                "feedbackOrigin must be a bare HTTPS origin"
            }
        }
        resValue("string", "feedback_origin", feedback)

        // ToupTek 原生 JNI 桥接仅编译 arm64-v8a（与 ZWO ASI SDK 保持一致，避免 x86/x86_64 膨胀）
        externalNativeBuild {
            cmake {
                abiFilters += "arm64-v8a"
                arguments += "-DANDROID_STL=c++_static"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    signingConfigs {
        val ksPath = System.getenv("RELEASE_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
        if (ksPath != null && file(ksPath).exists()) {
            create("release") {
                storeFile = file(ksPath)
                storePassword = System.getenv("RELEASE_KEYSTORE_PASSWORD") ?: ""
                keyAlias = System.getenv("RELEASE_KEY_ALIAS") ?: ""
                keyPassword = System.getenv("RELEASE_KEY_PASSWORD") ?: ""
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
    }

    // 本地设计预览可与正式包并存。仅在 -PdesignPreview=true 时改变 debug 变体。
    if (providers.gradleProperty("designPreview").orNull.toBoolean()) {
        buildTypes.getByName("debug") {
            applicationIdSuffix = ".preview"
            resValue("string", "preview_app_name", "地平线上 · 预览")
        }
        sourceSets.getByName("debug").manifest.srcFile("src/designPreview/AndroidManifest.xml")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = true
        compose = true
    }

    // Keep existing compatibility findings visible in regular lint and release builds.
    // The CI baseline contains only individually reviewed errors, never whole rules.
    if (providers.gradleProperty("ciLintBaseline").isPresent) {
        lint { baseline = file("lint-baseline.xml") }
    }

    packaging {
        resources.excludes += setOf("META-INF/LICENSE*", "META-INF/NOTICE*")
        jniLibs {
            // 压缩打包 .so（显著减小含 libtoupcam.so 后的 APK 下载体积，且完全兼容 targetSdk 30）
            useLegacyPackaging = true
            // 保留 ZWO 依赖的定制 libusb-1.0.so 原始 ELF 节表（避免 strip 破坏符号）
            keepDebugSymbols += "**/libusb-1.0.so"
            // ASTAP 是按 Android 原生库规则打包的独立 PIE 程序，保留原始文件。
            keepDebugSymbols += "**/libastap_cli.so"
        }
    }

    androidResources {
        // Stellarium Web 的 wasm/脚本必须保持原始字节，避免被 aapt 压缩后某些 WebView
        // 在 shouldInterceptRequest 里拿到异常流；同时让 Streaming compile 的 MIME 判断稳定。
        noCompress += listOf("wasm", "js", "css", "html", "json", "dat", "eph", "utf8", "txt", "ttf")
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.fragment:fragment-ktx:1.8.5")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Jetpack Compose (Material 3 modern UI layer)
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // USB serial: CH340 / CP210x / FTDI / CDC-ACM
    implementation("com.github.mik3y:usb-serial-for-android:3.8.1")

    // UVC camera engine: libuvc core (USBMonitor + UVCCamera) directly.
    // libausbc 3.2.3's POM marks libuvc as runtime scope, so it must be declared explicitly
    // to be visible at compile time. AUSBC remains as the carrier of the native libs.
    implementation("com.github.jiangdongguo.AndroidUSBCamera:libausbc:3.2.3")
    implementation("com.github.jiangdongguo.AndroidUSBCamera:libuvc:3.2.3")

    // 主流天文导星相机官方 Android SDK（ZWO ASI / Player One；ToupTek 通过 jniLibs + CMake JNI 接入）
    implementation(files("libs/zwocamera.jar"))
    implementation(files("libs/playerone-camera-sdk-release.aar"))

    // unit tests for the PHD2 algorithm port
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test:runner:1.5.2")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
}

// 3.3.x libnative / libuvc are not published on JitPack (aar 404), and the 3.3.3 core
// expects com.jiangdg.usb.USBMonitor from those missing modules -> pin everything to 3.2.3.
configurations.all {
    resolutionStrategy.force(
        "com.github.jiangdongguo.AndroidUSBCamera:libnative:3.2.3",
        "com.github.jiangdongguo.AndroidUSBCamera:libuvc:3.2.3",
    )
}
