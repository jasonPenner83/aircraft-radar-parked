// Road Trip with Ferrostar giving the directions: a test app that installs beside the real one.
// It's a build of its own, so nothing here can touch Road Trip or its updates. Run prepare.sh first:
// it copies Road Trip's source into build/shared and makes the few changes in changes.patch.
plugins {
    id("com.android.application") version "9.2.1"
}

val buildNumber = (findProperty("versionCode") as String?)?.toIntOrNull() ?: 1
val shared = "build/shared"

android {
    namespace = "com.jason.roadtrip"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.jason.roadtrip.ferrostar"
        minSdk = 31
        targetSdk = 36
        versionCode = buildNumber
        versionName = "0.$buildNumber"
        // The Pixel's own kind of processor; Ferrostar also ships code for others.
        ndk { abiFilters += "arm64-v8a" }
    }

    sourceSets {
        getByName("main") {
            manifest.srcFile("$shared/main/AndroidManifest.xml")
            java.directories += "$shared/main/java"
            kotlin.directories += "$shared/main/java"
            res.directories.clear()
            res.directories += "$shared/main/res"
        }
        getByName("test") {
            java.directories += "$shared/test/java"
            kotlin.directories += "$shared/test/java"
        }
    }

    signingConfigs {
        create("stable") {
            storeFile = file("../ci/debug.keystore")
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
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.systemProperty("robolectric.graphicsMode", "NATIVE")
                // Where Ferrostar's library built for this computer is (see README).
                it.systemProperty("jna.library.path", System.getenv("FERROSTAR_LIB") ?: "")
                it.testLogging { showStandardStreams = true }
            }
        }
    }
}

dependencies {
    implementation("com.stadiamaps.ferrostar:core:0.61.0")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")

    implementation("androidx.car.app:app:1.7.0")
    implementation("androidx.car.app:app-projected:1.7.0")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    testImplementation("net.java.dev.jna:jna:5.18.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("androidx.car.app:app-testing:1.7.0")
}
