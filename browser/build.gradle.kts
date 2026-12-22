// Truck Browser: a full-screen web browser on Chrome's engine (Android System WebView), built as an
// Android Auto "parked app". Same recipe as Aircraft Radar: CAR_LAUNCHER filter + appCategory="video".
plugins {
    id("com.android.application")
}

// CI passes -PversionCode=<run number> so every build is newer than the last.
val buildNumber = (findProperty("versionCode") as String?)?.toIntOrNull() ?: 1

android {
    namespace = "com.jason.truckbrowser"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.jason.truckbrowser"
        minSdk = 35 // Android Auto parked apps need Android 15+
        targetSdk = 36
        versionCode = buildNumber
        versionName = "1.$buildNumber"
    }

    signingConfigs {
        create("stable") {
            // The same committed key as Aircraft Radar, so every build installs over the last.
            storeFile = rootProject.file("ci/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("stable")
        }
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("stable")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // In-app updater: installs new builds through Shizuku with a Play Store installer record.
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
