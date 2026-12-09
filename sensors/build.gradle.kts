plugins { alias(libs.plugins.kotlin.jvm) }

kotlin { jvmToolchain(17) }

// Sensor recording, Android-free: the sample model, motion classification, the GPS sampling policy and
// geometry. The app feeds it location fixes and accelerometer windows and stores the samples.
dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.assertj)
}
