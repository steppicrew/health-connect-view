/**
 * Generates the app's baseline profile: the classes and methods its main screens run, which
 * Android then compiles at install instead of hours later in the background. Run on the
 * project emulator, never the owner's phone (the generator installs the release package):
 *
 *     ANDROID_SERIAL=emulator-5600 ./gradlew :app:generateReleaseBaselineProfile
 *
 * The result lands in app/src/release/generated/baselineProfiles and is committed: class
 * and method names only, no data.
 */
plugins {
    alias(libs.plugins.android.test)
    alias(libs.plugins.baselineprofile)
}

android {
    namespace = "de.steppicrew.healthconnectview.baselineprofile"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        minSdk = 28
        targetSdk = 37
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    targetProjectPath = ":app"
}

baselineProfile {
    useConnectedDevices = true
}

dependencies {
    implementation(libs.androidx.junit)
    implementation(libs.uiautomator)
    implementation(libs.benchmark.macro.junit4)
}
