plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Every GitHub build gets a higher number, so the app can tell when an update is ready.
val runNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
val keystore = file("dawn.keystore")

android {
    namespace = "za.tiaan.dawn"
    compileSdk = 34
    defaultConfig {
        applicationId = "za.tiaan.dawn"
        minSdk = 26
        targetSdk = 34
        versionCode = 100 + runNumber
        versionName = "0.$runNumber"
    }
    signingConfigs {
        create("dawn") {
            storeFile = keystore
            storePassword = System.getenv("DAWN_KEY_PASSWORD") ?: ""
            keyAlias = "dawn"
            keyPassword = System.getenv("DAWN_KEY_PASSWORD") ?: ""
        }
    }
    buildTypes {
        debug { if (keystore.exists()) signingConfig = signingConfigs.getByName("dawn") }
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
