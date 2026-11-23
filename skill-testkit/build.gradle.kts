plugins { alias(libs.plugins.kotlin.jvm) }

kotlin { jvmToolchain(17) }

dependencies {
    api(project(":skill-sdk"))
    api(libs.junit)
    api(libs.assertj)
    api(libs.coroutines.test)
}
