import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.exopdf"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.exopdf"
        minSdk = 26
        targetSdk = 36
        versionCode = 12
        versionName = "0.0.12b"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Play upload key: read from keystore.properties (never committed). Without it, release builds use the debug key.
    val signingFile = rootProject.file("keystore.properties")
    val upload = if (signingFile.exists()) Properties().apply { signingFile.inputStream().use { load(it) } } else null
    if (upload != null) signingConfigs.create("upload") {
        storeFile = file(upload.getProperty("storeFile"))
        storePassword = upload.getProperty("storePassword")
        keyAlias = upload.getProperty("keyAlias")
        keyPassword = upload.getProperty("keyPassword")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Universal: every CPU Android runs on (ARM and x86, 32 and 64-bit), so one APK installs on any phone or tablet.
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86") }
            signingConfig = signingConfigs.findByName("upload") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        buildConfig = true
        compose = true
    }
    packaging {
        resources.excludes += setOf("META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/DEPENDENCIES")
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    // eBooks and comics: 7z and tar (Apache-2.0), LZMA for 7z (public domain), RAR 4 (UnRAR licence, free)
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("org.tukaani:xz:1.10")
    implementation("com.github.junrar:junrar:7.5.5")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.9.0")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}
