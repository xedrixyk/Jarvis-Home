plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.jarvis.home"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.jarvis.home"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    signingConfigs {
        getByName("debug") {
            // A fixed key file checked into the project, instead of the one
            // each computer/CI run would normally generate on its own. If
            // every build used a different key, installing a new build
            // would always fail with "package conflicts with an existing
            // package" - Android treats a different key as a different,
            // untrusted app. Fine for an app you and your dad install
            // yourselves - just not for the Play Store.
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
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
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.1")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // Lets the app speak the ADB protocol directly to the TV over WiFi, the
    // same way Android Studio or the adb command does, no install needed.
    // Unlike the library this replaced, this one understands modern
    // "Wireless debugging" (the encrypted pairing flow newer TVs use).
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")

    // Wireless debugging is TLS-encrypted; Conscrypt guarantees that works
    // no matter which Android version the phone itself is running.
    implementation("org.conscrypt:conscrypt-android:2.5.3")

    // Used to generate the one-time "identity" (a key pair + certificate)
    // the TV remembers after pairing, so it trusts this phone from then on.
    // This exposes Android's own built-in certificate-building code (which
    // apps can't normally reach directly) instead of pulling in a separate
    // crypto library - the crypto library tried first here (Bouncy Castle)
    // crashed the app because two of its own pieces didn't agree with each
    // other on this phone.
    implementation("com.github.MuntashirAkon:sun-security-android:1.0")
}
