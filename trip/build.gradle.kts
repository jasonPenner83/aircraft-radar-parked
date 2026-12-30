// Road Trip: route weather, fuel and break stops, and a pace meter, as an Android Auto app that
// can be used while driving (Car App Library, navigation category). It runs beside Google Maps.
plugins {
    id("com.android.application")
}

// CI passes -PversionCode=<run number> so every build is newer than the last.
val buildNumber = (findProperty("versionCode") as String?)?.toIntOrNull() ?: 1

android {
    namespace = "com.jason.roadtrip"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.jason.roadtrip"
        minSdk = 31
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
        getByName("debug") { signingConfig = signingConfigs.getByName("stable") }
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("stable")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.systemProperty("robolectric.graphicsMode", "NATIVE")
                it.testLogging { showStandardStreams = true }
            }
        }
    }
}

dependencies {
    implementation("androidx.car.app:app:1.7.0")
    implementation("androidx.car.app:app-projected:1.7.0")
    // In-app updater: installs new builds through Shizuku with a Play Store installer record.
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("androidx.car.app:app-testing:1.7.0")
}
