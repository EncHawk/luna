import java.util.Properties

// :engine, native half (A5): official Stockfish cross-compiled with the NDK and shipped as an executable
// named libstockfish.so in jniLibs (SPEC-ANDROID.md section 2.2), plus EngineInstaller and ProcessTransport.
// The host-testable classes avoid android.* so `:engine:testDebugUnitTest` runs on the Mac's JVM.
plugins {
    // AGP is already on the build classpath (root project), so no version and no extra download.
    id("com.android.library")
    alias(libs.plugins.kotlin.android)
}

val sfProps = Properties().apply { file("stockfish.properties").inputStream().use { load(it) } }
val ndkPinned: String = sfProps.getProperty("ndk.version")

/** Read-only official checkout. Override with -Pluna.stockfishCheckout=/path. */
val stockfishCheckout: String = (findProperty("luna.stockfishCheckout") as String?)
    ?: "${System.getProperty("user.home")}/Documents/SF-engine/stockfish"
/** armv8-dotprod (spec 2.2 / D4). */
val stockfishArch: String = (findProperty("luna.stockfishArch") as String?) ?: "armv8-dotprod"
val buildScript = rootProject.file("tools/build-stockfish.sh")
val sfWorkDir = layout.buildDirectory.dir("stockfish")

android {
    namespace = "app.luna.chess.engine"
    compileSdk = libs.versions.compileSdk.get().toInt()
    ndkVersion = ndkPinned

    defaultConfig {
        // Matches :app. The executable itself targets API 29 (Stockfish's NDK clang wrapper).
        minSdk = libs.versions.minSdk.get().toInt()
        ndk { abiFilters += "arm64-v8a" }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // The scripted fake engine is shared with :app's host tests (I2) without shipping it in main.
    sourceSets["test"].java.srcDir("src/testShared/kotlin")
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.all {
            it.systemProperty("luna.stockfishProps", file("stockfish.properties").absolutePath)
            // Desktop parity fixtures (A1): parity/uci/*.json.
            it.systemProperty("luna.parity.dir", rootProject.file("parity").absolutePath)
            // Opt-in smoke test against a host (macOS) Stockfish binary, run read-only:
            //   ./gradlew :engine:testDebugUnitTest -Pluna.hostStockfish=/path/to/stockfish
            (findProperty("luna.hostStockfish") as String?)?.let { p -> it.systemProperty("luna.hostStockfish", p) }
        }
    }
}

kotlin {
    jvmToolchain(17)
}

/**
 * Copies the checkout into build/stockfish/sf-src (rsync + APFS clone of the net). Never writes to the checkout.
 * Cheap (about 0.2 s), so it always runs; rsync keeps mtimes, so unchanged sources keep buildStockfish up to date.
 */
val syncStockfishSource = tasks.register<Exec>("syncStockfishSource") {
    group = "stockfish"
    description = "Copy official Stockfish sources and the net into the build tree"
    outputs.upToDateWhen { false }
    commandLine(
        "/bin/sh", buildScript.absolutePath, "--step", "sync",
        "--checkout", stockfishCheckout,
        "--work", sfWorkDir.get().asFile.absolutePath,
        "--props", file("stockfish.properties").absolutePath,
    )
}

/** HEAVY: make -j3 build + strip with NDK clang. Up to date when sources and flags are unchanged. */
abstract class BuildStockfish : Exec() {
    @get:OutputDirectory
    abstract val jniLibsDir: DirectoryProperty
}

val buildStockfish = tasks.register<BuildStockfish>("buildStockfish") {
    group = "stockfish"
    description = "Cross-compile Stockfish ($stockfishArch, NDK $ndkPinned) into jniLibs/arm64-v8a/libstockfish.so"
    dependsOn(syncStockfishSource)
    val ndkDir = androidComponents.sdkComponents.sdkDirectory.map { it.dir("ndk/$ndkPinned") }
    // The copied sources, minus what make writes into the tree.
    inputs.files(
        fileTree(sfWorkDir.map { it.dir("sf-src") }) {
            exclude("**/*.o", "**/*.d", "**/.*.cmd", "src/stockfish", "src/temp_builds/**", "**/*.lto.o")
        },
    ).withPropertyName("sfSrc").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file("stockfish.properties")
    inputs.property("arch", stockfishArch)
    inputs.property("ndk", ndkPinned)
    inputs.file(buildScript)
    jniLibsDir.set(sfWorkDir.map { it.dir("jniLibs") })
    outputs.file(sfWorkDir.map { it.file("stockfish-build.txt") })
    doFirst {
        commandLine(
            "/bin/sh", buildScript.absolutePath, "--step", "build",
            "--checkout", stockfishCheckout,
            "--work", sfWorkDir.get().asFile.absolutePath,
            "--out", jniLibsDir.get().asFile.absolutePath,
            "--ndk", ndkDir.get().asFile.absolutePath,
            "--props", file("stockfish.properties").absolutePath,
            "--arch", stockfishArch,
            "--jobs", "3",
        )
    }
}

androidComponents {
    onVariants { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(buildStockfish, BuildStockfish::jniLibsDir)
    }
}

dependencies {
    // Spec 2.1: :engine imports :core (EngineAnalysis) and :coach (rules core for canonical FENs and SAN).
    api(project(":core"))
    implementation(project(":coach"))
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
