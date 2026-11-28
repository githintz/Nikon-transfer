pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google\\.android.*")
                includeGroupByRegex("com\\.google\\.testing.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google\\.android.*")
                includeGroupByRegex("com\\.google\\.testing.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
    }
}

rootProject.name = "shutterlink"

include(":ptpip-core")
include(":ptpip-cli")
include(":fake-camera")

// The Android app needs an Android SDK. JVM-only environments (e.g. a laptop
// used just for the CLI) can still build and test the protocol modules.
val localProps = java.util.Properties().apply {
    val f = file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val hasAndroidSdk = listOfNotNull(
    localProps.getProperty("sdk.dir"),
    System.getenv("ANDROID_HOME"),
    System.getenv("ANDROID_SDK_ROOT"),
).any { file(it).isDirectory }

if (hasAndroidSdk || providers.gradleProperty("shutterlink.requireApp").isPresent) {
    include(":app")
    // AGP must share the root build classloader with the Kotlin Gradle Plugin (AGP's built-in
    // Kotlin support needs both visible together). It is added here rather than in the root
    // plugins {} block so that SDK-less builds never have to download AGP.
    val agpVersion = Regex("""(?m)^agp\s*=\s*"([^"]+)"""")
        .find(file("gradle/libs.versions.toml").readText())!!.groupValues[1]
    gradle.beforeProject {
        if (this == rootProject) {
            buildscript.repositories.google()
            buildscript.repositories.mavenCentral()
            buildscript.dependencies.add("classpath", "com.android.tools.build:gradle:$agpVersion")
        }
    }
} else {
    logger.lifecycle("No Android SDK found: skipping :app (JVM modules only).")
}
