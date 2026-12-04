import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
val npuRequestEmail: String =
    rootProject.file("local.properties").takeIf { it.isFile }
        ?.let { file -> Properties().apply { file.inputStream().use { load(it) } }.getProperty("npu.request.email") }
        .orEmpty()
        .trim()

android {
    namespace = "com.whisperbook.modular"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.whisperbook.modular"
        minSdk = 26
        targetSdk = 36
        versionCode = 200
        versionName = "2.0.0"
        ndk { abiFilters += "arm64-v8a" }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        externalNativeBuild { cmake { cppFlags += "-std=c++17" } }
        // Optional contact address for external hardware-plugin requests, from local.properties.
        buildConfigField("String", "NPU_REQUEST_EMAIL", "\"$npuRequestEmail\"")
    }
    buildTypes {
        debug { applicationIdSuffix = ".debug" }
        release {
            // R8 shrinks and obfuscates; the bundle carries its mapping (BUNDLE-METADATA), which Play reads.
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // The symbol tables of the libraries Gradle strips (see packaging below) go into the bundle, for
            // Play's native crash reports.
            ndk { debugSymbolLevel = "SYMBOL_TABLE" }
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
        aidl = true
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
    ndkVersion = "27.1.12297006"
    // Core APK (ADR 0024): pure MIT/Apache-2.0 runtimes only (no GPL Piper, no proprietary QAIRT).
    // Preserve pinned permissive runtime artifact bytes inside the APK; libwhisperbook_*.so and bridge are stripped.
    packaging {
        jniLibs {
            useLegacyPackaging = true
            keepDebugSymbols += setOf("**/libsherpa-onnx-c-api.so", "**/libonnxruntime.so")
        }
    }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.06.00"))
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.media3:media3-exoplayer:1.9.3")
    implementation("androidx.media3:media3-session:1.9.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    testImplementation("junit:junit:4.13.2")
    // The Android stub jar throws on org.json; JVM unit tests need the real one.
    testImplementation("org.json:json:20231013")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
}
