// :coach — pure Kotlin/JVM ports of the desktop chess and coaching logic (spec section 2.1). No android.* imports.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    // Fixtures are read with a small in-test JSON reader, so no serialization library is needed yet.
    testImplementation(libs.junit)
}

tasks.test {
    // Parity fixtures exported from the desktop (android/parity, milestone A1).
    systemProperty("luna.parity.dir", layout.projectDirectory.dir("../parity").asFile.absolutePath)
    // Depth-5 perft rows are slow; run them with `-Pluna.slow=true`.
    systemProperty("luna.slow", (project.findProperty("luna.slow") ?: "false").toString())
    maxHeapSize = "768m"
    maxParallelForks = 1
}
