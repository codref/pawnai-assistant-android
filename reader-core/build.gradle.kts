plugins { alias(libs.plugins.kotlin.jvm) }

kotlin { jvmToolchain(17) }

// Pawn Reader without Android: articles, anchors, pages, pen marks, keys, store and sync (docs/READER.md).
dependencies {
    api(project(":skill-sdk"))
    implementation(libs.commonmark)
    implementation(libs.commonmark.tables)
    implementation(libs.commonmark.strikethrough)
    implementation(libs.commonmark.autolink)
    // XHTML inside EPUB files.
    implementation(libs.jsoup)
    implementation(libs.bouncycastle)
    // The app brings tink-android, which holds the same classes.
    compileOnly(libs.tink.jvm)
    testImplementation(libs.tink.jvm)
    testImplementation(libs.sqlite.jdbc)
    testImplementation(project(":skill-testkit"))
}
