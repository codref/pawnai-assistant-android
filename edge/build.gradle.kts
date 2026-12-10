plugins { alias(libs.plugins.kotlin.jvm) }

kotlin { jvmToolchain(17) }

dependencies {
    api(project(":skill-sdk"))
    api(project(":brain"))
    testImplementation(project(":skill-testkit"))
    testImplementation(project(":skills:clock"))
    testImplementation(project(":skills:timer"))
    testImplementation(project(":skills:core"))
    testImplementation(project(":skills:handsfree"))
    testImplementation(project(":skills:phone"))
    testImplementation(project(":skills:pawn"))
    testImplementation(project(":skills:language"))
    testImplementation(project(":skills:media"))
    testImplementation(project(":skills:radio"))
    testImplementation(project(":skills:recording"))
    testImplementation(project(":skills:places"))
    testImplementation(libs.junit)
    testImplementation(libs.assertj)
    testImplementation(libs.coroutines.test)
}
