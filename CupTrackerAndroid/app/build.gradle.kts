plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.cuptracker"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.cuptracker"
        minSdk = 26
        targetSdk = 34
        versionCode = 41
        versionName = "4.1"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
