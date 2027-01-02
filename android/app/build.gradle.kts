import com.google.gms.googleservices.GoogleServicesPlugin.MissingGoogleServicesStrategy
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.google.services)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Stockfish's network (138 MB) ships inside the APK, so installing one file is enough. A Play bundle has a size limit
// for that: build it with -Pluna.playBundle to use the install-time asset pack instead (spec 2.7).
// It is also the build for Google Play: signed with the upload key and without the permissions Play restricts (play/README.md).
val playBundle = providers.gradleProperty("luna.playBundle").isPresent

// Luna's cloud (cloud/README.md): where testers' reviews, analysis and questions go. The token stays out of git.
val localProps = Properties().apply { rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) } }
val onPhone = providers.gradleProperty("luna.onPhone").isPresent
fun cloud(key: String): String = if (onPhone) "" else localProps.getProperty("luna.cloud.$key").orEmpty()

android {
    namespace = "app.luna.chess"
    compileSdk = libs.versions.compileSdk.get().toInt()
    // Pinned (A5): packaging strips native libs with this NDK.
    ndkVersion = "27.3.13750724"
    if (playBundle) assetPacks += ":enginenet"
    else sourceSets["main"].assets.srcDir(project(":enginenet").file("src/main/assets"))
    androidResources { noCompress += "nnue" }

    defaultConfig {
        applicationId = "app.luna.chess"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 23
        versionName = "0.9.5"
        ndk { abiFilters += "arm64-v8a" }
        buildConfigField("String", "CLOUD_ENGINE_URL", "\"${cloud("engineUrl")}\"")
        buildConfigField("String", "CLOUD_LUNA_URL", "\"${cloud("lunaUrl")}\"")
        buildConfigField("String", "CLOUD_TOKEN", "\"${cloud("token")}\"")
        buildConfigField("boolean", "PLAY", "$playBundle")
    }

    signingConfigs {
        if (playBundle) create("upload") {
            storeFile = localProps.getProperty("luna.upload.keystore")?.let(::file)
            storePassword = localProps.getProperty("luna.upload.password")
            keyAlias = "knightly-upload"
            keyPassword = localProps.getProperty("luna.upload.password")
        }
    }
    if (playBundle) sourceSets["release"].manifest.srcFile("src/play/AndroidManifest.xml")

    buildTypes {
        release {
            isMinifyEnabled = false
            // Sideloaded: the machine's debug key, so an update keeps everything the app stored. Play refuses that key.
            signingConfig = signingConfigs[if (playBundle) "upload" else "debug"]
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    // I2: host tests drive the real :engine stack over :engine's scripted fake engine (FakeUciTransport).
    sourceSets["test"].java.srcDir(project(":engine").file("src/testShared/kotlin"))
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true // Robolectric
        unitTests.all { it.maxHeapSize = "1500m"; it.maxParallelForks = 2; it.systemProperty("luna.cloud", "off"); findProperty("luna.testCloud")?.let { on -> it.systemProperty("luna.testCloud", on); it.testLogging.showStandardStreams = true; it.outputs.upToDateWhen { false } }; findProperty("luna.recordTour")?.let { _ -> it.systemProperty("luna.tour", file("src/main/assets/tour").path); it.systemProperty("luna.stockfish", rootProject.file("../data/bin/stockfish").canonicalPath); it.outputs.upToDateWhen { false } }; findProperty("luna.storePictures")?.let { _ -> it.systemProperty("luna.tour", layout.buildDirectory.dir("store-pictures").get().asFile.path); it.systemProperty("luna.tourLive", "on"); it.systemProperty("luna.stockfish", rootProject.file("../data/bin/stockfish").canonicalPath); it.outputs.upToDateWhen { false } }; it.systemProperty("luna.screenshots", layout.buildDirectory.dir("screenshots").get().asFile.path) }
    }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        jniLibs {
            // libstockfish.so and libllama-server*.so are executables, not libraries (spec 2.2 item 5). Extract native libs at
            // install time (manifest extractNativeLibs=true) so it can be exec'd from nativeLibraryDir,
            // and do not re-strip the already stripped executables.
            useLegacyPackaging = true
            keepDebugSymbols += listOf("**/libstockfish.so", "**/libllama-server*.so")
        }
    }
}

kotlin {
    jvmToolchain(17)
}

// google-services.json belongs to the developer's Firebase project and stays out of git. Without it the app builds and
// counts nothing.
googleServices { missingGoogleServicesStrategy = MissingGoogleServicesStrategy.WARN }

if (!playBundle) tasks.configureEach {
    if (name.startsWith("merge") && name.endsWith("Assets") || name.contains("lint", ignoreCase = true)) dependsOn(":enginenet:cloneEngineNet")
}

// The app testers get must not quietly run everything on their phones because a line is missing here.
tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    val unsigned = playBundle && listOf("keystore", "password").any { localProps.getProperty("luna.upload.$it").isNullOrEmpty() }
    doFirst { if (unsigned) throw GradleException("local.properties has no luna.upload settings, so the Play bundle cannot be signed (play/README.md).") }
    val missing = !onPhone && listOf("engineUrl", "lunaUrl", "token").any { cloud(it).isEmpty() }
    doFirst { if (missing) throw GradleException("local.properties has no luna.cloud settings (cloud/README.md). To build an app that runs everything on the phone, pass -Pluna.onPhone.") }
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
    // Counts by itself, without a call from the app. Only at run time, because this Kotlin cannot compile against it: its
    // own events need Kotlin 2.3 or newer first.
    runtimeOnly(platform(libs.firebase.bom))
    runtimeOnly(libs.firebase.analytics)
    debugImplementation(libs.androidx.compose.ui.tooling)

    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
}
