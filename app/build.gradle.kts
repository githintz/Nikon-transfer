// AGP 9 compiles Kotlin itself ("built-in Kotlin"), so no org.jetbrains.kotlin.android plugin.
plugins {
    // Already on the root classpath (see settings.gradle.kts), so no version here.
    id("com.android.application")
}

// CI passes -PversionName=1.2.3 -PversionCode=42 for tagged releases.
val appVersionName = providers.gradleProperty("versionName").orElse("0.1.0-dev").get()
val appVersionCode = providers.gradleProperty("versionCode").map { it.toInt() }.orElse(1).get()

android {
    namespace = "com.githin.nikontransfer"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.githin.nikontransfer"
        minSdk = 29 // WifiNetworkSpecifier
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersionName
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
}

dependencies {
    implementation(project(":ptpip-core"))
}
