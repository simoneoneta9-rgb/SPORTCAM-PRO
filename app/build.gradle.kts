plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "it.sportcampro"
    compileSdk = 35

    defaultConfig {
        applicationId = "it.sportcampro"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation("org.videolan.android:libvlc-all:3.6.1")
    implementation("com.google.zxing:core:3.5.3")
}
