plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

android {
    namespace = "com.example.diagridkeyboard"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.example.diagridkeyboard"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }
}

dependencies { implementation("androidx.core:core-ktx:1.15.0") }
