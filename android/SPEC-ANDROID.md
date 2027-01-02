# Talking Stockfish for Android: Spec

> **2026-12-24:** the app now runs Luna through `llama-server` and uses the internet for the model download and game import. Where this document describes the template/hybrid narrator, JNI llama.cpp or "no INTERNET", it is history; see [README](README.md).

Dec 10, 2026 · planning document for the native Android port of luna. Nothing in this file has been built or measured yet.

## 0. Summary

The Android app does what the desktop app does, with no server and no cloud: Stockfish and deterministic Kotlin code produce every chess fact, and a small local model only words them. The engine is still the brain, the LLM is still the mouth, and the verifier still sits between them.

| Decision | Choice |
| --- | --- |
| Ownership | **luna-14 (branch `ao/android/ui`) owns A0 (Gradle/Compose skeleton, JDK install) and every screen**, in modules `:app` (Compose UI + navigation) and `:core` (pure-Kotlin domain interfaces with fake implementations). This spec plans the native and port work as new modules behind those interfaces |
| Package | `app.luna.chess` (sub-packages `.core`, `.coach`, `.engine`, `.llm`, `.data`) |
| Language / UI | Kotlin, Jetpack Compose, Material 3, single activity. Bottom bar (Analyze, Games → Review, Learn/Socratic, Train, Play) plus a top app bar whose settings gear opens Settings from anywhere. Lichess-mobile-style layout ideas only, with no copied code, assets or branding |
| Settled | JDK 17 via `brew install openjdk@17` and Gradle's AndroidX/Compose/Kotlin downloads are **approved** (done by the A0 worker). Testing runs on the user's own arm64 phone over USB with `adb` (a **OnePlus with a Snapdragon SoC**; A19 reads the exact SoC over adb). **No emulator** |
| SDK levels | **`minSdk 30`, `compileSdk 36`, `targetSdk 36`** (settled, D22). Play has required target 36 for new apps and updates since 2026-08-31; API 30 is the first level whose system SQLite (3.28) runs the verbatim desktop UPSERT/window-function SQL; the Stockfish NDK build targets API 29 anyway. Platforms 35 and 36 are installed; AGP must support compileSdk 36 |
| ABI | `arm64-v8a` only for now |
| Engine | Official Stockfish built **unmodified** with NDK 27.3 as `ARCH=armv8-dotprod` + `NNUE_EMBEDDING_OFF` (D14; a plain `armv8` binary later if needed), shipped as `libstockfish.so` (an executable), started as a child process and driven over UCI. **CPU only** (D13) |
| NNUE net | Built with `EXTRACXXFLAGS=-DNNUE_EMBEDDING_OFF`. The default net `nn-6abd563d6cfa.nnue` (138,360,528 bytes) ships as a separate file, checked by its SHA-256 prefix. **On Play it ships in an install-time asset pack** (2.7) |
| LLM | llama.cpp **b8855** (local copy, supports `lfm2`) built through CMake into a JNI library. Tokens stream into a Kotlin `Flow` |
| Default model | `LFM2.5-350M-Q4_K_M.gguf` (229,312,224 bytes), **never bundled**: the user imports it through the file picker. Q4_K_M for CPU and GPU; a second, user-imported **Q4_0** file only for the optional NPU path (D18, 2.4.1). The app never downloads models. Narrator defaults to `hybrid` |
| Accelerators | **All optional.** The narrator tries `HTP` (Hexagon NPU) → `OPENCL` (Adreno GPU) → `CPU` → `TEMPLATE`, keeping the first backend that passes a golden probe (2.4.1). The app must run well on **any** arm64 phone (Snapdragon, Tensor, Dimensity, Exynos); non-Snapdragon phones simply start at `CPU`. Only system libraries are `dlopen`ed; no Qualcomm/vendor libraries are bundled (D17) |
| Fallback | Template mode (code-written text) whenever the model is missing, RAM is short, the CPU lacks dotprod, or loading fails |
| Network | **No `INTERNET` permission in v1 (settled, D6).** Games arrive by paste, file picker or the Android share sheet (including PGN shared from the Lichess and chess.com apps). The model is imported from a file. The net arrives with the app install |
| Third-party code | Only AndroidX, Compose, kotlinx-coroutines and kotlinx-serialization at runtime. Stockfish and llama.cpp are native builds, not Kotlin dependencies |
| Parity | Desktop TypeScript is the reference. A one-time export writes recorded inputs and expected outputs to JSON, and Kotlin tests on the host JVM must match them |
| Distribution | **GPLv3, aiming for the Google Play Store (settled, D1).** Android App Bundle with the net in an install-time asset pack. 16 KB page-aligned native code |

Section 6 lists the milestones and section 8 lists the decisions the user needs to make.

## 1. Facts gathered for this plan (read-only)

| Item | Finding |
| --- | --- |
| Desktop reference code | `ao/stockfish/lichess-board-features` @ `3a31990` (worktree luna-12). It holds the full `server/`, `shared/`, `web/` and `tests/`. The local `main` is at `c199cb4`, and this branch (`ao/android/root`) starts from `988c1c0`, which only holds SPEC.md |
| Stockfish checkout | `/Users/dilip/Documents/SF-engine/stockfish` @ `feb944e2` (`stockfish-dev-20261208-feb944e2`), GPLv3. `src/` also contains stale `*.o` files, a macOS `stockfish` binary and `temp_builds/`, which must not be copied |
| Stockfish net | One net only: `EvalFileDefaultName "nn-6abd563d6cfa.nnue"`, 138,360,528 bytes, in `src/`. This dev version has no small net. `scripts/net.sh` validates an existing file by SHA-256 prefix and **skips the download**, and only downloads when the file is missing or wrong |
| Stockfish NDK support | Makefile has `COMP=ndk` ("NDK r27c or later"), uses `aarch64-linux-android29-clang++`, `-static-libstdc++`, `llvm-strip`. ARCH options include `armv8`, `armv8-dotprod`, `arm64-universal` (the last always embeds the net, see D14). `EXTRACXXFLAGS` is honoured. The shared-memory net (`shm.h`) and huge pages are disabled on `__ANDROID__`, so **each Stockfish process holds its own copy of the net in RAM** |
| llama.cpp | `/Users/dilip/.unsloth/llama.cpp`, release source **b8855** (`UNSLOTH_PREBUILT_INFO.json`), not a git checkout, MIT. `src/llama-arch.cpp` maps `LLM_ARCH_LFM2 → "lfm2"` and `lfm2moe`. Root CMake needs 3.14…3.28. `examples/llama.android` uses `GGML_BACKEND_DL=ON`, `GGML_CPU_ALL_VARIANTS=ON`, `GGML_OPENMP=ON`, `GGML_CPU_KLEIDIAI=ON`, `LLAMA_OPENSSL=OFF`, NDK 29 and minSdk 33 |
| ARM repack in b8855 | `ggml-cpu/repack.cpp` repacks at load time: **Q4_0** → 4x4 (dotprod) / 4x8 (i8mm) / 8x8 (SVE256+i8mm); **Q4_K** → 8x4 (dotprod) / 8x8 (i8mm); **Q6_K**, IQ4_NL and Q8_0 also have NEON paths. Android CPU variants range from `android_armv8.0_1` up to `android_armv9.2_2` (SME) |
| Model file | `/Users/dilip/Documents/luna/models/LFM2.5-350M-Q4_K_M.gguf`: `general.architecture=lfm2`, 16 blocks, embedding 1024, FFN 4608, 16 heads, vocab 65,536, `shortconv.l_cache=3`, trained context 128k. Tensors: 82 × Q4_K, 11 × Q6_K, 55 × F32. Manifest SHA-256 `7e6f7264…aed4`, `minLlamaCpp b8110`. Licence: **LFM Open License v1.0** (not OSI; USD 10M revenue threshold; notice duties) |
| Narrator quality status | Real-model M4 acceptance on desktop is **paused**. No model file has passed the 200-case harness yet, so the quality of the 350M model in `model` mode is unproven |
| Android toolchain | SDK `platforms/android-35`, `android-36`; build-tools 34/35/36; NDK 27.0, 27.1 and **27.3.13750724** (2.4 GB each); SDK CMake 3.22.1; Homebrew CMake 4.2.3 and Ninja 1.13. NDK clang and Ninja are universal arm64 binaries. The SDK's `platform-tools/` folder is empty, but **`adb` 37.0.0 is installed through Homebrew** (`/opt/homebrew/bin/adb`, cask `android-platform-tools`), as is `sdkmanager`. There are no emulator system images, and none will be added |
| JDK | **None yet** (`/usr/bin/java` is the macOS stub). Approved: `brew install openjdk@17`, done by the A0 worker. The formula is keg-only, so Gradle needs `JAVA_HOME=/opt/homebrew/opt/openjdk@17` (or `org.gradle.java.home`) |
| Gradle cache | `~/.gradle` is 3.5 GB. It holds a Gradle **9.3.1** distribution, a Gradle 8.9 cache, AGP 8.6.1 and Kotlin 1.9.24 |
| Mac | Apple Silicon, 10 cores, 16 GB RAM, **11 GiB free** of 460 GiB |
| Piece art | `web/assets/pieces/*.svg` are original and CC0-1.0, so they can be reused (converted to VectorDrawables) |

## 2. Architecture

### 2.1 Process and module layout

```text
android/
  settings.gradle.kts, build.gradle.kts, gradle.properties, gradle/libs.versions.toml, gradlew   (luna-14, A0)
  core/    OWNED BY luna-14. Pure Kotlin. Domain interfaces + fake implementations:
           ChessGame, EngineAnalysis, Narrator, ReviewRepository, DeckRepository, SettingsStore
           (+ the additions proposed in 2.1.1). Package app.luna.chess.core
  app/     OWNED BY luna-14. Compose UI, navigation, ViewModels, AppContainer that binds
           fakes or real implementations. Package app.luna.chess
  ---- new modules planned by this spec ----
  coach/   Kotlin/JVM library (kotlin("jvm"), no android.*). The desktop ports: chess rules, FEN,
           PGN, move tree, win probability, facts, evidence packet, claims, verifier, post-check,
           templates, prompts, the Narrator pipeline (over a ModelRuntime interface), classification,
           motifs, SM-2, hints, Socratic scoring, review logic. Implements ChessGame and Narrator.
           Package app.luna.chess.coach
  engine/  Android library. (a) Stockfish NDK build: copies the read-only checkout, runs make,
           exposes libstockfish.so as jniLibs; EngineInstaller for the net. (b) UCI client:
           parser, UciProcess over a Transport, EnginePool, Analyzer, probes, cache. Part (b)
           avoids android.* so its unit tests run on the host JVM. Implements EngineAnalysis.
           Package app.luna.chess.engine
  llm/     Android library: CMake + JNI shim over llama.cpp, LlamaRuntime (implements coach's
           ModelRuntime), CPU feature probe, chat formatting, prefix-state cache, model manager.
           Package app.luna.chess.llm
  enginenet/ Asset-pack module (`com.android.asset-pack`), pack `engine_net`, install-time delivery:
           only `assets/engine/nn-6abd563d6cfa.nnue`, cloned from the read-only checkout at build time
           (never committed). See 2.7
  data/    Android library: SQLite (verbatim desktop migrations) and repositories. Implements
           ReviewRepository (incl. the game library), DeckRepository, SettingsStore.
           Package app.luna.chess.data
  parity/  Exported desktop fixtures (JSON) + manifest with the desktop commit SHA
  tools/   heavy-build guard script, parity export script (Bun, reads the desktop checkout)
```

Dependency rules, mirroring the desktop import table: `:core` imports nothing. `:coach` imports `:core`. `:engine` imports `:core` and `:coach` (it needs the rules core for canonical FENs and SAN). `:llm` imports `:core` and `:coach` (for `ModelRuntime` and `ChatMessage`). `:data` imports `:core` and `:coach` (for the serialized types). `:app` imports everything, but only its `AppContainer` names the concrete classes. Screens see only `:core` interfaces. A unit test in `:coach` fails if `:core` or `:coach` import `android.*`, using a port of the desktop import scanner.

Most logic sits in the plain JVM module `:coach` plus the host-testable half of `:engine`, so the parity suite runs on the Mac's JVM in seconds, with no device or NDK. That keeps the Mac cool.

**Swapping fakes for real implementations.** luna-14 builds every screen against the `:core` fakes. Each integration milestone (I1–I6 in section 6) replaces one fake binding in `AppContainer` with the real class, and changes nothing in the screens. A debug-only setting, "Use fake engine/narrator", keeps the fakes reachable for UI work and screenshots.

#### 2.1.1 What the ports need from the `:core` interfaces

luna-14 owns the names and signatures in `:core`; the agreed contract is `android/docs/CORE-CONTRACT.md` on `ao/android/ui` (`98bbec2`), and `ContractTest` in `:core` can be run against each real implementation. The ports adapt to them. Where a port needs more than the fakes expose, the worker proposes the addition to luna-14 (through the orchestrator) instead of editing `:core` on its own. The needs, from the desktop behaviour:

| `:core` interface | What the real implementation must support | Implemented in |
| --- | --- | --- |
| `ChessGame` | Strict and tolerant FEN import (canonical FEN, warnings, a named error reason), legal moves with `uci`/`san`/flags/captured piece, `play(uci)`, status (check, mate, stalemate, insufficient material, fifty-move), board as 8 rank strings, PGN import (games with plies; the first game as a tree with side lines, comments and NAGs), move-tree edits (add line, promote, delete, comment, NAG), PGN export. **Agreed in I1** (`CORE-CONTRACT.md` I1 on `ao/android/ui-i1-chess`, `1e7520d`): `parsePgn` is the desktop game import (seven-tag defaults, side lines skipped, a `[FEN]` header is honoured only with `[SetUp "1"]`, complete-SAN guard, 1 MB cap); the additive `ChessGame.importPgnTree(pgn): PgnImport` returns the full tree (side lines, comments, first move-quality NAG 1–6, node/depth/1 MB limits), and its default delegates to `tree.PgnImporter.import(pgn, this)` so fakes keep working; `PgnImport.Ok` has `warnings` (default empty, e.g. "Loaded the first of N games"), shown by Analyze. The real binding is `CoachChessGame` in `:app` (`:coach` stays free of `:core`) | `:coach` |
| `EngineAnalysis` | `analyze(fen, depth, multiPv)` as a `Flow` of progressive updates (depth, lines with SAN PVs, White-POV score with WDL, nps) ending in a final result. Collector cancellation sends `stop`. Threat probe for the side to move. Engine health (name, version, state, busy). **For Play:** `bestMove(fen, PlayStrength)` (replaces the earlier `playMove`; `PlayStrength(label, elo?, skill?, movetimeMs)` validates ranges, `PlayStrength.LADDER` feeds the Play screen) using `UCI_LimitStrength` + `UCI_Elo` (Stockfish allows 1320–3190) or `Skill Level` 0–20, with `go movetime`. `humanMoves(fen, rating)` reports `maiaAvailable = false` (D8) | `:engine` |
| `Narrator` | `explain(request)` as a `Flow` of the desktop events (`status`, `evidence`, `claims`, `token`, `postcheck`, `done` with the mode used). Request = FEN, question type, optional move or two moves, level. Model state (`none`, `loading`, `ready`, `template` + reason) as a `StateFlow` for badges | `:coach` (pipeline) + `:llm` (runtime) |
| `ReviewRepository` | **Also the game library** (`GameLibrary` was folded in): `games`, `importPgn` (paste, SAF file, share sheet), `game(id)`, `deleteGame(id)`. Start a review for a game (depth, multipv, side) as a `Flow` of progress and per-ply results; resume after process death; cancel; list and get reviews with accuracy and per-class counts | `:data` + `:coach` (classification) + `:engine` |
| `DeckRepository` | Cards from a finished review (mistakes and blunders, deduplicated by FEN), due list with answers withheld, grade (move, ms, hints) → correct, answer, new schedule, stats by tag and phase | `:data` + `:coach` (SM-2, tags) |
| `SettingsStore` | `StateFlow<Settings>` with every desktop key and range, plus the phone keys in 3.7; partial update | `:data` |
| `SocraticCoach` | (Was the proposed `SocraticTrainer`.) `start(SocraticSource)`, `hint(handle)`, `guess(handle, uci)` returning the reveal (rank, loss, classification, score, best move, lines) in one call; score caps `[100, 90, 70, 50]` as on desktop | `:coach` + `:engine` |
| `ModelStore` | Its own interface: `models: StateFlow<ModelLibrary>`, `refresh`, `runActiveModel`, `activate`, `acceptLicense`, `delete`, `verify`, `importLocal(uri, displayName)`; `NarratorModel` has `verification`, `ramNeededBytes`, `licenseAccepted`; `ModelLibrary` has `ramAvailableBytes` and `fits(model)`. Download members exist for desktop parity behind `Feature.NETWORK` and throw `UnsupportedOperationException` on the phone (D6) | `:llm` + `:data` |
| `FeatureGate` | `isEnabled(Feature)` with `AllEnabled` and `PhoneV1Features` (no `NETWORK`, no `HUMAN_MOVES`/Maia). Features: `MODEL_NARRATION`, `DEEP_REVIEW`, `LARGE_DECK`, `UNLIMITED_SOCRATIC`, `NETWORK`, `HUMAN_MOVES` | `:app` only |
| (evidence) | `EvidenceSource` stays inside `Narrator` as `evidence(fen)`, also streamed as `NarrationEvent.Evidence` | `:coach` |

**Runtime processes on the phone**

| Process | Contents | Notes |
| --- | --- | --- |
| main app process | UI, ViewModels, `:coach`, engine client, SQLite | Coroutines. Cancellation replaces the desktop AbortSignal |
| `libstockfish.so` child | Official Stockfish | 1 process by default (RAM, see 2.3). Killed when the app goes to the background for more than 60 s, restarted on demand |
| LLM | llama.cpp via JNI | A8 loads it in process. Milestone A8b moves it into a `:llm` service process so a native crash or OOM kill falls back to template mode instead of killing the app. Settled (D7): required before any public build |

**In-process API replacing HTTP/SSE.** The `:core` interfaces replace the desktop HTTP endpoints. They use suspend functions and `Flow`s, and cancellation of a collector replaces the desktop AbortSignal. Event names and payloads stay the same as the desktop SSE events (`status`, `evidence`, `claims`, `token`, `postcheck`, `done`), so the narrator port is 1:1.

**Feature gating boundary (agreed with luna-14).** `FeatureGate` (`isEnabled(Feature)`) lives in `:core` with `AllEnabled` and `PhoneV1Features` (v1: `NETWORK` and `HUMAN_MOVES` off). Only `AppContainer` and ViewModel entry points in `:app` read it. `:coach`, `:engine`, `:llm` and `:data` never see it. No paywall work is planned.

### 2.2 Stockfish: build and packaging

**Rule: never edit `/Users/dilip/Documents/SF-engine/stockfish`, and never paste its code into our sources.** The build copies it, compiles the copy, and ships the output.

1. **Copy (Gradle task `:engine:syncStockfishSource`).** `rsync -a --delete` the checkout's `src/`, `scripts/`, `Copying.txt`, `AUTHORS` and `README.md` into `android/engine/build/sf-src/`, excluding `*.o`, `*.gcda`, `*.profraw`, `src/stockfish`, `src/temp_builds/` and `.git`. Copy the `.nnue` with `cp -c` (APFS clonefile), which takes no extra disk space. Inputs are the file list and mtimes, so an unchanged checkout skips the task. Record `git -C <checkout> rev-parse HEAD` (`feb944e2…`) into `build/sf-src/SOURCE_COMMIT`.
2. **Guard against downloads.** Before `make`, assert that `sf-src/src/nn-6abd563d6cfa.nnue` exists and that its SHA-256 starts with `6abd563d6cfa`. `make build` calls `net.sh`, which then prints "Existing … validated, skipping download". If the file were missing, `net.sh` would try `curl`, so the task fails first.
3. **Compile (task `:engine:buildStockfish`).** In `sf-src/src`:
   ```sh
   PATH="$NDK/toolchains/llvm/prebuilt/darwin-x86_64/bin:$PATH" \
   make -j3 build ARCH=armv8-dotprod COMP=ndk EXTRACXXFLAGS=-DNNUE_EMBEDDING_OFF \
        EXTRALDFLAGS=-Wl,-z,max-page-size=16384
   make strip ARCH=armv8-dotprod COMP=ndk
   ```
   `NDK` is `~/Library/Android/sdk/ndk/27.3.13750724`, which satisfies the "r27c or later" requirement. The output `stockfish` is copied to `build/jniLibs/arm64-v8a/libstockfish.so`. We expect about 1.5 to 3 MB without the embedded net; A5 measures it. `-j3` follows the heat rule in section 5.
4. **`armv8-dotprod` now, plain `armv8` later if needed (settled, D14, revised 2026-12-11 after A5).** `ARCH=arm64-universal` was tried first and **rejected**: its universal target always embeds the net through `universal/nnue_embed.cpp` and ignores `NNUE_EMBEDDING_OFF`, and because NDK 27.3's clang 18 has no `#embed` it falls back to hexdumping the 138 MB net into a source literal of about 550 MB. That defeats the asset-pack plan (2.7) and costs heat and disk. So v1 ships one `ARCH=armv8-dotprod` binary built with `NNUE_EMBEDDING_OFF`. Because that binary would die with `SIGILL` on a CPU without dotprod (pre-2018 Cortex-A53/A73), `EngineInstaller` checks `/proc/cpuinfo` for `asimddp` **before starting** Stockfish; without it the engine reports `state = unsupported_cpu` and the app keeps working with no engine features (the same check as the llama.cpp gate in 2.4). If such phones matter later, add a second `ARCH=armv8` build (`NNUE_EMBEDDING_OFF`, about 2 MB, net shared) as `libstockfish_armv8.so`, picked by the same check. Play's device catalogue can exclude CPUs without dotprod meanwhile. No Stockfish source change either way; never `profile-build` (D19).
5. **The "exec from nativeLibraryDir" trick.** Since `targetSdk 29`, apps may not execute files from their data directory (W^X). Files inside `nativeLibraryDir` can be executed. So:
   - name the executable `lib*.so` and put it in `jniLibs/arm64-v8a/`,
   - set `packaging { jniLibs { useLegacyPackaging = true } }` (the manifest's `extractNativeLibs=true`) so the installer extracts it,
   - set `packaging { jniLibs { keepDebugSymbols += "**/libstockfish*.so" } }` so AGP does not re-strip an already stripped executable,
   - start it with `ProcessBuilder(File(applicationInfo.nativeLibraryDir, "libstockfish.so").path).directory(engineDir)`.
6. **The net.** We build with `NNUE_EMBEDDING_OFF` (a compile flag; no source change) instead of the default embedded build. The reasons are a 2 MB executable instead of about 140 MB, CPU variants that do not duplicate the net, faster relinks, and debug APKs without the net. **Play builds** ship it in the install-time asset pack `engine_net` (2.7), and plain `assembleDebug` APKs never contain asset packs. On first launch, `EngineInstaller` looks for the net in this order: `filesDir/engine/` (already installed), then `AssetManager` path `engine/nn-6abd563d6cfa.nnue` (the asset pack or a universal APK). It streams the file into `filesDir/engine/`, checks the SHA-256 prefix, and writes atomically (`.part`, then rename). Stockfish runs with `directory(filesDir/engine)`, and the app also sends `setoption name EvalFile value <absolute path>` before `isready`. The path is produced by our code, never by user text, which keeps the desktop injection guard intact. **For development**, a developer pushes the net once with `adb push … /data/local/tmp/` and copies it into the app with `adb shell run-as app.luna.chess cp …`. That keeps a 138 MB file out of every debug install. The copy costs a second 138 MB on the phone (the pack stays installed), because Stockfish reads the net by path and cannot read it from inside an APK split.

   **16 KB pages.** Play requires native code in apps targeting Android 15+ to support 16 KB memory pages. The Stockfish build adds `EXTRALDFLAGS=-Wl,-z,max-page-size=16384` (a link flag; still no source change). A5 checks every `LOAD` segment with `llvm-readelf -l libstockfish.so` (alignment `0x4000`).

7. **Engine options on phones.** Use `Threads` = min(2, big cores) for interactive analysis and 1 for evidence, Socratic and review searches. The desktop already requires `ENGINE_THREADS=1` for deterministic evidence, so `Threads` is set per job and is part of the cache identity, as on desktop. Use `Hash` = 32 MB (the desktop uses 64) and `UCI_ShowWDL true`. Analysis is depth-limited (default 18, Settings 8–30) and never infinite. It stops when the screen leaves the foreground or the board is idle for 2 minutes. **Play** uses the same process with `UCI_LimitStrength true` + `UCI_Elo` (1320–3190 in this Stockfish) or `Skill Level` (0–20), `Threads 1` and `go movetime`. These options are reset before the next analysis job, and they are part of the cache identity so play searches never enter the analysis cache.
8. **Licence (settled, D1).** The app is GPLv3, matching Stockfish. The About screen shows the Stockfish version string, `SOURCE_COMMIT`, the GPLv3 text, and a source offer that links to the app's published source and to the Stockfish source at that commit. The Play listing links the same source.

### 2.3 Memory budget on the phone

| Component | Resident memory (estimate, A5/A8 measure it) |
| --- | --- |
| Stockfish net | about 140 MB per process (no shared memory on Android) |
| Stockfish hash + threads | 32 MB + a few MB |
| LLM weights (repacked into a CPU buffer, so not shared with mmap) | about 230 MB |
| LLM context (4096 tokens; LFM2 has few attention layers, the rest are short-conv) | tens of MB |
| App + Compose | 100–150 MB |
| **Total** | **about 550–650 MB** with one engine process and the model loaded |

So the pool size on phones is **1 process** (`ENGINE_POOL_SIZE` = 1). A second process is allowed only when `totalMem ≥ 8 GB` and the user turns it on. The desktop rule that "review uses at most size − 1 engines" cannot hold with one process, so the port replaces it with **preemption**: an interactive job (priority 0) stops a running review search, runs, and then requeues the review ply. A review never blocks a click on the board.

### 2.4 LLM: llama.cpp through JNI

**Build (module `llm`, `externalNativeBuild.cmake`, CMake 3.22.1 from the SDK).**

- A Gradle task copies (with `cp -c` clones) only `CMakeLists.txt`, `cmake/`, `ggml/`, `src/`, `include/`, `vendor/` (only what `src/` needs), `common/` (only if A8 decides it needs it), `LICENSE` and `licenses/` from `/Users/dilip/.unsloth/llama.cpp` into `llm/build/llama-src/`. Our `CMakeLists.txt` adds it with `add_subdirectory`. The source stays read-only. `build-info` is pinned to `b8855`.
- CMake options: `BUILD_SHARED_LIBS=OFF`, `LLAMA_BUILD_TESTS/TOOLS/EXAMPLES/SERVER=OFF`, `LLAMA_BUILD_COMMON=OFF` (we format chat ourselves), `LLAMA_OPENSSL=OFF`, `GGML_NATIVE=OFF`, `GGML_LLAMAFILE=OFF`, `GGML_OPENMP=ON` (upstream Android example; A8 benchmarks OFF as well), `GGML_CPU_KLEIDIAI=OFF` at first (it downloads KleidiAI sources at configure time, so it needs a vendored copy and a separate decision).
- CPU targeting (settled, D5). Builds use one variant, `GGML_CPU_ARM_ARCH=armv8.2-a+dotprod`. That is one compile and covers essentially every 2019+ phone SoC (Cortex-A55/A75 and newer). `GGML_BACKEND_DL=ON` with `GGML_CPU_ALL_VARIANTS=ON` (runtime choice among `android_armv8.0_1 … android_armv9.2_2`, with i8mm 8x8 kernels on newer phones, about 7 times the ggml-cpu compile time) is studied only in A18. CMake also gets `-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON` for 16 KB page alignment, checked with `llvm-readelf -l`.
- The JNI shim `llm/src/main/cpp/luna_llm.cpp` is ours (about 300 lines, MIT/GPL-compatible) and uses only `llama.h`: `nativeLoad(path, nCtx, nThreads) → handle`, `nativeTokenize`, `nativeEvalPrefix(handle, levelKey, tokens)`, `nativeGenerate(handle, tokens, maxTokens, temperature, seed, cancelFlagPtr, callback)`, `nativeUnload`, `nativeMemoryUsage`. A sampler chain (temperature + top-p, fixed seed for tests) is built per request.
- **Streaming.** `LlamaRuntime.generate(messages, options): Flow<String>` is a `callbackFlow`. The native loop calls `callback.onToken(byte[])` for each token. Kotlin holds back incomplete UTF-8 sequences (a token piece can split a multibyte character) and emits only complete text. Cancelling the Flow sets a `std::atomic<bool>` that the loop checks before each decode, so it stops within one token. Generation runs on a dedicated single-thread dispatcher. The desktop 45 s timeout and 64,000-character cap are kept.
- **Chat format.** `ChatFormatter` in Kotlin renders the LFM2 template (ChatML-style `<|im_start|>role … <|im_end|>`). A1 checks it against the GGUF's embedded `tokenizer.chat_template` with a fixture, and A8 checks it again on device. This avoids depending on `llama-common`.
- **Prefix reuse (TTFT).** The desktop relies on llama-server's prompt cache for the fixed system prompt and worked examples. LFM2 is a hybrid model with recurrent short-conv state, so partial KV removal is not dependable. The runtime evaluates each level's prefix once, saves it with `llama_state_seq_get_data`, and restores it with `llama_state_seq_set_data` before each brief. That gives three cached prefixes (beginner, intermediate, advanced), each a few MB. A8 must confirm this works for `lfm2` in b8855. If it fails, the fallback is to re-evaluate the prefix, which is slower but correct.
- **Threads.** `nThreads` = number of performance cores (from `/sys/devices/system/cpu/cpu*/cpufreq/cpuinfo_max_freq` clusters), capped at 4. While a narration streams, background Stockfish analysis drops to `Threads 1` so the two do not fight for big cores or add heat.
- **Lifecycle.** The model loads lazily on the first Explain (`status: loading_model`, as on desktop). It unloads after `NARRATOR_IDLE_MINUTES` (default 10 on phones), on `onTrimMemory(TRIM_MEMORY_RUNNING_LOW)` or above, and when the app goes to the background.

**Q4_0 versus Q4_K_M: no separate download now.**

- An older argument said Q4_0 is the only format with ARM-repacked kernels (from the days of `Q4_0_4_4`/`Q4_0_4_8` files). That does not apply to b8855: Q4_K and Q6_K, which together make up every quantized tensor in our file, are repacked at load with dotprod and i8mm kernels as well.
- Decode on a phone is limited by memory bandwidth, and Q4_0 and Q4_K are both 4.5 bits per weight. A Q4_0 file is smaller only where Q4_K_M uses Q6_K (11 tensors, probably including the 65,536 × 1,024 output and embedding matrix). We expect at most a single-digit-percent decode gain. Q4_0's simpler dequantization may speed up prefill somewhat, but prefix reuse already removes most of the prefill.
- Q4_0 loses more quality than Q4_K_M at the same size, and a 350M model is the most sensitive to that. Every extra post-check regeneration costs a full generation, which is more than Q4_0 could save.
- **Verdict:** keep Q4_K_M. A8 records load time, time to first token, tokens per second and peak RSS on a real device. Q4_0 enters only through the NPU path (D18): `ggml-hexagon` needs it, so A22 tests a user-imported Q4_0 file (about the same size, roughly 210–230 MB) on the desktop harness first and uses it for HTP only.

**Targets to measure on a mid-range 2021+ device (estimates, not facts):** cold load under 3 s, time to first token under 1 s with a warm prefix, at least 20 tokens/s decode, a 150-token explanation under 8 s, and narrator peak RSS under 350 MB.

**Narrator mode default (settled, D3).** Desktop has not yet passed the model harness (M4 is paused). So on Android the 350M model defaults to **`hybrid`** (code writes every fact, the model writes a 40-word lead-in and takeaway). `model` mode can be chosen in Settings, and becomes the default only after the desktop harness passes it. **Process isolation (settled, D7):** A8b (the `:llm` service process) is required before any public build.

**Template-only fallback.** `NarratorModeResolver` picks `template` for the request, and the stream reports it with a `status` event as on desktop, when any of these holds:

1. no model file is imported or active, or its SHA-256 or size does not match the manifest entry;
2. `ActivityManager.isLowRamDevice()`, or `MemoryInfo.totalMem < 3 GiB`, or `MemoryInfo.availMem < 1.3 × modelBytes + 150 MiB`, or `MemoryInfo.lowMemory` (the desktop 1.3× rule plus a fixed headroom for Android);
3. `/proc/cpuinfo` lacks `asimddp` while the build is the single dotprod variant. This check runs in Kotlin **before** `System.loadLibrary`, because the library may contain dotprod instructions anywhere;
4. the load fails, a generation errors twice, or (after A8b) the `:llm` process dies;
5. the user picks template mode.

Template mode needs no native library at all, so the app works fully, with explanations, on any arm64 phone.

#### 2.4.1 Optional accelerators: HTP → OpenCL → CPU → template (D13–D18)

Background, sources and estimates are in `android/docs/NPU-RESEARCH.md` (merged from `ao/android/npu-research`). Summary of the settled plan:

- **Stockfish stays on the CPU (D13).** Alpha-beta search needs one tiny NNUE eval at a time, and each NPU/GPU dispatch costs far more than a whole CPU eval. The effort goes into CPU tuning instead (A20: the `armv8-dotprod` binary, `Threads`/`Hash` per device class, thermal thread drop, optional big-core affinity from our JNI code).
- **The narrator may use an accelerator, but never depends on one.** The CPU path from A8 (Q4_K_M, one dotprod variant) is the baseline every phone gets. GPU and NPU are extra backends that only make prefill or decode faster on phones that have them.
- **Backend chain**, built by `BackendSelector` in the `:llm` process (A23), first passing backend wins:
  1. `HTP`: Hexagon NPU through llama.cpp `ggml-hexagon`, only on Snapdragon 8 Gen 2 or newer (HTP v73+), only if the A22 spike succeeds, and only with an imported **Q4_0** GGUF (D18);
  2. `OPENCL`: Adreno GPU through llama.cpp `ggml-opencl`, only on Adreno 7xx/8xx, only if the A21 spike succeeds;
  3. `CPU`: the A8 baseline (requires `asimddp`, as in the template rules above);
  4. `TEMPLATE`: always available.
- **Any phone (Tensor, Dimensity, Exynos, older Snapdragon).** Detection (A19 `DeviceProfile`) finds no `libcdsprpc.so` or no usable OpenCL device and the chain starts at `CPU`. Mali and Xclipse GPUs are not targeted (upstream `ggml-opencl` is tuned for Adreno); they may be tried later through the same probe, never assumed. CPU-only phones must meet the section 2.4 targets on their own; acceleration is a bonus, never a requirement.
- **Golden probe.** Each candidate loads the model in the `:llm` process, runs a fixed 16-token prompt at temperature 0 and must reach ≥ 95% top-1 agreement with the CPU reference within 10 s. Results are stored per `(SOC_MODEL, Build.FINGERPRINT, backend, llama.cpp build)`. A crash or a timeout marks that backend bad until the next OTA or app update, and it is never retried in the same session. Because the probe runs in the `:llm` process (A8b), a vendor-driver crash kills only that process, and the next request falls back to the next backend.
- **User control.** Settings → Diagnostics shows the chosen backend and offers "Accelerator: Auto / CPU only".
- **Licensing (D17, option a).** The app `dlopen`s only the phone's own system libraries (`libOpenCL.so`, `libcdsprpc.so`), declared with `<uses-native-library android:required="false">`. It never bundles QNN or other Qualcomm/vendor libraries, so it stays GPLv3-clean and F-Droid-compatible. The A22 spike ships nothing proprietary; whether a Hexagon skel built with the SDK could ever ship in a release is a separate question for after A22 (see D17).
- **Model format (D18).** Keep **Q4_K_M** for CPU and GPU (D3). `ggml-hexagon` repacks only Q4_0/Q8_0/MXFP4, so the HTP path needs a **second, user-imported Q4_0 file**. That file is tested for quality on the desktop harness first (same pass/fail bar as the Q4_K_M file), and HTP is offered only while a passing Q4_0 file is imported. Nothing is bundled or downloaded by the app (D1, D6).
- **Build.** OpenCL (A21) adds `GGML_OPENCL=ON` behind a Gradle flag (`luna.llmOpenCl`), and Hexagon (A22) adds `GGML_HEXAGON=ON` behind `luna.llmHexagon`. Both are off by default until their spike passes, so the default build needs no new download.
- **No on-device PGO (D19)** for Stockfish or llama.cpp.

### 2.5 Storage

- Use one SQLite database through `android.database.sqlite.SQLiteOpenHelper`, not Room (Room needs KSP, which adds build heat). Migrations are the desktop `001_init.sql … 009_settings.sql` files **verbatim**, copied into `data/src/main/assets/migrations/` and applied in order inside a transaction with `meta.schema_version`. Keeping the same schema lets a later desktop↔phone export or import be a plain row copy.
- Repositories are hand-written Kotlin (`GamesRepo`, `ReviewsRepo`, `CardsRepo`, `CacheRepo`, `SettingsRepo`, `NarrationCacheRepo`) in `:data`, behind repository interfaces defined in `:coach` (storage-level) and the `:core` interfaces (screen-level). JVM tests use an in-memory fake. A9's instrumented tests run the real SQL on a device.
- **SQLite floor (D22).** The ported repository SQL keeps the desktop statements: `ON CONFLICT … DO UPDATE` / `DO NOTHING` (UPSERT, SQLite 3.24+; `cache.ts`, `settings.ts`, `cards.ts`) and `SUM(…) OVER (ORDER BY …)` (window function, 3.25+; `cards.ts` due-list ranking). Android ships SQLite 3.22 on API 28–29 and 3.28 on API 30, hence `minSdk 30`. A9 adds a JVM-side guard test that lists these constructs and an instrumented test that logs `select sqlite_version()` on the phone.
- Analysis cache cap: 20,000 rows on phones (the desktop allows 200,000).
- Model and net files: `filesDir/engine/`, `filesDir/models/`. Model imports use the Storage Access Framework. The app copies the file into `filesDir/models/` while hashing it, then verifies it against `models/manifest.json` (bundled as an asset). Unknown GGUFs are accepted as "unverified source" after a header read (port of `gguf.ts`: architecture, context length), as on desktop.

### 2.6 Security and privacy

- No `INTERNET` permission (settled, D6), so no position, game or explanation can leave the phone. This also removes the desktop proxy and port concerns. Install-time asset packs need no permission and no Play library (2.7). A release-build check fails if the merged manifest declares `INTERNET`, including from a library.
- The UCI injection guard is ported unchanged: only FENs re-serialized by our rules core and UCI moves matching `^[a-h][1-8][a-h][1-8][qrbn]?$` are written to stdin, plus the fixed option lines.
- The trust boundary for imported PGN is unchanged. Headers, comments and names are shown but never placed in a prompt.
- No exported components except the launcher activity and the share-target activity (`ACTION_SEND` with `text/plain`, `application/x-chess-pgn`, `application/vnd.chess-pgn`, plus `ACTION_VIEW` for `.pgn` files). PGN shared as text or a file by the Lichess or chess.com apps works. When an app shares **only a game link**, the app cannot fetch it (no network). It says so and suggests sharing or copying the PGN instead. No `allowBackup` of model files (exclude `filesDir/models` and `filesDir/engine`).

### 2.7 Google Play packaging (settled, D1 + D6)

| Option for the 138 MB net | Verdict |
| --- | --- |
| **Install-time asset pack** (`com.android.asset-pack` module `:enginenet`, pack `engine_net`, `deliveryType = "install-time"`) | **Chosen.** Play installs it with the app and the code reads it through the normal `AssetManager`. No Play Core library, **no `INTERNET` permission**, no download code. It keeps the base module small under any reading of Play's limits. Plain `assembleDebug` APKs leave it out automatically |
| Compressed inside the base APK | Rejected. Base download size would depend on how well the net compresses. Older Play docs give a 200 MB base-module limit (the current App Bundle page, updated 2026-11-16, gives 4 GB for base + config APKs, and the FAQ gives 500 MB). This would leave little headroom under 200 MB and would put the net in every debug APK |
| Fast-follow / on-demand asset pack | Rejected. The app would need the Play Asset Delivery library and download states, and the engine would be missing on first launch |

- **Size check.** The base module (code, Compose, `libstockfish.so`, llama.cpp libraries, openings asset) is expected at 25–40 MB. The `engine_net` pack is about 138 MB before Play's compression. A17 records both from `bundletool`/Play Console output.
- **Ownership.** `:enginenet` is a new module from the native lane. Adding `assetPacks += ":enginenet"` to `:app`'s build file is a one-line change agreed with luna-14.
- **Local testing without Play.** `./gradlew :app:bundleRelease` builds the AAB. A universal APK that contains the pack comes from AGP's bundle-to-APK tasks, or from `bundletool build-apks --mode=universal` if needed (`bundletool` is a separate jar, so its download needs approval). Either can be installed with `adb install`.
- **Play policy.** The Stockfish executable ships inside the app and is never downloaded, which is allowed: Play's rule targets code fetched from outside Play. The app collects and shares no data, so the Data safety form declares none.
- **The LFM model is never bundled** in the AAB or any pack. Users import it through the file picker (A11), and the app works fully in template mode without it.

## 3. Port map (server/ and shared/ → Kotlin)

Legend: **Port** = rewrite in Kotlin with the same behaviour and the same JSON field names. **Replace** = different mechanism on Android. **Drop** = not in the Android v1.

The general rule for chess logic: **port the behaviour, not the code.** chessops is GPL-3.0 and Stockfish is GPLv3, so neither is copied. The rules core is written from scratch and proven with perft numbers (public facts) and the parity fixtures.

### 3.1 shared/

| File | Decision | Kotlin home | Notes | Fixtures / tests to carry over |
| --- | --- | --- | --- | --- |
| `types.ts` | Port | `coach/model/*.kt` (desktop-shaped, for parity) mapped to the `:core` types by adapters | `@Serializable` data classes, same field names (`fen`, `turn`, `winPct`, `pvSan`, …) so exported JSON decodes as is. Unions become sealed classes with a `type` discriminator | All parity JSON decodes without loss (round-trip test) |
| `schemas.ts` (zod) | Replace | constructors and `require` checks at boundaries | In-process calls need no runtime schema. Keep validation where input enters: FEN/PGN text, Settings ranges, DB JSON, imported files | Settings range table from `tests/integration/settings.test.ts` |
| `constants.ts` | Port verbatim | `coach/Constants.kt` | `START_FEN`, `PIECE_VALUES`, classification thresholds, Socratic caps. Maia ratings are dropped | — |
| `winprob.ts` | Port verbatim | `coach/WinProb.kt` | `winPct` (WDL and the 0.00368208 curve), `forSide`, `moveAccuracy` | Exported samples: cp −2000…2000 step 50, mates, WDL triples. Accuracy endpoints (0 → 100) |
| `errors.ts` | Port | `coach/LunaError.kt` | A sealed class with the same codes (`invalid_fen`, `illegal_move`, `engine_timeout`, …). There are no HTTP statuses | — |
| `move-tree.ts` | Port verbatim | `coach/tree/MoveTree.kt` | Immutable tree: `nodeAt`, `addLine`, `promoteNode`, `deleteNode`, `setComment`, `toggleNag`, `treeToPgn`, `moveNumber` | All cases in `tests/unit/move-tree.test.ts` (175 lines), exported as input/output pairs |
| `model-library.ts` | Replace | `app/models/ModelManager.kt` | No download states. SAF import, hash verification, active selection | — |

### 3.2 server/chess/

| File | Decision | Notes | Fixtures |
| --- | --- | --- | --- |
| `position.ts` (chessops wrapper) | **Port with our own rules core** | `coach/chess/Board.kt` (8×8 array or 0x88 plus a piece list, about 700–900 lines): legal move generation with pins and checks, castling emitted as `e1g1`/`e1c1` (never king-takes-rook), en passant only when legal, 4 promotions, SAN with disambiguation and `+`/`#`, `status()`, `board()`, `pieces()`, `attackers()`, `defenders()`, `material()`, `view()`. Sorting stays `uci` ascending, as in TS | **Perft** (public numbers): start position d1–d5 = 20 / 400 / 8,902 / 197,281 / 4,865,609; "Kiwipete" `r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq -` d1–d4 = 48 / 2,039 / 97,862 / 4,085,603; `8/2p5/3p4/KP5r/1R3p1k/8/4P1P1/8 w - -` d1–d5 = 14 / 191 / 2,812 / 43,238 / 674,624; `r3k2r/Pppp1ppp/1b3nbN/nP6/BBP1P3/q4N2/Pp1P2PP/R2Q1RK1 w kq - 0 1` d1–d4 = 6 / 264 / 9,467 / 422,333; `rnbq1k1r/pp1Pbppp/2p5/8/2B5/8/PPP1NnPP/RNBQK2R w KQ - 1 8` d1–d4 = 44 / 1,486 / 62,379 / 2,103,487. Plus exported legal-move lists (uci, san, flags, captured) for every FEN in every fixture, and `tests/unit/position.test.ts` and `chessops-spike.test.ts` behaviours |
| `fen.ts` | Port | Loose and strict parsing, the hard-error reasons, soft repairs with warnings, `startpos`, analysis-URL underscores | **`tests/fixtures/positions.json`** (38 cases: input, canonical fen, warnings or error reason) |
| `attacks.ts` | Port verbatim | Geometric attacks, `kingSafe`, `distance` | Covered by SEE and fact fixtures |
| `see.ts` | Port verbatim | Swap list, least-valuable capturer, x-rays through recomputed occupancy, king last, promotion gain, `captureGains` | **`tests/unit/see-facts.test.ts`** cases (132 lines), exported as (fen, move) → value |
| `material.ts` | Port | `materialAlongPv` | Inside the golden packets |
| `pgn.ts` | Port with our own lexer | Same lexical guard (complete SAN tokens), 1 MB and 50-game limits, `[FEN]`/`[SetUp]`, variant rejection, "stopped at ply N", variation-skip warnings, `dedupeKey` (SHA-1 over the same JSON array) | **`tests/fixtures/imports/lichess.pgn`**, the `pgn` fields of **`imports/chesscom.json`**, `tests/unit/pgn-import.test.ts` cases, all `invalid_pgn` reasons. Expected output: plies (uci, san, fenBefore, fenAfter), headers, warnings, dedupe keys |
| `pgn-tree.ts` | Port | Side lines, comments (4,000 characters), NAGs 1–255 (max 8), node and depth limits, duplicate side lines | `tree-review` and `move-tree` cases, exported tree JSON |
| `openings.ts` | Port | TSV reader for the CC0 dataset, **vendored at `vendor/chess-openings/`** (settled, D9; commit `48a8c0e7` of lichess-org/chess-openings, 3,865 rows, CC0 1.0 `COPYING.txt`, provenance in `SOURCE.md`). Bundled as an asset in `:coach`/`:app`. The desktop loader takes about 2 s on the Mac to replay every line, which would be slower on a phone. So a JVM build step in `:coach` (light, no device) precomputes a compact table keyed by the first four FEN fields, and the app loads that in milliseconds | `parseOpenings` on a 5-row inline TSV; the precomputed table has 3,865 entries and matches the desktop `parseOpenings` map for every row |
| `notation.ts` | Drop | Empty stub | — |

### 3.3 server/engine/

| File | Decision | Notes | Fixtures |
| --- | --- | --- | --- |
| `uci-parser.ts` | Port verbatim | `parseIdLine`, `parseBestMoveLine`, `parseInfoLine` (never throws, null for `string`/`currmove`/malformed input, bounds, WDL, PV) | **`tests/fixtures/uci-logs/info.json`** + `tests/unit/uci-parser.test.ts` |
| `uci-process.ts` | Port | Coroutine state machine (starting, idle, searching, stopping, dead) over a `Transport` (stdin writer, stdout line Flow). `stop` drains to `bestmove`. Watchdog 30 s. Crash respawn backoff 1/2/4 s. Injection guard. `ProcessTransport` lives in `app`, and `FakeUciTransport` (a Kotlin port of the *behaviour* of `tests/fixtures/fake-uci.ts`, including the `evidence` mode) lives in `engine` tests | Scenarios from `tests/integration/uci-process.test.ts` (handshake hang, ready hang, crash mid-search, timeout, stop drains, fresh = `ucinewgame` + `isready`) |
| `pool.ts` | Port + change | Priority queue 0/1/2, FIFO within a priority, abort removes queued jobs, always releases. **New:** size 1 by default, and priority 0 preempts a running priority-1 job (section 2.3) | Pool cases from `tests/unit/pool-cache.test.ts` + new preemption tests |
| `analyze.ts` | Port | Terminal short-circuit, cache, deepest complete MultiPV set, scores converted to White's view once, `analyzeStream` as a `Flow` conflated to at most 10 Hz, identity key including threads, hash and `exact` | `tests/integration/analysis.test.ts` expectations with the fake engine |
| `probes.ts` | Port verbatim | `threatBefore`/`threatAfter`, skip reasons, 10-point rule, depth 14 | Probe results inside golden packets |
| `cache.ts` | Port | Same key normalization (first four FEN fields, engine identity, multipv), slicing extra lines, depth ≥ requested | `pool-cache.test.ts` cache cases |
| `maia.ts`, `maia-parser.ts` | **Drop (v1)** | lc0 is a second GPL engine plus weights. HumanVsEngine is hidden. Can return later as another executable using the same jniLibs trick (settled, D8: later, not v1) | — |

### 3.4 server/facts/

| File | Decision | Notes | Fixtures |
| --- | --- | --- | --- |
| `index.ts` | Port verbatim | `computeFacts`, `rankFacts` (dedupe by `[type, side, data]`, deterministic sort, top 12 per side), `computeMoveFacts`, `buildEvidencePacket`, fact id numbering `f1…` | **The 15 golden packets** `tests/fixtures/evidence/01-start … 15-en-passant.json` with **`evidence-cases.json`**. They need recorded analysis inputs, which A1 exports (see 3.9) |
| `common.ts` | Port | `forTurn`, `renderPieceList`, `pieceLabels` | — |
| `hanging.ts`, `tactics.ts`, `threats.ts`, `king-safety.ts`, `structure.ts` | Port verbatim | Each fact type with the same salience and `text` strings, character for character (the text reaches the narration and the post-check) | `computeFacts` output for every golden FEN and every narration-case FEN (exported) |
| `classify.ts` | Port verbatim | `classifyMove`, `classifyAnalysis`, `missed_mate` | **`tests/unit/classification.test.ts`** boundaries 4.9 / 5.0 / 9.9 / 10.0 / 14.9 / 15.0, plus only-move |
| `motifs.ts` | Port verbatim | `mistakeTags`, `startsTactic` | **`tests/unit/motifs.test.ts`** cases (exported inputs and tags) |
| `narration.ts` | Port verbatim | `verificationContext`: an independent verifier per claim type, claim `text`, squares, arrows, `fullPieceNames` | Verifier true/false cases from `tests/unit/narrator.test.ts`. Claims for all 200 narration cases (exported) |

### 3.5 server/narrator/

| File | Decision | Notes | Fixtures |
| --- | --- | --- | --- |
| `claims.ts` | Port verbatim | `selectClaims`, at most 6, the same order | Selected claims for **`narration-cases.json`** (200 cases) |
| `verify.ts` | Port verbatim | `verifyClaims` (one principle allowed), `postCheck` (every regex as is; Kotlin `Regex` handles the look-behind `(?<=[.!?])\s+`) | Post-check true/false sentences from `narrator.test.ts`, plus every template output re-checked |
| `levels.ts` | Port verbatim | Word limits 90/150/220, `withinLimit`, `claimSentence`, `renderHybridNarration`, `renderTemplateNarration` | **Template and hybrid text for all 200 cases × their level, byte-equal** |
| `prompts.ts` | Port verbatim | `PROMPT_VERSION = narrator.v1`, system prompt, worked examples, `prefix`, `renderBrief` | Rendered prefix + brief for 20 cases, byte-equal. A prompt change bumps the version on both platforms |
| `explain.ts` | Port | `Narrator.explain` becomes a `Flow<NarrationEvent>`. Same model → hybrid → template ladder, 3 attempts, temperature divided by the attempt number, word-limit and hybrid "no chess assertions" checks, final post-check, coverage metric, a 256-entry LRU plus the `narration_cache` table. `Bun.CryptoHasher` becomes `MessageDigest("SHA-1")` over the same `canonicalJson` | Full event sequences for 30 cases with a scripted `FakeModelRuntime` (good text, flagged text then good, error twice, empty) |
| `client.ts` | Replace | `ModelRuntime` interface kept. The `LocalChatClient` HTTP transport is replaced by `LlamaRuntime` (JNI) | — |
| `llama-server.ts` | Replace | Process manager replaced by the JNI lifecycle (2.4). The health polling is gone | — |
| `memory.ts` | Replace | `ActivityManager.MemoryInfo`, with the same 1.3× rule plus headroom | Unit test of the resolver table |
| `gguf.ts` | Port | Header reader (architecture, context length, file type) for imported files | Header of a tiny synthetic GGUF from `tests/fixtures/gguf.ts` |
| `models.ts` | Port | Manifest entry schema plus SHA-256/size check. `llamaBuild` is replaced by the pinned constant `b8855` | — |
| `download.ts`, `huggingface.ts`, `library.ts` | **Drop** | No network. The library becomes `ModelManager` (SAF import, verify, activate, delete) | — |

### 3.6 server/training/, server/review/

| File | Decision | Notes | Fixtures |
| --- | --- | --- | --- |
| `sm2.ts` | Port verbatim | `answerQuality`, `scheduleCard` | **SM-2 sequences from `tests/unit/deck.test.ts`** (quality runs → ease, interval, reps, lapses) |
| `deck.ts` | Port | `cardsFromReview` (accepted = within 2 points, FEN without clocks, tags, phase), `prepareReviewCards` (probes for mistakes), `gradeCard` | `tests/fixtures/deck.ts` review fixture (rebuilt in Kotlin), `tests/integration/deck.test.ts` (dedupe, answers withheld) |
| `hints.ts` | Port verbatim | Three-level ladder, level wording, the **"never reveals the destination square"** assertion over the whole payload | `tests/unit/socratic.test.ts` hint cases + a property test over all golden FENs |
| `socratic.ts` | Port | Rounds held by a ViewModel (saved in `SavedStateHandle` as FEN + hints used + locked guess) instead of a 30-minute in-memory map. MultiPV 5 depth 18 with Threads 1 | `tests/integration/socratic.test.ts` flows with the fake engine |
| `review/job.ts` | Port | A coroutine job writes each ply as it finishes (as today), so a review is **resumable**: it pauses when the app goes to the background and continues from the last stored ply. "Quick review" preset at depth 12 for busy users | `tests/integration/review.test.ts` with the fake engine (progress order, cancel, done) |
| `review/accuracy.ts` | Port verbatim | `gameAccuracy` | Exported plies → accuracy pairs |

### 3.7 server/importers/, db/, http/, others

| Module | Decision | Notes |
| --- | --- | --- |
| `importers/lichess.ts`, `chesscom.ts`, `http.ts` | **Drop** (v1, settled D6) | No `INTERNET` permission. Replaced by paste, a SAF `.pgn` file picker, and the **share sheet**, which receives PGN that any chess app shares as text or a file, including the Lichess and chess.com apps. Shared links without PGN cannot be fetched (2.6) |
| `db/index.ts`, `migrations/*.sql` | Port | SQL copied verbatim (2.5) |
| `db/repos/*` | Port | Kotlin repositories (2.5) |
| `http/*`, `sse.ts`, `middleware.ts`, `index.ts` | **Drop** | Replaced by `LunaCore` with suspend functions and Flows |
| `config.ts` | Replace | `BuildConfig` + `Settings`. The environment variables go away |
| `settings.ts` | Port | Same keys and ranges, plus phone keys `engineThreads` (1–4), `engineHashMb` (16–128), `narratorIdleMinutes`, `quickReview` |
| `log.ts` | Replace | `Logger` interface in `:coach`, implemented with `android.util.Log` in `:app`. Never logs FENs at INFO in release builds |
| `scripts/doctor.ts` | Replace | **Diagnostics** screen: engine binary and version, net SHA prefix, CPU features (`asimddp`, `i8mm`, `sve`), RAM, active model hash, thermal status |
| `scripts/eval-narrator.ts` | Keep on desktop + phone benchmark | Quality gating stays in the desktop harness (same prompts and verifier). The phone adds a benchmark screen and an instrumented test that records load ms, time to first token, tokens/s and peak RSS over 20 fixed briefs |
| `scripts/fetch-models.ts` | Drop | — |

### 3.8 Libraries

| Library | Licence | Use | Status |
| --- | --- | --- | --- |
| AndroidX core-ktx, activity-compose, lifecycle-runtime/viewmodel-compose | Apache-2.0 | Activity, ViewModel, lifecycle | Allowed |
| Compose BOM (ui, foundation, material3, ui-tooling for debug only) | Apache-2.0 | UI | Allowed |
| kotlinx-coroutines-core/android | Apache-2.0 | Concurrency, Flow | Allowed |
| kotlinx-serialization-json | Apache-2.0 | Fixtures, DB JSON columns, settings | Allowed |
| JUnit 4 (test only) | EPL-1.0 | Tests. Not shipped, so the GPL incompatibility of EPL-1.0 does not matter | Allowed (test scope) |
| androidx.test runner/ext-junit (androidTest) | Apache-2.0 | Device tests for SQLite, JNI and the engine | Allowed |
| **Flag:** `org.xerial:sqlite-jdbc` (test only) | Apache-2.0 | Run the real migration SQL on the host JVM | Optional, A9 decides. The fallback is device-only tests |
| **Flag (not recommended):** `com.github.bhlangonijr:chesslib` | Apache-2.0 | Fallback rules core if our own rules slip | Only if A2 fails perft repeatedly |
| Navigation Compose, Room, Hilt | Apache-2.0 | — | **Not used.** Navigation is a small sealed `Screen` state with `BackHandler` (5 destinations). Hilt and Room would add KSP or kapt build heat |

### 3.9 Parity export (milestone A1)

The golden packets come from a scripted fake engine, so Kotlin cannot rebuild them from a FEN alone. `android/tools/parity-export.ts` is a Bun script run **from a desktop checkout** (`DESKTOP_REPO`, default `/Users/dilip/Documents/luna`, at a pinned commit recorded in `android/parity/MANIFEST.json`). It imports the desktop modules read-only and writes:

| File | Contents |
| --- | --- |
| `parity/fen-corpus.json` | `positions.json` cases with results (canonical FEN, warnings, error reasons) |
| `parity/legal-moves.json` | For each distinct FEN in all fixtures: `legalMoves()`, `status()`, `material()`, `view()` |
| `parity/see.json` | (fen, move) → SEE, and `captureGains` |
| `parity/evidence/*.json` | For the 15 cases: the **inputs** (`AnalysisResult` before, after-analysis, probes as produced by fake-uci `evidence` mode) plus the expected `computeFacts` and packet |
| `parity/narration/*.json` | For the 200 narration cases: packet, selected claims, verified claims, `renderBrief`, template text, hybrid text, `postCheck` of the template |
| `parity/classify.json`, `motifs.json`, `sm2.json`, `hints.json`, `winprob.json`, `accuracy.json` | Table-driven inputs and outputs |
| `parity/pgn/*.json` | Parsed games, trees, warnings and errors for the import fixtures and the PGN unit cases |
| `parity/move-tree.json` | Operation sequences with their resulting trees and PGN text |
| `parity/uci/*.json` | `info.json` + scripted fake-engine transcripts (command → output lines) |

Kotlin tests compare with `kotlinx.serialization`'s `JsonElement` equality after one canonicalization (sorted keys, numbers compared within 1e-9). The export is light: a few seconds of Bun with the fake engine, no Stockfish and no model. A desktop change that alters any output means re-running the export, and the Kotlin diff shows exactly what moved.

## 4. UI: phone-first (owned by luna-14)

**luna-14 owns every screen, the navigation and the visual design.** This section lists what the screens must support so the desktop features carry over and the real implementations can slot in behind the `:core` interfaces. It is not a design. Lichess mobile is layout inspiration only: no code, assets, icons, sounds, piece sets, colours or branding are copied.

**Navigation (set by luna-14):** a bottom bar with **Analyze**, **Games** (import and list, then Review), **Learn** (Socratic), **Train** (blunder deck) and **Play** (against Stockfish at a chosen strength), plus a top app bar whose settings gear opens **Settings** from any screen.

### 4.1 Layout rules

- One `MainActivity` that is edge-to-edge (required at targetSdk 35+), with `WindowInsets` padding. Board screens **never scroll**. Every list scrolls inside its own panel.
- Adaptive by window width class. Below 600 dp (phones in portrait) the layout is stacked, as below. At 600 dp and above (landscape, foldables, tablets) it uses the two-pane desktop layout: board and eval bar on the left, a tools column on the right. At targetSdk 36, Android ignores orientation locks on large screens, so both layouts are required.
- Board size = min(width − evalBar, height − chrome − minPanel), with `minPanel` = 168 dp. On short phones the board shrinks so the panel keeps at least about 4 move rows.
- **Height budget with the bottom bar.** A 360 × 780 dp phone leaves about 720 dp after the status and gesture bars. Top bar 48 + bottom bar 64 (compact; Material 3's default is 80) + engine header 32 + tabs 40 + control bar 40 + minimum panel 168 = 392 dp, which leaves a **328 dp board**. luna-14 decides between accepting that or hiding the bottom bar on board screens (a "focus" mode, which frees 64 dp and gives a full-width board).

**Portrait (360 × 780 dp reference, bottom bar shown):**

```text
┌─────────────────────────────────────┐
│ Analyze · Sicilian, Najdorf    ⋮  ⚙ │ 48 dp: top app bar (opening name, overflow: import, FEN, flip, copy; gear → Settings)
├──┬──────────────────────────────────┤
│▓▓│                                  │
│▓▓│            BOARD                 │ width − 12 dp square; eval bar 12 dp on the left, flips with the board
│▓▓│           ┌──────┐               │ floating Explain badge ("Why Nf3?") above the last move's square
│░░│           │ ✦ Nf3│               │
│░░│                                  │
├──┴──────────────────────────────────┤
│ ● SF 18/18  +0.34  1.2 Mn/s     ⏻   │ 32 dp: engine header (toggle, depth, eval, nps)
├─────────────────────────────────────┤
│ Moves │ Lines │ Explain │ Tools     │ 40 dp: single-open tabs
├─────────────────────────────────────┤
│ 12. Nf3   Nc6                       │
│ 13. Bb5  (13. d4 exd4 14. Nxd4) a6  │ panel fills the rest (weight 1), scrolls internally
│ 14. Ba4   …                         │
├─────────────────────────────────────┤
│  ⏮   ◀   ▶   ⏭     ⟲      ☰        │ 40 dp: control bar pinned under the panel
├─────────────────────────────────────┤
│ Analyze  Games  Learn  Train  Play  │ 64 dp: bottom bar (luna-14)
└─────────────────────────────────────┘
```

Learn (Socratic) can also open from Analyze ("Guess the move") and from Review ("Train on this game").

### 4.2 Components and the behaviour each must keep (Compose)

| Component | Behaviour |
| --- | --- |
| `Board` | One `Canvas`. Layers: squares, highlights (last move, selected, check glow, claim highlights), coordinates, pieces (VectorDrawables converted from the CC0 SVGs), legal-move dots and capture rings, arrows (best green, alt blue, threat red, claim purple), dragged piece. Input with `pointerInput`: tap-tap and drag, a ghost under the finger lifted 24 dp so the thumb does not hide it, haptics on drop, promotion picker overlaid on the board. Piece slide 120 ms, turned off when the system animator scale is 0. Accessibility: a semantics node per square ("e4, white knight"), and the move announced via `liveRegion` |
| `ExplainBadge` | Port of `explainBadgePosition`: centred on the last move's destination, floating above it, dropping inside the square on the top displayed rank. Hidden during PV preview and loading. In Socratic and Train it appears only after the reveal, on the best move's origin square. Tapping it opens the Explain tab and starts `why_best`, `why_good` or `why_mistake` |
| `EvalBar` | Vertical, from `winPct`, White at the bottom, 200 ms ease, label `+0.34` or `M3`, flips with the board |
| `EngineHeader` | Toggle, depth/target, eval, nps, a thermal throttle icon when engine threads were reduced |
| `MoveList` (tab Moves) | A two-column table for the main line (number, white, black). Side lines show inline and indented in parentheses, using `shared/move-tree.ts` semantics. Tap jumps. Long-press opens annotate (NAG glyphs, comment), promote, delete and copy PGN. Classification glyphs and colours in Review. A `LazyColumn` keeps the current move in view |
| `PvLines` (tab Lines) | One row per line: rank, eval chip, first move in bold, PV up to 8 plies. Tap previews the line on the board (the control bar steps through the PV, ✕ exits). The "Play" button applies the first move |
| `NarrationPanel` (tab Explain) | Buttons Explain, Threat and "Why was my move bad?". Level chips. Streaming text with a caret. Claim chips: tapping one draws its squares and arrows (the desktop uses hover). Mode badge (model, hybrid, template) with the reason from the `status` event. A "Loading model…" state. Stop button. An "Evidence" bottom sheet shows the packet. The stream is cancelled when the position changes |
| `Tools` tab | Threat toggle (red arrow and SAN), FEN field (tolerant import, warnings as chips), PGN paste and copy, flip, settings shortcut |
| `ReviewScreen` | Board and eval bar. Under the board an `EvalGraph` strip (64 dp `Canvas`): winPct area by ply, a cursor at the current ply, inaccuracy/mistake/blunder dots, and **tapping a dot or dragging along the graph jumps to that ply**. Summary chips (accuracy W/B, counts per class). Tabs: Moves, Critical (five largest losses), Explain. Progress bar while running. Buttons Make cards and Train on this game |
| `SocraticScreen` | Prompt "Find the best move for White". Three hint buttons showing the remaining cap (90/70/50). The first legal move becomes a pending guess, confirmed by a tap. The reveal card shows rank, loss, classification and score. `LessonTabs` (Result, Explanation) starts the narration |
| `TrainScreen` (deck) | Due count, one card at a time ("find the best move"), result and next due date, then the explanation. Pattern stats: bars by theme tag and phase, and "your recurring pattern" |
| `SettingsScreen` | Every Settings key, plus engine threads and hash. Sections Narrator models (below), Engine (version, net hash, CPU features), Diagnostics, About and licences |
| `ModelManager` | Lists installed models (name, size, quant, architecture, hash status: verified, unverified source, changed; active marker). "Import GGUF…" (SAF) copies with a progress bar and SHA-256 check. Licence acceptance for LFM files before activation. Delete. A RAM check line ("needs 298 MB, 1.9 GB available → OK"). A benchmark button runs the A8 bench |
| `GamesScreen` / `ImportSheet` | Paste (FEN or PGN detected), file picker, games arriving through the share sheet, the stored games list (players, result, date, review status). Pick a game, then Review |
| `PlayScreen` | New on Android (the desktop had no play mode). Choose a colour and a strength (Elo 1320–3190 through `UCI_Elo`, or levels mapped to `Skill Level` 0–20 below that), untimed. Engine replies use `go movetime` (300–1000 ms) with Threads 1 to keep the phone cool. Takeback. "Hint" uses Socratic hint level 1. After the game: a result screen with Review and New game, while Stockfish already reviews the game |

### 4.3 State

Suggested to luna-14: one `ViewModel` per destination, plus an `AppViewModel` for settings and health. State is a `StateFlow` of immutable data classes, mirroring the desktop Zustand slices (position, analysis, narration, overlays, review, train, settings, health). The current position, tree and cursor survive process death through `SavedStateHandle` (FEN + PGN of the tree).

## 5. Build, disk and heat budget (this Mac)

### 5.1 Expected disk cost

| Item | Estimate | Notes |
| --- | --- | --- |
| JDK 17 (`brew install openjdk@17`) | about 0.3 GB | **Approved.** Installed by the A0 worker (luna-14) |
| platform-tools (adb) | 0 | Already installed through Homebrew (`adb` 37.0.0) |
| Gradle distribution | 0 | 9.3.1 is already cached. The wrapper is generated offline from it |
| New Gradle dependencies (AGP, Kotlin 2.x, Compose BOM, AndroidX, coroutines, serialization) plus transforms | **1.2–2.0 GB** into `~/.gradle/caches` | First resolution needs the network (approved for A0). Old caches (8.9, AGP 8.6.1, Kotlin 1.9.24) can be pruned later |
| `android/**/build` (debug, net not bundled) | 0.3–0.6 GB | Dex, intermediates, APK of about 15–25 MB |
| Stockfish build tree | about 0.03 GB | Source about 3 MB, the 138 MB net cloned at zero cost (`cp -c`), objects about 10 MB |
| llama.cpp copy + `.cxx` (one CPU variant, Release) | 0.3–0.5 GB | Sources cloned at zero cost; objects and static libs |
| llama.cpp `.cxx` with all CPU variants | +0.4–0.8 GB | Only for the A18 study (D5) |
| Release AAB + universal APK with the `engine_net` asset pack | +0.15–0.3 GB | Net in the pack, plus intermediates (A17 only) |
| Emulator | 0 | **Not used (settled).** All device testing is on the user's arm64 phone over USB |
| A21 OpenCL spike: Khronos OpenCL headers + ICD loader (Apache-2.0) and the extra `ggml-opencl` objects | +0.3–0.5 GB | Download **approved (D15) when A21 starts**; the worker reports the exact files and sizes first |
| A22 Hexagon spike: toolchain image `ghcr.io/snapdragon-toolchain/arm64-android:v0.3` (named by llama.cpp b8855 `docs/backend/snapdragon/README.md`; contains NDK r28b, OpenCL SDK, Hexagon SDK 6.4.0.2 Community Edition, CMake) | **1.87 GiB compressed** (4 layers, `linux/amd64` only; read from registry metadata on 2026-12-11, nothing pulled). Unpacked size is not known; estimate 4–6 GiB, plus Docker Desktop's VM disk and about 0.5 GB of build output | Runs under x86-64 emulation on this Apple-Silicon Mac (slow, hot). **Needs the orchestrator's GO with the measured size first (D16)** |
| **Total for A0 + the native and port milestones (one CPU variant)** | **about 2.5–3.5 GB** | With about 15 GiB free after D10, that leaves about 11 GiB. Ask the user before anything that goes past 4 GB (A22 always asks) |

Freeing space: **done (D10)**. NDK 27.0 and 27.1 (4.8 GB) were deleted on 2026-12-10, and 27.3.13750724 is kept; free space went from about 10 GiB to about 15 GiB. Later, if needed: prune the stale Gradle 8.9 caches and `~/.gradle/caches/transforms-*` from old AGP versions.

### 5.2 One heavy build at a time

A **heavy step** is any of: a Gradle `assemble*`, `bundle*` or `connected*Test`; any CMake or NDK compile (`externalNativeBuild*`); the Stockfish `make`. Plain `:coach:test` and `:engine:testDebugUnitTest` on the JVM are **light**, but they still take the lock while a heavy step is running.

- `android/tools/heavy.sh <command…>` wraps every heavy step. It takes a lock with `mkdir /tmp/luna-android-heavy.lock` and waits with a message while another holder runs. It refuses to start when `df` shows less than **6 GiB** free. It refuses to start when `pmset -g therm` reports a CPU speed limit below 100 or any thermal warning. It records start and end, peak RSS and elapsed time in `/tmp/luna-android-heavy.log`. It always releases the lock with `trap`.
- Workers never run two heavy steps in parallel, even across sessions. A5 (Stockfish NDK) and A8 (llama.cpp NDK) may be **assigned** in parallel, but their builds take turns through the lock.
- After a heavy session: `./gradlew --stop`, and check `pgrep -fl 'GradleDaemon|KotlinCompileDaemon|ninja|clang'` is empty.

### 5.3 Gradle, Kotlin and native limits

`android/gradle.properties`:

```properties
org.gradle.jvmargs=-Xmx2g -XX:MaxMetaspaceSize=512m -XX:+UseParallelGC -Dfile.encoding=UTF-8
org.gradle.workers.max=3
org.gradle.parallel=false
org.gradle.daemon=true
org.gradle.daemon.idletimeout=600000
org.gradle.caching=false
org.gradle.configuration-cache=true
kotlin.compiler.execution.strategy=in-process
kotlin.incremental=true
android.useAndroidX=true
android.nonTransitiveRClass=true
android.enableJetifier=false
```

- `in-process` Kotlin compilation means one JVM (the Gradle daemon, at most 2 GB) instead of a second Kotlin daemon. Peak build memory stays around 3 GB of the Mac's 16 GB.
- The Gradle build cache is off, which saves disk. Incremental compilation is enough for one developer.
- `abiFilters += "arm64-v8a"` everywhere, so there is no x86_64 or armv7 native work.
- CMake: `arguments += listOf("-DCMAKE_BUILD_TYPE=Release", "-DCMAKE_JOB_POOLS=compile=3", "-DCMAKE_JOB_POOL_COMPILE=compile")`. That caps Ninja at 3 compile jobs, and llama.cpp is built optimized even in debug variants (an unoptimized llama.cpp is useless and only costs time).
- The native outputs of `:engine` and `:llm` are up-to-date checked from their inputs (copied source hash plus flags), so ordinary `assembleDebug` runs do not recompile C++.
- Stockfish `make -j3`. Never `profile-build` (PGO runs the engine on the host, which needs an Android runner and causes heat), and no on-device PGO either (settled, D19).
- No R8 or minify in debug. R8 is only in `assembleRelease` (A17).
- Debug APKs leave out the net (`luna.bundleNet=false`) and never bundle a GGUF. Models and the net are pushed once to the phone (section 2.2, item 6).
- `connectedAndroidTest` runs only selected classes (`-Pandroid.testInstrumentationRunnerArguments.class=…`).

### 5.4 Heat on the phone

- Stockfish is never left in infinite analysis. It stops at the depth target, and on background or 2 minutes idle.
- `PowerManager.addThermalStatusListener`: at `MODERATE`, engine threads go to 1 and the analysis depth is capped at 16. At `SEVERE`, the narrator switches to template mode and reviews pause. At `CRITICAL`, all searches stop.
- LLM generation and Stockfish analysis do not run at full threads at the same time (section 2.4).

## 6. Milestones

Each milestone fits one worker. "Heavy" means its acceptance needs a heavy step from section 5.2. Every port milestone ends with `:coach:test` (and `:engine:testDebugUnitTest` once that module exists) green on the JVM.

**Device steps (settled: the user's own arm64 phone over USB, no emulator).** Every on-device check uses `adb` (`/opt/homebrew/bin/adb`): `adb devices` must list exactly one device, then `adb install -r <apk>` and `adb shell am start -n app.luna.chess/.MainActivity`, with logs from `adb logcat -d --pid=$(adb shell pidof app.luna.chess)`. When no phone is connected, the worker reports the device step as **pending**, not failed, and the milestone stays open until the user plugs the phone in.

### 6.1 Owned by luna-14 (`ao/android/ui`)

| # | Deliverable | Acceptance criteria |
| --- | --- | --- |
| **A0** | JDK 17 install (`brew install openjdk@17`, approved), Gradle wrapper (9.3.1 is cached and can generate the wrapper offline), version catalog, `:app` (Compose + navigation shell) and `:core` (interfaces + fakes), package `app.luna.chess`, minSdk 30 / compileSdk 36 / targetSdk 36 (D22; the skeleton's 26/35 and AGP 8.7.3 are raised to match), `arm64-v8a` filter. **Proposed for adoption:** the `gradle.properties` limits in 5.3, `tools/heavy.sh` from 5.2, and a `.gitignore` for build outputs | 1. `./gradlew :app:assembleDebug` succeeds and writes `app-debug.apk`. 2. When the phone is connected: `adb install -r` succeeds and `adb shell am start -n app.luna.chess/.MainActivity` launches the app with no crash in `logcat`. 3. `./gradlew --stop` leaves no Gradle or Kotlin daemons running |
| **UI** | Every screen (Analyze, Games → Review, Learn, Train, Play, Settings) built against the `:core` fakes, following section 4 | luna-14's own milestones |

### 6.2 Port and native work (this plan)

| # | Deliverable | Module | Depends on | Heavy | Acceptance criteria |
| --- | --- | --- | --- | --- | --- |
| **A1** | Parity export script + `parity/` fixtures + MANIFEST with the desktop SHA | `tools/`, `parity/` | none (needs a desktop checkout and Bun, not Gradle) | no | All files in 3.9 exist and are deterministic (two runs give byte-identical output); every fixture listed in section 3 is covered |
| **A2** | Kotlin rules core: board, move generation, SAN, FEN loose and strict, status, material, attacks, SEE, view | `:coach` | A0, A1 | no | Perft table in 3.2 passes (depth-5 cases tagged `slow`); `fen-corpus.json` 38/38; `legal-moves.json` and `see.json` all equal |
| **A3** | PGN text parser, PGN tree, `MoveTree` ops, `treeToPgn`, openings TSV reader | `:coach` | A2 | no | `parity/pgn/*` and `move-tree.json` all equal, including every `invalid_pgn` reason |
| **A4** | UCI client: parser, `UciProcess` over `Transport`, pool with preemption, `Analyzer` and stream, probes, cache interface, strength options for Play, `FakeUciTransport` | `:engine` (host-testable half) | A2 | no | `parity/uci/*` equal; crash, timeout, stop-drain and abort scenarios pass; a priority-0 job preempts a review in under 200 ms with the fake engine; Play options are set and reset around a `movetime` search; optional smoke run of the host's existing macOS `stockfish` binary, read-only |
| **A5** | Stockfish Android build and packaging: copy/build tasks, jniLibs exec trick, `EngineInstaller` (net copy + SHA check), `ProcessTransport` | `:engine` (native half) | A0 (A4 for the transport interface) | **yes** | Checkout untouched (`git -C … status` unchanged, no new files); no network access during the build; on the phone over adb, `uci` → `uciok` with `id name Stockfish dev-20261208-feb944e2` and `go depth 18` on the start position returns `bestmove`; RSS, nps and `libstockfish.so` size recorded |
| **A6** | Facts, evidence packet, classification, motifs, accuracy | `:coach` | A1, A2, A4 | no | All 15 golden packets equal; `computeFacts` equal for all 200 narration FENs; classification boundaries and motifs equal |
| **A7** | Narrator pipeline: claims, verification context, verify and post-check, levels/template/hybrid, prompts/brief, `Narrator` Flow, `FakeModelRuntime`, `ChatFormatter` | `:coach` | A6 | no | Template and hybrid text byte-equal for 200/200 cases; brief byte-equal for 20; event sequences equal for the 30 scripted runtime cases; chat formatting equals the GGUF template fixture |
| **A8** | llama.cpp JNI runtime (one dotprod variant): source copy task, CMake, shim, streaming Flow with UTF-8 handling, cancel, prefix-state cache, lazy load and unload, CPU and RAM gate, benchmark entry point | `:llm` | A0 (A7 for `ModelRuntime`, stubbed until then) | **yes** | On the phone over adb: LFM2.5-350M Q4_K_M loads and streams; cancel stops within one token; prefix restore gives the same tokens as a full prompt at temperature 0; the benchmark records load ms, time to first token, tok/s and peak RSS over 20 briefs; a fake low-RAM signal gives template mode; llama.cpp source untouched |
| **A8b** | Move the LLM into a `:llm` bound service (AIDL with oneway token callbacks) | `:llm` | A8 | yes | Killing the `:llm` process mid-stream gives a `status: template` event and a complete template explanation; the app never crashes (D7) |
| **A9** | Storage: SQLiteOpenHelper with the verbatim migrations, repositories, settings store, narration and analysis caches | `:data` | A0, A6 types | yes (device tests) | Migrations 001…009 apply on a fresh database and are idempotent; repository round trips pass on the phone (or with sqlite-jdbc on the host, if approved) |
| **A10** | Learning logic: review job (resumable, quick review), cards from review, SM-2, due list, grading, stats, Socratic rounds and hints | `:coach` + `:data` | A6, A7, A9 | no (yes for device tests) | Review progress order, cancel and resume match the desktop fake-engine tests; hint payloads never contain the destination square (property test over all fixtures); SM-2 sequences equal; answers withheld until graded; cards deduplicated by FEN |
| **A11** | Model store and diagnostics backends: SAF import with SHA-256, manifest check, activate, delete, licence-acceptance flag, RAM check; engine and CPU diagnostics; licence and notice texts (GPLv3 + Stockfish source offer, llama.cpp MIT, LFM licence, CC0 pieces) | `:llm` + `:data` | A8, A9 | yes | Importing the 350M GGUF verifies against the manifest hash; a changed file reports "changed" and cannot be activated; diagnostics report `asimddp`/`i8mm`, RAM, net hash and engine version |

### 6.3 Integration: swapping fakes for real implementations

Each step changes the `AppContainer` binding (and Gradle module dependencies) in `:app`, nothing in the screens. The port worker makes the change and luna-14 reviews it, unless the orchestrator assigns it to luna-14. Any interface addition from 2.1.1 is agreed with luna-14 first.

| # | Binding | Needs | Acceptance criteria (on the phone over adb) |
| --- | --- | --- | --- |
| **I1** | `ChessGame` ← `:coach` | A2, A3 + the Analyze screen | Moves, legal-move dots, SAN, FEN/PGN import and side lines work with no fake; the screens are unchanged |
| **I2** | `EngineAnalysis` ← `:engine` (analysis, threats, Play) | A4, A5 + the Analyze and Play screens | A pasted FEN shows 3 lines deepening to 18; a move aborts the old search and the engine is idle within 500 ms; Play answers at the chosen strength |
| **I3** | `Narrator` ← `:coach` pipeline + `:llm` runtime | A7 (template only), then A8 + the Explain panel | Template mode works with no model; hybrid and model modes stream tokens; changing position cancels within 100 ms; nothing unverified is displayed |
| **I4** | `ReviewRepository` (incl. `games`/`importPgn`) ← `:data` + `:engine` + `:coach` | A9, A10 + the Games and Review screens | A 40-move game reviews with live progress; tapping a blunder dot jumps to the ply; killing the app mid-review resumes; sharing a PGN from another app opens the import |
| **I5** | `DeckRepository` + `SocraticCoach` ← `:data` + `:coach` | A10 + the Learn and Train screens | Cards from a review appear as due; grading reschedules them; Socratic hints respect the score caps and the reveal narrates |
| **I6** | `SettingsStore` + `ModelStore` ← `:data` + `:llm` | A9, A11 + the Settings screen | Settings persist across restarts; importing and activating a model changes the narrator mode badge |

### 6.4 Afterwards

| # | Deliverable | Depends on | Acceptance criteria |
| --- | --- | --- | --- |
| **A17** | Play release: R8, release signing config (no keys in git; Play App Signing), `:enginenet` install-time asset pack, `bundleRelease` AAB, size report (base module and pack), 16 KB alignment check of every `.so`, merged-manifest check for no `INTERNET`, Data safety answers (no data collected), About/source offer, large-screen pass, dark mode, accessibility pass (with luna-14). Requires A8b (D7) | I1–I6, A8b | `bundleRelease` succeeds; base module under 200 MB compressed, the strictest published limit (expected 25–40 MB); a universal APK with the pack installs over adb and the engine starts from the pack's net with no network; `llvm-readelf -l` shows `0x4000` alignment for every native library; cold start under 1.5 s on the user's phone |
| **A18** | (optional) llama.cpp CPU performance study: `GGML_CPU_ALL_VARIANTS` (i8mm kernels), OpenMP on/off. The second Stockfish variant is gone (D14), and Q4_0 is evaluated only for HTP in A22 (D18) | A8, I3 | A table of time to first token, tok/s, RSS and APK delta per option, plus a recommendation |

### 6.5 Acceleration and device tuning (settled D13–D19; details in `android/docs/NPU-RESEARCH.md` §4–5)

Strict order for the LLM spikes: **A8 (CPU numbers on the phone) → A21 (Adreno OpenCL) → A22 (Hexagon NPU)**. A22 runs even if CPU/GPU already meet the targets (D16). Each spike is optional for the product: if it fails, the backend stays disabled, and the CPU path and template mode are unchanged.

| # | Deliverable | Module | Depends on | Heavy | Acceptance criteria |
| --- | --- | --- | --- | --- | --- |
| **A19** | `DeviceProfile` collector (SoC, CPU features, core clusters, RAM/thermal, OpenCL device name, `libcdsprpc.so` presence, HTP arch guess) shown in Diagnostics, plus `tools/android-bench/` adb scripts (identification, SF and LLM runners, CSV output) | `:llm`/`:engine` + `tools/` | A0; A5 for SF steps; A8 for LLM steps | no | Identification output recorded for the user's OnePlus (exact SoC read via `getprop ro.soc.model`); Diagnostics shows SoC, HTP arch guess, OpenCL presence and core clusters; on a non-Snapdragon profile (fixture) the chain starts at `CPU`; scripts produce a CSV |
| **A20** | Stockfish CPU tuning (D13): the `armv8-dotprod` binary from A5 (D14), bench SF-1…SF-4 from NPU-RESEARCH §4.2, `Threads`/`Hash` defaults per device class (from core clusters, not SoC names), thermal-headroom thread drop, optional big-core affinity experiment (C5) from our JNI code | `:engine` | A5, A19 | yes (one SF build at most) | Bench table for the user's phone; the binary runs `uci`/`bench` on the device; defaults chosen from the data and documented per class (flagship / mid-range / little-core-heavy); no Stockfish source change (`git status` clean); no PGO (D19) |
| **A21** | Adreno OpenCL spike (D15): llama.cpp b8855 `GGML_OPENCL=ON` behind `luna.llmOpenCl`, LLM-1/LLM-2/SYS-1 from NPU-RESEARCH §4.2. **The Khronos OpenCL headers + ICD loader download is approved when A21 starts**; report the exact files and sizes before fetching. Q4_K_M only (D18) | `:llm` | **A8 numbers from the phone**, A8b recommended, A19; phone must report an Adreno 7xx/8xx | yes | LFM2.5-350M runs with all layers on the GPU **from the app**, not only over adb; ≥ 95% top-1 agreement with CPU over 20 briefs at temperature 0; pp/tg and SYS-1 recorded next to the A8 CPU numbers; a forced driver failure falls back to CPU without an app crash; default build unchanged with the flag off |
| **A22** | Hexagon NPU spike (D16, D17, D18): `GGML_HEXAGON=ON` behind `luna.llmHexagon`, LLM-3 + SYS-1 on a user-imported Q4_0 GGUF. **Step 1, before any download:** report exactly what is needed and its size. Known so far: llama.cpp b8855 docs use the prebuilt Docker toolchain `ghcr.io/snapdragon-toolchain/arm64-android:v0.3` (Docker Desktop 29.1.2 is installed), which bundles the Hexagon SDK 6.4.0.2 Community Edition, so **no Qualcomm-account SDK install** is needed; 1.87 GiB compressed, `linux/amd64` (emulated on this Mac). **Then wait for the orchestrator's GO** with the size. The Q4_0 file is the user's import, quality-tested on the desktop harness first. Never bundle QNN/vendor libraries; `dlopen` `libcdsprpc.so` only | `:llm` | A21 results, orchestrator GO; Snapdragon 8 Gen 2 or newer (HTP v73+) | yes (Docker, x86-64 emulation) | Size report delivered before any pull; the HTP session opens **inside the app** (unsigned PD) on the user's phone; LFM2.5 Q4_0 generates; agreement, speed and graph splits recorded (LFM2 `CONCAT` runs on the CPU); clean fallback when the session fails; nothing proprietary ends up in the APK (`unzip -l` check) |
| **A23** | `BackendSelector` (2.4.1): ordered chain HTP → OpenCL → CPU → template, golden probe, crash marking per fingerprint, "Accelerator: Auto / CPU only" setting, thermal-aware `nThreads` | `:llm` | A8b, A19, and the A21/A22 outcomes (works with neither) | no (yes for device tests) | Killing the `:llm` process during a GPU/NPU probe marks that backend bad and the next request uses CPU; a phone with no `libOpenCL.so`/`libcdsprpc.so` (fixture profile) goes straight to CPU with no probe delay; the setting persists; template fallback unchanged |

**Parallel lanes** (at most 3 Android workers at once because of heat, with the build lock shared):

- **luna-14 lane:** A0, then the screens against fakes.
- **Core lane:** A1 can start **now**, in parallel with A0, since it needs no Gradle. Then A2 → (A3 ∥ A4) → A6 → A7 → A10, all light JVM work.
- **Native lane:** A5 and A8 start once A0 has landed (they add modules to luna-14's Gradle build). Their builds take turns through the lock.
- **Data lane:** A9 after A0 and A6's types, then A11.
- **Integration:** I1 → I2 → I3 → (I4 → I5) ∥ I6, each when both its port and its screen exist.
- **Acceleration lane:** A19 once A0 lands (its SF/LLM steps wait for A5/A8); A20 after A5 (luna-17 builds A5 with `armv8-dotprod` + `NNUE_EMBEDDING_OFF`); A8 → **A21 → A22** strictly in that order (A22 only after its size report gets a GO); A23 after A8b. All heavy steps share the build lock.

So the first wave is **A0 (luna-14) + A1**, the second is **A2 + A5** (one heavy) alongside luna-14's screens, and the third is **A4 + A8 + A9**.

## 7. Risks

| Risk | Mitigation |
| --- | --- |
| A 138 MB net per Stockfish process is heavy on 4 GB phones | Pool size 1, Hash 32 MB, engine killed when the app is in the background, template narration on low RAM |
| The rules core disagrees with chessops on edge cases (castling encoding, en-passant legality, SAN disambiguation) | Perft plus exported legal-move lists for every fixture FEN |
| The LFM2 hybrid architecture blocks partial KV reuse | State save and restore of the prefix per level (A8 must prove it); otherwise re-evaluate the prefix |
| A native crash in llama.cpp kills the app | A8b's `:llm` process; template fallback |
| The 350M model's prose fails the post-check often | Hybrid default, three attempts, template fallback, and the desktop harness decides the default (D3) |
| Using a dev Stockfish (`feb944e2`) rather than a release | Settled (D4): keep it, pinned in `SOURCE_COMMIT` and the About screen; switching to a tagged release later is a rebuild only |
| Android 16 ignores portrait locks on large screens | Two-pane layout from A11 |
| Disk runs out on the Mac during builds | `heavy.sh` 6 GiB floor, net never in debug APKs, Gradle cache off, NDK cleanup (D10) |
| The Mac overheats | One heavy step at a time, 3 Ninja/make jobs, 3 Gradle workers, thermal check before each heavy step |
| The `:core` interfaces (written for fakes) miss something the real implementations need, such as cancellation, progressive analysis or event streams | 2.1.1 lists the needs up front; additions are agreed with luna-14 before each I-step; the screens only ever see `:core` |
| LFM licence terms limit distribution on Play | The model is never bundled; users import it, and the app works fully with no model (D1, D6) |
| Play rejects the app over native code (16 KB pages) or permissions | 16 KB link flags on both native builds, `llvm-readelf` check and a merged-manifest `INTERNET` check in A17 |
| The net is stored twice on the phone (asset pack + `filesDir` copy, about 277 MB) | Accepted: Stockfish needs a file path. Revisit only if users complain about install size |
| GPU/NPU drivers differ by OEM firmware and crash or give wrong tokens; the plan overfits the user's Snapdragon phone | Every accelerator is optional and probe-gated in the `:llm` process, with crash marking per fingerprint (A23); the CPU path is the tested baseline and must meet the targets alone; non-Snapdragon phones start at `CPU` |
| Phones without dotprod (pre-2018 cores) cannot run the `armv8-dotprod` binary | `asimddp` check before starting the engine (`unsupported_cpu`, no crash); a plain `armv8` build later if needed (D14); Play device-catalogue exclusion meanwhile |
| The A22 toolchain image is x86-64 only and runs emulated on Apple Silicon (slow, hot, multi-GB) | Size report first, orchestrator GO, one heavy step at a time under `heavy.sh`; the spike is dropped if it is impractical, with no effect on the product |

## 8. Decisions

**Settled (Dec 10, 2026, by the user through the orchestrator):**

| # | Decision | Where it shows up |
| --- | --- | --- |
| **D1** | **GPLv3, aiming for the Google Play Store.** The net ships in an install-time asset pack; the LFM model is never bundled and the user imports it | 0, 2.2 (items 6, 8), 2.7, A17 |
| **D2** | JDK 17 via `brew install openjdk@17` and Gradle's AndroidX/Compose/Kotlin downloads are approved. The A0 worker (luna-14) does this | 1, 5.1, A0 |
| **D3** | Narrator defaults to `hybrid` for LFM2.5-350M until the desktop harness passes `model`. Q4_0 only for the NPU path, per D18 | 2.4, D18 |
| **D4** | Keep Stockfish dev `feb944e2`. No second non-dotprod binary for now (see D14) | 2.2 (items 3, 4) |
| **D5** | llama.cpp: a single `armv8.2-a+dotprod` CPU variant; all-variants is only studied in A18 | 2.4, A18 |
| **D6** | **No `INTERNET` permission in v1.** Games arrive by paste, file picker or share sheet (including from the Lichess and chess.com apps); the model by file import. Install-time asset packs need no permission | 0, 2.6, 2.7, 3.7 |
| **D7** | The LLM runs in a separate `:llm` process (A8b) before any public build | 2.1, 2.4, A8b, A17 |
| **D8** | HumanVsEngine later, not in v1. The Play tab uses Stockfish `UCI_Elo` / `Skill Level`. **Changed 2026-12-30:** Maia 1100–1900 can be played against; `:engine` evaluates the networks in Kotlin (`engine/maia`), without lc0 | 3.3, 4.2 |
| **D9** | Opening names from the CC0 lichess-org/chess-openings data, **done**: vendored at `vendor/chess-openings/` (commit `48a8c0e7`, 3,865 rows, CC0 1.0 `COPYING.txt`, `SOURCE.md`), for both desktop and Android | 3.2 |
| **D10** | Delete NDK 27.0.12077973 and 27.1.12297006 (4.8 GB), keeping 27.3. **Done 2026-12-10** after the orchestrator's GO; free space went from about 10 GiB to about 15 GiB. Pin `ndkVersion = "27.3.13750724"` | 5.1 |
| **D11** | Testing is on the user's own arm64 phone over USB with `adb`. **No emulator.** A0 acceptance is `assembleDebug`, then `adb install` and launch when the phone is connected | 6 |
| — | **Ownership:** luna-14 owns A0 and every screen (`:app`, `:core`, package `app.luna.chess`). The native and port work runs in `:coach`, `:engine`, `:llm`, `:data` and `:enginenet` behind the `:core` interfaces | 2.1, 6 |

**Settled (Dec 11, 2026, by the user through the orchestrator, on `android/docs/NPU-RESEARCH.md`):**

| # | Decision | Where it shows up |
| --- | --- | --- |
| — | **Test phone:** the user's OnePlus with a Snapdragon SoC (exact SoC read over adb in A19). **Generalise:** every accelerator path is optional, and the app must run well on any arm64 phone (Tensor, Dimensity, Exynos) through the chain HTP → OpenCL GPU → CPU → template | 0, 2.4.1, A19, A23 |
| **D13** | No NPU/GPU work for Stockfish; it stays on the CPU, and the effort goes to CPU tuning (A20) | 0, 2.4.1, A20 |
| **D14** | **Revised 2026-12-11:** Stockfish ships as `ARCH=armv8-dotprod` + `NNUE_EMBEDDING_OFF` now, with a plain `armv8` binary later if needed. `arm64-universal` was rejected by A5: it ignores `NNUE_EMBEDDING_OFF` and always embeds the 138 MB net (`universal/nnue_embed.cpp`; NDK 27.3 clang 18 has no `#embed`, so it hexdumps a ~550 MB literal) | 0, 2.2 (items 3, 4), A5, A20 |
| **D15** | Yes: run the Adreno OpenCL spike (A21) after A8 has CPU numbers from the phone. The small OpenCL headers/ICD loader download is approved when A21 starts | 2.4.1, 5.1, A21 |
| **D16** | Yes: try the Hexagon NPU spike (A22), even if CPU/GPU meet the targets. Order A8 → A21 → A22. Before any download, A22 reports exactly what it needs and its size, then waits for the orchestrator's GO (llama.cpp's docs use a prebuilt Docker toolchain, `ghcr.io/snapdragon-toolchain/arm64-android:v0.3`, 1.87 GiB compressed; Docker Desktop 29.1.2 is installed) | 2.4.1, 5.1, A22 |
| **D17** | Option (a): never bundle Qualcomm QNN/vendor libraries; only `dlopen` the phone's system libraries. The spike ships nothing proprietary | 2.4.1, A21, A22 |
| **D18** | Keep Q4_K_M for CPU and GPU. For A22 only, the user may import a second Q4_0 file, quality-tested on the desktop harness first | 2.4, 2.4.1, A18, A22 |
| **D19** | No on-device PGO (or host PGO) for now | 2.2 (item 4), 5.3, A20 |
| **D22** | **`minSdk 30`, `compileSdk 36`, `targetSdk 36`** for every module (replaces the spec's earlier `minSdk 29` and the A0 skeleton's 26/35). Reasons: (1) Google Play has required new apps and updates to target API 36 since 2026-08-31 (extensions ended 2026-11-01), and compileSdk must be ≥ target; (2) the verbatim desktop SQL uses UPSERT (SQLite 3.24) and a window function (3.25), and Android's system SQLite is 3.22 on API 28–29 but 3.28 on API 30; (3) Stockfish's `COMP=ndk` build uses `aarch64-linux-android29-clang++`, so the engine needs API 29+ regardless. 16 KB page support is required by the target-35+ rule, not by minSdk, and is covered by the link flags and A17's check. Cost: Android 10 phones are dropped. Rejected: rewriting the three queries (breaks SQL parity) or bundling SQLite (`androidx.sqlite:sqlite-bundled`, +1–2 MB native). AGP is bumped from 8.7.3 to a release that supports compileSdk 36 (luna-14 confirms the version) | 0, 2.5, A0 |

**Still open:**

| # | Decision | Recommendation |
| --- | --- | --- |
| **D12** | Which desktop commit is the parity reference: local `main` (`c199cb4`) or `ao/stockfish/lichess-board-features` (`3a31990`)? The A1 worker on `ao/android/parity` needs this | Whatever is merged to `main` when A1 starts; the SHA is recorded in `parity/MANIFEST.json` |
| **D20** | (Was D13 before the NPU decisions took D13–D19.) Play Console account, app name and listing text, and whether to show "Lichess"/"chess.com" by name anywhere (share-sheet help text). The app's own branding must not resemble either | Decide at A17. Refer to "other chess apps" in UI text |
| **D21** | Whether a Hexagon skel built with the Hexagon SDK (Community Edition) may ever ship in a release build, under D17 and GPLv3. It only matters if A22 succeeds | Decide after A22, with the SDK licence text in hand; until then the HTP flag stays off in release builds |
