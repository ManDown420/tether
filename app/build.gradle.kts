plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.claudesgame.tether"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.claudesgame.tether"
        minSdk = 26
        targetSdk = 35
        versionCode = 20
        versionName = "2.9"
    }
    // One fixed key for every build, so a new version installs over the old one.
    signingConfigs {
        create("shared") {
            storeFile = file("signing.keystore")
            storePassword = "games-signing"
            keyAlias = "games"
            keyPassword = "games-signing"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("shared")
        }
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
