plugins { alias(libs.plugins.kotlin.jvm) }

kotlin { jvmToolchain(17) }

// Session recording, Android-free: chunking, notes, S3 upload and PawnQueue jobs (pawnai-recorder's
// contracts). The app feeds it microphone frames and a chunk encoder.
dependencies {
    api(libs.coroutines.core)
    api(libs.serialization.json)
    implementation(platform(libs.aws.bom))
    implementation(libs.aws.s3)
    implementation(libs.pawn.queue)
    testImplementation(libs.junit)
    testImplementation(libs.assertj)
    testImplementation(libs.coroutines.test)
}
