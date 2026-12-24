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

// The CC0 opening names (vendor/chess-openings, decision D9) and the compact table the app loads.
val openingsTsv = rootDir.resolve("../vendor/chess-openings/openings.tsv")
val openingsTable = layout.projectDirectory.file("src/main/resources/app/luna/chess/coach/openings/openings-table.tsv").asFile

// Regenerate after updating the vendored TSV: ./gradlew :coach:generateOpeningsTable (light, no device).
tasks.register<JavaExec>("generateOpeningsTable") {
    group = "build"
    description = "Replays vendor/chess-openings/openings.tsv into the bundled openings table."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("app.luna.chess.coach.openings.OpeningsTableGenerator")
    args(openingsTsv.absolutePath, openingsTable.absolutePath)
    maxHeapSize = "512m"
}

tasks.test {
    // Parity fixtures exported from the desktop (android/parity, milestone A1).
    systemProperty("luna.parity.dir", layout.projectDirectory.dir("../parity").asFile.absolutePath)
    systemProperty("luna.openings.tsv", openingsTsv.absolutePath)
    // Depth-5 perft rows are slow; run them with `-Pluna.slow=true`.
    systemProperty("luna.slow", (project.findProperty("luna.slow") ?: "false").toString())
    maxHeapSize = "768m"
    maxParallelForks = 1
}
