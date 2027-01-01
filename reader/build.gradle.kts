plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.pawnai.reader"
    compileSdk = 37
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "com.pawnai.reader"
        minSdk = 29 // BOOX Note3: Android 10
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    if (findProperty("pawn.bench") == "true") sourceSets.getByName("debug") {
        manifest.srcFile("src/bench/AndroidManifest.xml")
        kotlin.srcDir("src/bench/kotlin")
    }
    buildTypes {
        // Only for looking at the layout with adb: -Ppawn.screenshots=true. A release build never allows it.
        // -Ppawn.bench=true installs beside the real app: PenBench, one page and the pen, no vault.
        debug {
            if (findProperty("pawn.bench") == "true") applicationIdSuffix = ".bench"
            buildConfigField("boolean", "SCREENSHOTS", (findProperty("pawn.screenshots") == "true").toString())
        }
        release {
            buildConfigField("boolean", "SCREENSHOTS", "false")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true }
    packaging { resources { excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/versions/9/OSGI-INF/MANIFEST.MF") } }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":reader-core"))
    implementation(libs.coroutines.android)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.sqlcipher.android)
    implementation(libs.androidx.sqlite)
    implementation(libs.tink.android)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.pdfium.android)
    testImplementation(libs.junit)
    testImplementation(libs.assertj)
}
