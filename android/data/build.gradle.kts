// :data (A9): one SQLite database through the platform SQLiteOpenHelper (no Room), the desktop migrations
// verbatim from assets, and hand-written repositories (SPEC-ANDROID 2.1, row A9).
plugins {
    // AGP is already on the root build classpath (the :app plugin), so no version or plugin marker is needed.
    id("com.android.library")
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "app.luna.chess.data"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.all {
            // The verbatim check compares the assets with the desktop migrations in the repository.
            it.systemProperty("luna.desktop.migrations", rootDir.resolve("../server/db/migrations").absolutePath)
            it.systemProperty("luna.desktop.db", rootDir.resolve("../server/db").absolutePath)
            it.systemProperty("luna.data.assets", projectDir.resolve("src/main/assets").absolutePath)
            it.maxHeapSize = "512m"
        }
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":core"))
    implementation(project(":coach"))
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)

    // Device round trips (SPEC-ANDROID 6: androidx.test is allowed for device tests). Resolved only when the
    // androidTest variant is built, on the phone run.
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.kotlinx.coroutines.test)
}
