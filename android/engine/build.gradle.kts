import java.security.MessageDigest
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
/** Profile for profile-guided optimisation; only valid for the pinned commit, NDK and the dotprod build. */
val stockfishProfile = file("stockfish-armv8-dotprod.profdata").takeIf { stockfishArch == "armv8-dotprod" }
val maiaDir = rootProject.file("../models/maia")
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
            it.systemProperty("luna.maiaDir", maiaDir.absolutePath)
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
    stockfishProfile?.let { inputs.file(it) }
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
            *(stockfishProfile?.let { arrayOf("--profile", it.absolutePath) } ?: emptyArray()),
        )
    }
}

/** Maia's networks (GPL-3.0, models/maia/README.md) as assets, checked. Renamed: the asset packager unpacks .gz files. */
abstract class MaiaNets : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY) abstract val nets: ConfigurableFileCollection
    @get:Input abstract val sha256: MapProperty<String, String>
    @get:OutputDirectory abstract val assets: DirectoryProperty

    @TaskAction fun copy() {
        val out = assets.dir("maia").get().asFile.apply { deleteRecursively(); mkdirs() }
        for ((name, hash) in sha256.get()) {
            val net = nets.files.first { it.name == "$name.pb.gz" }
            if (!net.isFile) throw GradleException("Missing $net; models/maia/README.md says where to get it")
            val bytes = net.readBytes()
            val got = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            if (got != hash) throw GradleException("$net has SHA-256 $got, expected $hash")
            out.resolve("$name.net").writeBytes(bytes)
        }
    }
}

val maiaHashes = mapOf(
    "maia-1100" to "e1cf1cd0c96b8a4fa6a275f4b9fd54ed1ffebf9fe44641b9fceded310e9619c4",
    "maia-1300" to "36195f87bf4761834baa0bf87472b18509a7261a9d7d6f1a8443261369a733f2",
    "maia-1500" to "35ab6f20421d59e1df3b17c5a5016947af4c6761368ef84044a9a9c7619a9a00",
    "maia-1700" to "d277eacd792d340a30abb464dc65127254e65cac57abca17facc469889b96478",
    "maia-1900" to "e2f565f42d7cd9f122557e6dc4eb84e5bbaedceda1d404dc485d3611c7c97a12",
)
val maiaNets = tasks.register<MaiaNets>("maiaNets") {
    nets.from(maiaHashes.keys.map { maiaDir.resolve("$it.pb.gz") })
    sha256.set(maiaHashes)
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(maiaNets, MaiaNets::assets)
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
