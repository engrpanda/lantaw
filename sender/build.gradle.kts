import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.lantaw.sender"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.engrpanda.lantaw.phone"
        minSdk = 24
        targetSdk = 35
        versionCode = 8
        versionName = "2.1.0"
    }

    // The release key lives outside the project so it can never be committed.
    // Without it, release builds are left unsigned.
    val signing = file(System.getProperty("user.home") + "/.lantaw/signing.properties")
    if (signing.exists()) {
        val keys = Properties().apply { signing.inputStream().use { load(it) } }
        signingConfigs.create("release") {
            storeFile = file(keys.getProperty("storeFile"))
            storePassword = keys.getProperty("storePassword")
            keyAlias = keys.getProperty("keyAlias")
            keyPassword = keys.getProperty("keyPassword")
        }
        buildTypes.getByName("release").signingConfig = signingConfigs.getByName("release")
    }

    // The drawing view is the same in both apps.
    sourceSets.getByName("main").java.srcDir("../shared-android/kotlin")

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation(project(":core"))
    implementation("io.github.webrtc-sdk:android:125.6422.07")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
}
