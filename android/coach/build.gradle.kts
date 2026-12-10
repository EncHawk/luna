// :coach — pure Kotlin/JVM ports of the desktop chess and coaching logic (spec section 2.1).
// No android.* imports. Drops into the root build with `include(":coach")`; the root build supplies the
// Kotlin Gradle plugin version (for example `kotlin("jvm") version "2.1.20" apply false` or the catalog alias).
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    // Test only (spec 3.8). Fixtures are read with a small in-test JSON reader, so no serialization library is needed yet.
    testImplementation("junit:junit:4.13.2")
}

tasks.test {
    // Parity fixtures exported from the desktop (android/parity, milestone A1).
    systemProperty("luna.parity.dir", layout.projectDirectory.dir("../parity").asFile.absolutePath)
    // Depth-5 perft rows are slow; run them with `-Pluna.slow=true`.
    systemProperty("luna.slow", (project.findProperty("luna.slow") ?: "false").toString())
    maxHeapSize = "768m"
    maxParallelForks = 1
}
