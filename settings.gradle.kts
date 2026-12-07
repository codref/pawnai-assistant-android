pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "pawnai-assistant-android"

include(":skill-sdk")
include(":skill-testkit")
include(":brain")
include(":skills:core")
include(":skills:clock")
include(":skills:timer")
include(":skills:handsfree")
include(":skills:phone")
include(":skills:pawn")
include(":skills:language")
include(":skills:media")
include(":skills:radio")
include(":edge")
include(":phone-bridge")
include(":app")
