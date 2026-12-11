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

// The Linux files (proot + Alpine root filesystem) are downloaded at build time.
// This makes ANY Gradle build fetch them if they are missing, so an APK can never
// be produced without them. Needs python3 and dpkg-deb on the build machine.
// 32-bit phones: build with  -PlinuxArch=arm
val linuxArch: String = (project.findProperty("linuxArch") as String?) ?: "aarch64"
val fetchLinuxAssets by tasks.registering(Exec::class) {
    val assetsDir = file("src/main/assets")
    // Only proot is required at build time; the app downloads Alpine itself if
    // rootfs.tar.gz is not bundled.
    onlyIf { !File(assetsDir, "bin/proot").exists() }
    workingDir = rootProject.projectDir
    commandLine(
        "python3", "scripts/fetch_assets.py",
        linuxArch, if (linuxArch == "arm") "armv7" else "aarch64"
    )
}
tasks.matching { it.name == "preBuild" }.configureEach {
    dependsOn(fetchLinuxAssets)
}
