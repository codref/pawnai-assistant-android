plugins { alias(libs.plugins.kotlin.jvm) }

kotlin { jvmToolchain(17) }

dependencies {
    api(project(":skill-sdk"))
    api(libs.serialization.json)
    api(libs.coroutines.core)
    testImplementation(project(":skill-testkit"))
    testImplementation(libs.junit)
    testImplementation(libs.assertj)
    testImplementation(libs.coroutines.test)
}
