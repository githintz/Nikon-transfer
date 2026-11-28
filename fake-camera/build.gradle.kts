import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-library`
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    // Shares the packet codec with the client so both sides agree on the wire format.
    api(project(":ptpip-core"))
}

application {
    mainClass.set("com.githin.nikontransfer.fakecamera.FakeCameraMainKt")
}
