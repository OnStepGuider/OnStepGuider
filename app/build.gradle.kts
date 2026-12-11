plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.beichen.guider"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.beichen.guider"
        minSdk = 24
        // AUSBC 3.2.x USBMonitor builds a PendingIntent without FLAG_IMMUTABLE.
        // With targetSdk >= 31 that throws IllegalArgumentException while registering the camera,
        // so keep this at 30. Sideload installs are unaffected.
        targetSdk = 30
        versionCode = 93
        versionName = "5.9.16"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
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

    packaging {
        resources.excludes += setOf("META-INF/LICENSE*", "META-INF/NOTICE*")
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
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

    // UVC camera engine (AUSBC). libuvc/libnative are pulled in by it.
    implementation("com.github.jiangdongguo.AndroidUSBCamera:libausbc:3.2.3")

    // unit tests for the PHD2 algorithm port
    testImplementation("junit:junit:4.13.2")
}

// 3.3.x libnative / libuvc are not published on JitPack (aar 404), and the 3.3.3 core
// expects com.jiangdg.usb.USBMonitor from those missing modules -> pin everything to 3.2.3.
configurations.all {
    resolutionStrategy.force(
        "com.github.jiangdongguo.AndroidUSBCamera:libnative:3.2.3",
        "com.github.jiangdongguo.AndroidUSBCamera:libuvc:3.2.3",
    )
}
