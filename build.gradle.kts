// One classpath for every plugin, because the Android and Kotlin plugins must be able to see each other.
// The Android one is skipped with `-PcoreOnly`, so the brain builds without Google's repository.
buildscript {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
    }
    dependencies {
        classpath(libs.gradle.kotlin)
        classpath(libs.gradle.kotlin.serialization)
        classpath(libs.gradle.kotlin.compose)
        if (!providers.gradleProperty("coreOnly").isPresent) classpath(libs.gradle.android)
    }
}
