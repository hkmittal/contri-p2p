// Versions match what the local Gradle cache already holds, so the project builds offline:
// AGP 8.11.1 + Kotlin 1.9.22 + Compose compiler 1.5.8. Bump them together.
buildscript {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
    dependencies {
        classpath("com.android.tools.build:gradle:8.11.1")
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:1.9.22")
    }
}
