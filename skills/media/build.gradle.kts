plugins { alias(libs.plugins.kotlin.jvm) }

kotlin { jvmToolchain(17) }

dependencies {
    api(project(":skill-sdk"))
    testImplementation(project(":skill-testkit"))
    testImplementation(project(":skills:timer"))
    testImplementation(project(":skills:pawn"))
}
