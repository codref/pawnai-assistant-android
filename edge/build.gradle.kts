plugins { alias(libs.plugins.kotlin.jvm) }

kotlin { jvmToolchain(17) }

dependencies {
    api(project(":skill-sdk"))
    api(project(":brain"))
    testImplementation(project(":skill-testkit"))
    testImplementation(project(":skills:clock"))
    testImplementation(project(":skills:timer"))
    testImplementation(libs.junit)
    testImplementation(libs.assertj)
    testImplementation(libs.coroutines.test)
}
