import java.util.Properties

// Install-time asset pack `engine_net` (SPEC-ANDROID.md section 2.7, decisions D1 + D6): only
// assets/engine/<net>, cloned from the read-only Stockfish checkout at build time and never committed.
// Play installs it with the app; the code reads it through AssetManager; no INTERNET permission and no
// Play Core library. Plain assembleDebug APKs never contain asset packs, so debug installs stay small and
// developers push the net once with tools/device-engine-smoke.sh (or adb + run-as).
plugins {
    id("com.android.asset-pack")
}

assetPack {
    packName.set("engine_net")
    dynamicDelivery {
        deliveryType.set("install-time")
    }
}

val sfProps = Properties().apply { rootProject.file("engine/stockfish.properties").inputStream().use { load(it) } }
val netFile: String = sfProps.getProperty("net.file")
val stockfishCheckout: String = (findProperty("luna.stockfishCheckout") as String?)
    ?: "${System.getProperty("user.home")}/Documents/SF-engine/stockfish"

// The asset-pack plugin reads the fixed directory src/main/assets, which is git-ignored here.
val cloneEngineNet = tasks.register<Exec>("cloneEngineNet") {
    group = "stockfish"
    description = "APFS-clone $netFile from the read-only checkout into the engine_net pack"
    val src = file("$stockfishCheckout/src/$netFile")
    val dst = file("src/main/assets/engine/$netFile")
    inputs.file(src).withPathSensitivity(PathSensitivity.NONE)
    outputs.file(dst)
    doFirst { dst.parentFile.mkdirs(); dst.delete() }
    // cp -c = clonefile(2): no extra disk on APFS. Then verify the hash against stockfish.properties.
    commandLine(
        "/bin/sh", "-c",
        "cp -c -p \"\$1\" \"\$2\" && [ \"\$(shasum -a 256 \"\$2\" | cut -d ' ' -f 1)\" = \"\$3\" ] " +
            "|| { rm -f \"\$2\"; echo 'engine net hash mismatch' >&2; exit 1; }",
        "clone-net", src.absolutePath, dst.absolutePath, sfProps.getProperty("net.sha256"),
    )
}

tasks.configureEach {
    if (name == "generateAssetPackManifest" || name.startsWith("assetPack")) dependsOn(cloneEngineNet)
}
