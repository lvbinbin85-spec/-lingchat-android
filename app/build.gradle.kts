plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.lingchat.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.lingchat.app"
        minSdk = 24
        targetSdk = 35
        versionCode = 15
        versionName = "0.8.6"
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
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
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Standalone native WebRTC API for the planned Cloudflare Realtime SFU transport.
    // Keep this as an isolated dependency spike until Gradle confirms compatibility with LiveKit.
    implementation("io.github.webrtc-sdk:android:150.7871.09")
    implementation("io.livekit:livekit-android:2.28.0")
    implementation("io.livekit:livekit-android-compose-components:2.4.2")
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    implementation("com.google.zxing:core:3.5.4")
    implementation("com.github.k2-fsa:sherpa-onnx:v2.0.1") {
        exclude(group = "com.github.k2-fsa.sherpa-onnx", module = "sherpa-onnx-jvm")
    }
    debugImplementation("androidx.compose.ui:ui-tooling")
}
