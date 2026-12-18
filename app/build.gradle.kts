// Aircraft Radar: a live radar of the aircraft around you, built as an Android Auto "parked app"
// (a normal phone activity that Android Auto 18.3+ shows full screen on the car while parked).
// Same setup as Parked Video: CAR_LAUNCHER filter + appCategory="video".
plugins {
    id("com.android.application")
}

// CI passes -PversionCode=<run number> so every build is newer than the last.
val buildNumber = (findProperty("versionCode") as String?)?.toIntOrNull() ?: 1

android {
    namespace = "com.jason.aircraftradar"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.jason.aircraftradar"
        minSdk = 35 // Android Auto parked apps need Android 15+
        targetSdk = 36
        versionCode = buildNumber
        versionName = "1.$buildNumber"
    }

    signingConfigs {
        create("stable") {
            // One committed key (the same one Nuvio Auto uses), so every build installs over the
            // last without uninstalling. Never let CI sign with a throwaway key.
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
