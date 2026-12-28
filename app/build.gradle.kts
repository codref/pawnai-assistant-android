plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.pawnai.assistant"
    compileSdk = 37
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "com.pawnai.assistant"
        minSdk = 33
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    androidResources { noCompress += "onnx" }

    // sideload (main install path): call log + SMS straight from the content providers.
    // play: Play-policy friendly; calls/SMS only as notifications through the notification listener.
    flavorDimensions += "distribution"
    productFlavors {
        create("sideload") { dimension = "distribution"; isDefault = true }
        create("play") { dimension = "distribution" }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    packaging {
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
        // only arm64-v8a/x86_64 ship (abiFilters); sherpa-onnx and onnxruntime-android both carry an x86 libonnxruntime.so
        jniLibs { excludes += setOf("lib/x86/**", "lib/armeabi-v7a/**") }
    }
}

kotlin { jvmToolchain(17) }

dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.assertj)
    implementation(project(":brain"))
    implementation(project(":edge"))
    implementation(project(":skills:core"))
    implementation(project(":skills:clock"))
    implementation(project(":skills:timer"))
    implementation(project(":skills:handsfree"))
    implementation(project(":skills:phone"))
    implementation(project(":skills:pawn"))
    implementation(project(":skills:language"))
    implementation(project(":skills:media"))
    implementation(project(":skills:radio"))
    implementation(project(":skills:recording"))
    implementation(project(":skills:places"))
    implementation(project(":skills:calls"))
    implementation(project(":recorder"))
    implementation(project(":sensors"))
    implementation(project(":phone-bridge"))
    implementation(project(":player"))

    implementation(libs.coroutines.android)
    implementation(libs.onnxruntime.android)
    implementation(libs.litertlm.android)
    // sherpa-onnx (on-device Kokoro voice): fetched by scripts/fetch-voice.sh, not committed
    implementation(files("libs/sherpa-onnx-static-link-onnxruntime-1.13.8.aar"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.work.runtime)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.session)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.osmdroid.android)
    implementation(libs.unifiedpush.connector)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    debugImplementation(libs.compose.ui.tooling)
}
