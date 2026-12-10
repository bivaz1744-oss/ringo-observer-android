plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.cuptracker.guard"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.cuptracker.guard"
        minSdk = 26
        targetSdk = 34
        versionCode = 100
        versionName = "1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
