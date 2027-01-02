import java.util.Properties

// :llm runs Luna through llama.cpp's own llama-server, cross-compiled with the NDK and shipped as an
// executable in jniLibs (the same way :engine ships Stockfish), plus the background model download.
// Host-testable classes avoid android.* so `:llm:testDebugUnitTest` runs on the Mac's JVM.
plugins {
    id("com.android.library")
    alias(libs.plugins.kotlin.android)
}

val llamaProps = Properties().apply { file("llama.properties").inputStream().use { load(it) } }
val ndkPinned: String = llamaProps.getProperty("ndk.version")
val cmakePinned: String = llamaProps.getProperty("cmake.version")

/** Read-only llama.cpp checkout. Override with -Pluna.llamaCheckout=/path. Never written to. */
val llamaCheckout: String = (findProperty("luna.llamaCheckout") as String?)
    ?: "${System.getProperty("user.home")}/.unsloth/llama.cpp"
val buildScript = rootProject.file("tools/build-llama-server.sh")
val serverWorkDir = layout.buildDirectory.dir("llama-server")

android {
    namespace = "app.luna.chess.llm"
    compileSdk = libs.versions.compileSdk.get().toInt()
    ndkVersion = ndkPinned

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        ndk { abiFilters += "arm64-v8a" }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.all {
            // Opt-in run against a real server and model on this Mac:
            //   -Pluna.hostLlamaServer=$HOME/.unsloth/llama.cpp/build/bin/llama-server -Pluna.hostModel=/path/to/luna.gguf
            listOf("luna.hostLlamaServer", "luna.hostModel").forEach { key ->
                (findProperty(key) as String?)?.let { v -> it.systemProperty(key, v) }
            }
        }
    }
}

kotlin {
    jvmToolchain(17)
}

/** HEAVY the first time (about 250 C++ files, twice); ninja keeps later runs incremental. */
abstract class BuildLlamaServer : Exec() {
    @get:OutputDirectory
    abstract val jniLibsDir: DirectoryProperty
}

val buildLlamaServer = tasks.register<BuildLlamaServer>("buildLlamaServer") {
    group = "llm"
    description = "Cross-compile llama-server (${llamaProps.getProperty("llama.commit")}) into jniLibs/arm64-v8a"
    val sdk = androidComponents.sdkComponents.sdkDirectory
    inputs.file("llama.properties")
    inputs.file(buildScript)
    inputs.file("$llamaCheckout/include/llama.h").withPathSensitivity(PathSensitivity.NONE)
    jniLibsDir.set(serverWorkDir.map { it.dir("jniLibs") })
    doFirst {
        commandLine(
            "/bin/sh", buildScript.absolutePath,
            "--checkout", llamaCheckout,
            "--work", serverWorkDir.get().asFile.absolutePath,
            "--out", jniLibsDir.get().asFile.absolutePath,
            "--ndk", sdk.get().dir("ndk/$ndkPinned").asFile.absolutePath,
            "--cmake", sdk.get().dir("cmake/$cmakePinned").asFile.absolutePath,
            "--props", file("llama.properties").absolutePath,
            "--jobs", "3",
        )
    }
}

androidComponents {
    onVariants { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(buildLlamaServer, BuildLlamaServer::jniLibsDir)
    }
}

dependencies {
    api(project(":core"))
    implementation(project(":coach"))
    // Only its library-free JSON reader and writer.
    implementation(project(":data"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
