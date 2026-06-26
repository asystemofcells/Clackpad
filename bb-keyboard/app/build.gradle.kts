plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.clackpad.ime"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.clackpad.ime"
        minSdk = 28          // Android 9 — covers RedMagic 11 Pro
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0"
    }

    buildFeatures {
        aidl = true          // Shizuku user-service interface
    }

    signingConfigs {
        // Sign every debug build with one committed keystore so installs update
        // in place. Without this, CI generates a fresh debug key each run and the
        // changed signature makes Android reject the update ("App not installed"),
        // forcing an uninstall/reinstall. A debug keystore is not a secret.
        getByName("debug") {
            storeFile = file("clackpad-debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            isDebuggable = true
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    // Shizuku — optional system-pointer control (real trackpad on supported devices)
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    // Phase 5 — on-device AI. All inference runs on-device; nothing is transmitted.
    // Smart Reply (5c) is a classic on-device model that runs on essentially any
    // device. GenAI Rewriting/Proofreading (5b) are backed by Gemini Nano and only
    // activate on supported chipsets (Snapdragon 8 Elite, Dimensity 9400, Exynos
    // 2500); on everything else AiEngine reports unsupported and the UI hides.
    implementation("com.google.mlkit:smart-reply:17.0.4")
    implementation("com.google.mlkit:genai-rewriting:1.0.0-beta1")
    implementation("com.google.mlkit:genai-proofreading:1.0.0-beta1")
    implementation("com.google.guava:guava:33.2.1-android")
}
