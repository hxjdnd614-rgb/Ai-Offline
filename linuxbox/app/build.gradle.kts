plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.linuxbox"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.linuxbox"
        minSdk = 26
        // targetSdk 28 on purpose: Android 10+ blocks executing files from the
        // app data folder for newer targets, and we need to run proot from there.
        targetSdk = 28
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    // Keep the Linux root filesystem archive as-is inside the APK.
    androidResources {
        noCompress += listOf("gz")
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation("org.apache.commons:commons-compress:1.26.1")
}
