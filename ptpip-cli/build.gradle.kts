import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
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
    implementation(project(":ptpip-core"))
}

application {
    mainClass.set("com.githin.nikontransfer.cli.MainKt")
    applicationName = "shutterlink-cli"
}

// Self-contained jar: java -jar ptpip-cli/build/libs/shutterlink-cli.jar probe 192.168.1.1
tasks.register<Jar>("fatJar") {
    group = "build"
    description = "Builds a runnable jar including all dependencies."
    archiveFileName.set("shutterlink-cli.jar")
    manifest { attributes["Main-Class"] = "com.githin.nikontransfer.cli.MainKt" }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from(sourceSets.main.get().output)
    dependsOn(configurations.runtimeClasspath)
    from({ configurations.runtimeClasspath.get().filter { it.name.endsWith("jar") }.map { zipTree(it) } })
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/versions/9/module-info.class")
}

tasks.named<JavaExec>("run") {
    standardInput = System.`in`
}
