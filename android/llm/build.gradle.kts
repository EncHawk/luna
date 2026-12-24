import java.security.MessageDigest
import java.util.Properties

// :llm (A8): llama.cpp b8855 behind a small JNI shim (libluna_llm.so), CPU path only (SPEC-ANDROID.md 2.4).
// llama.cpp and ggml are built as static libraries and linked into libluna_llm.so, so the APK carries
// exactly one native library for the narrator. OpenCL (A21) and Hexagon (A22) stay OFF.
// Host-testable logic (UTF-8 assembly, chat formatting, the gate, the prefix cache) avoids android.*
// so `:llm:testDebugUnitTest` runs on the Mac's JVM; unit tests do not depend on the CMake tasks.
plugins {
    // AGP is already on the build classpath (root project), so no version and no extra download.
    id("com.android.library")
    alias(libs.plugins.kotlin.android)
}

val llamaProps = Properties().apply { file("llama.properties").inputStream().use { load(it) } }
fun llamaProp(key: String): String = llamaProps.getProperty(key) ?: error("llm/llama.properties: missing $key")

/** Read-only llama.cpp checkout. Override with -Pluna.llamaCheckout=/path. Never written to. */
val llamaCheckout: String = (findProperty("luna.llamaCheckout") as String?)
    ?: "${System.getProperty("user.home")}/.unsloth/llama.cpp"

/**
 * OpenMP for ggml's CPU backend. OFF by default (NPU-RESEARCH.md; llama.cpp's own Snapdragon preset
 * also builds with GGML_OPENMP=OFF): ggml's own threadpool avoids libomp's spin-wait after each graph,
 * which heats the big cores and competes with Stockfish. -Pluna.llmOpenMp=true builds the ON variant
 * for the A8/A18 tok/s comparison.
 */
val llmOpenMp: Boolean = (findProperty("luna.llmOpenMp") as String?)?.toBoolean() ?: false

/** Copied llama.cpp sources live here; CMake reads only this copy. */
val llamaSrcDir = layout.buildDirectory.dir("llama-src")

android {
    namespace = "app.luna.chess.llm"
    compileSdk = 35
    ndkVersion = llamaProp("ndk.version")

    defaultConfig {
        minSdk = 26
        ndk { abiFilters += "arm64-v8a" }
        consumerProguardFiles("consumer-rules.pro")
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DLUNA_LLAMA_SRC=${llamaSrcDir.get().asFile.absolutePath}",
                    "-DANDROID_STL=c++_static",
                    "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON",
                    // Release code even in debug APKs: a -O0 ggml is 10-50x slower and useless on the phone.
                    "-DCMAKE_BUILD_TYPE=Release",
                    // At most 3 parallel compile/link jobs (shared machine rule).
                    "-DCMAKE_JOB_POOLS=luna_compile=3;luna_link=1",
                    "-DCMAKE_JOB_POOL_COMPILE=luna_compile",
                    "-DCMAKE_JOB_POOL_LINK=luna_link",
                    "-DBUILD_SHARED_LIBS=OFF",
                    "-DLLAMA_BUILD_COMMON=OFF",
                    "-DLLAMA_BUILD_TESTS=OFF",
                    "-DLLAMA_BUILD_TOOLS=OFF",
                    "-DLLAMA_BUILD_EXAMPLES=OFF",
                    "-DLLAMA_BUILD_SERVER=OFF",
                    "-DLLAMA_OPENSSL=OFF",
                    "-DLLAMA_BUILD_NUMBER=${llamaProp("llama.build")}",
                    "-DLLAMA_BUILD_COMMIT=${llamaProp("llama.commit")}",
                    "-DGGML_NATIVE=OFF",
                    "-DGGML_CPU_ARM_ARCH=${llamaProp("cpu.arch")}",
                    "-DGGML_BACKEND_DL=OFF",
                    "-DGGML_LLAMAFILE=OFF",
                    "-DGGML_CPU_KLEIDIAI=OFF",
                    "-DGGML_OPENCL=OFF",
                    "-DGGML_HEXAGON=OFF",
                    "-DGGML_VULKAN=OFF",
                    "-DGGML_OPENMP=${if (llmOpenMp) "ON" else "OFF"}",
                )
                targets += "luna_llm"
            }
        }
    }
    buildTypes {
        // Both build types ship the optimised native code (see CMAKE_BUILD_TYPE above).
        release { isMinifyEnabled = false }
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = llamaProp("cmake.version")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.all {
            // ChatFormatterTest checks the parity fixture when it is present (ao/android/parity).
            // Override with -Pluna.parityDir=/path to check a fixture from another branch.
            it.systemProperty("luna.parityDir", (findProperty("luna.parityDir") as String?) ?: rootProject.file("parity").absolutePath)
        }
    }
}

kotlin {
    jvmToolchain(17)
}

/**
 * Copies the parts of llama.cpp that CMake needs into build/llama-src. Only reads the checkout
 * (Gradle Sync writes into its destination only). Backends we never build are left out.
 * Fails if include/llama.h does not match the b8855 pin.
 */
val syncLlamaSource = tasks.register<Sync>("syncLlamaSource") {
    group = "llm"
    description = "Copy llama.cpp ${llamaProp("llama.commit")} sources (read-only) into the build tree"
    val checkout = file(llamaCheckout)
    val expected = llamaProp("llama.headerSha256")
    doFirst {
        val header = checkout.resolve("include/llama.h")
        require(header.isFile) { "llama.cpp checkout not found at $checkout (set -Pluna.llamaCheckout)" }
        val sha = MessageDigest.getInstance("SHA-256").digest(header.readBytes())
            .joinToString("") { "%02x".format(it) }
        require(sha == expected) {
            "llama.cpp at $checkout is not ${llamaProp("llama.commit")}: include/llama.h sha256 $sha != $expected"
        }
    }
    from(checkout) {
        include("CMakeLists.txt", "LICENSE", "licenses/**", "cmake/**", "include/**", "src/**", "ggml/**")
        // Backends never enabled here. OpenCL and Hexagon stay for A21/A22.
        listOf(
            "blas", "cann", "cuda", "hip", "metal", "musa", "openvino", "rpc", "sycl",
            "virtgpu", "vulkan", "webgpu", "zdnn", "zendnn",
        ).forEach { exclude("ggml/src/ggml-$it/**") }
    }
    into(llamaSrcDir)
}

// CMake must see the copy before it configures or builds.
tasks.configureEach {
    if (name.startsWith("configureCMake") || name.startsWith("buildCMake") ||
        name.startsWith("externalNativeBuild") || name.startsWith("generateJsonModel")
    ) {
        dependsOn(syncLlamaSource)
    }
}

dependencies {
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
