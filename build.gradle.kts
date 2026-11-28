// Kotlin is declared here so every module (and AGP's built-in Kotlin support)
// shares a single Kotlin Gradle Plugin version. AGP itself is applied only in
// :app so that JVM-only builds never need to resolve it.
plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
}
