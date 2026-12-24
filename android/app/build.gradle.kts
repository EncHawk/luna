plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "app.luna.chess"
    compileSdk = libs.versions.compileSdk.get().toInt()
    // Pinned (A5): packaging strips native libs with this NDK.
    ndkVersion = "27.3.13750724"
    // The Stockfish net ships in the install-time asset pack (spec 2.7). Plain assemble* APKs leave it out.
    assetPacks += ":enginenet"

    defaultConfig {
        applicationId = "app.luna.chess"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 1
        versionName = "0.1.0"
        ndk { abiFilters += "arm64-v8a" }
    }

    buildTypes {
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
    }
    // I2: host tests drive the real :engine stack over :engine's scripted fake engine (FakeUciTransport).
    sourceSets["test"].java.srcDir(project(":engine").file("src/testShared/kotlin"))
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        jniLibs {
            // libstockfish.so is an executable, not a library (spec 2.2 item 5). Extract native libs at
            // install time (manifest extractNativeLibs=true) so it can be exec'd from nativeLibraryDir,
            // and do not re-strip the already stripped executable.
            useLegacyPackaging = true
            keepDebugSymbols += "**/libstockfish.so"
        }
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":core"))
    implementation(project(":coach"))
    // A5 packages libstockfish.so; I2 binds the real EngineAnalysis from :engine.
    implementation(project(":engine"))
    implementation(project(":data"))
    // Runs the Luna model through a bundled llama-server process.
    implementation(project(":llm"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.coroutines.android)
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
