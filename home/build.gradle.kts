plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.home.candy"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.home.candy"
        minSdk = 29
        targetSdk = 35
        versionCode = 47
        versionName = "1.46"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Same key as Internet: needed to read its watch stats (signature permission).
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
