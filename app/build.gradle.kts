// AGP 9 compiles Kotlin itself ("built-in Kotlin"), so no org.jetbrains.kotlin.android plugin.
plugins {
    // Already on the root classpath (see settings.gradle.kts), so no version here.
    id("com.android.application")
    alias(libs.plugins.kotlin.compose)
}

// CI passes -PversionName=1.2.3 -PversionCode=42.
val appVersionName = providers.gradleProperty("versionName").orElse("0.1.0-dev").get()
val appVersionCode = providers.gradleProperty("versionCode").map { it.toInt() }.orElse(1).get()

android {
    namespace = "com.githin.nikontransfer"
    // Current Compose (BOM 2026.11) needs the 37.1+ minor SDK; 37.2 is the latest.
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "com.githin.nikontransfer"
        minSdk = 29 // WifiNetworkSpecifier
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersionName
    }

    signingConfigs {
        // A fixed, committed debug key (standard "android" passwords, not a secret) so that every
        // CI dev build is signed the same way and installs over the previous one.
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(project(":ptpip-core"))

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
