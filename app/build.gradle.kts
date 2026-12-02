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
        versionCode = 136
        versionName = "1.8.22"
        ndk { abiFilters += "arm64-v8a" }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        externalNativeBuild { cmake { cppFlags += "-std=c++17" } }
        // The owner's address for NPU model requests, from local.properties; never in the source.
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
    buildFeatures { compose = true; buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
    ndkVersion = "27.1.12297006"
    // Preserve the pinned runtime artifact bytes inside the APK (the app checks the sherpa-onnx and QAIRT
    // libraries against SHA-256 pins here and in Cast). The processors (libwhisperbook_*.so) and the bridge
    // are stripped with the NDK's llvm-strip --strip-unneeded; their symbol tables go into the release
    // bundle, and rune-whisperbook's build_apk.py checks the stripped bytes against the verified bundle.
    packaging { jniLibs { useLegacyPackaging = true; keepDebugSymbols += setOf("**/libsherpa-onnx-c-api.so", "**/libsherpa-onnx-piper.so", "**/libonnxruntime.so", "**/libQnnHtp.so", "**/libQnnSystem.so", "**/libQnnHtpV73Stub.so", "**/libQnnHtpV73Skel.so", "**/libQnnGpu.so") } }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.06.00"))
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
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

// No shipped build may lack a recipient for NPU model requests.
tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    doFirst {
        check(npuRequestEmail.isNotBlank()) {
            "Set npu.request.email in local.properties before building a release."
        }
    }
}
