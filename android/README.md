# Knightly for Android

Knightly is the app; Luna is the coach in it. The package stays `app.luna.chess`, so updates keep the player's games.

One native app (Kotlin, Compose) with the desktop's features.

Testers' game reviews, the Analyze tab and everything Luna says run in [Luna's cloud](../cloud/README.md), at the depth each player set, and need the internet. Play, puzzles, training and openings use the Stockfish on the phone. A build with `-Pluna.onPhone` runs everything, Luna's model included, on the phone; the sections about the model below are for that build.

| Module | What it holds |
| --- | --- |
| `:app` | Screens, navigation, and `services/`: reviews, deck, guess rounds, online import and Luna wired together; `services/cloud/` talks to the cloud |
| `:core` | Contracts the screens use, plus sample services for previews and tests |
| `:coach` | Ports of the desktop's chess, evidence, review, training and Luna prompt/check code, tested against `parity/` recordings |
| `:engine` | Stockfish as a child process (`libstockfish.so`), its pool and the analyzer |
| `:llm` | `llama-server` as a child process, the model download and its background service |
| `:data` | SQLite, with the desktop's migrations |
| `:enginenet` | Stockfish's 138 MB network |

## Luna's model

The model (5.3 GB) is not in the APK. **Settings → Luna model** gets it:

- It first looks for a copy already on the phone and checks it with SHA-256; a good copy is never downloaded again.
- The download runs in a foreground service, so it goes on with the app closed or the screen off. A pause, lost connection, reboot or app update never starts it over: it continues from the bytes already there, after a reboot when the app is next opened.
- It waits for Wi-Fi unless you allow mobile data.
- To copy it over USB instead, turn on **Allow file access** on that screen, copy, then tap **Look again**:

  ```sh
  adb shell mkdir -p /sdcard/Documents/Luna
  adb push models/luna-gemma4-insights-E4B-Q4_K_M.gguf /sdcard/Documents/Luna/
  ```

`llama-server` listens on 127.0.0.1 only, with a random key per start, loads the model with the first question and stops after a few idle minutes. The phone needs an ARM processor with `dotprod`; `LunaGate` holds the memory limits.

## Build and install

The app needs the `luna.cloud` lines in `local.properties` ([cloud/README.md](../cloud/README.md)); without them a release build stops, unless it is made with `-Pluna.onPhone`.

Needs JDK 17, the Android SDK with NDK 27.3.13750724 and CMake 3.22.1, a Stockfish checkout and a llama.cpp checkout (paths: `engine/stockfish.properties`, `llm/llama.properties`).

```sh
export JAVA_HOME=/opt/homebrew/opt/openjdk@17
./gradlew :app:assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

`install -r` keeps games, cards, settings and the model. It only works while the APK is signed with the same key: builds use `~/.android/debug.keystore`, so keep that file. Deleting the app deletes its data, but not the model: once **All files access** is on (Settings → Luna model → Allow file access) it lives in `Documents/Luna`, and a new installation finds it there after the access is given again. Without that access the model stays in the app's own folder and goes with the app.

## Google Play

`./gradlew :app:bundleRelease -Pluna.playBundle` builds the bundle for Google Play. [play/README.md](play/README.md) has the steps, the forms' answers and what that build leaves out.

## Share the app

**Settings → Share Knightly** sends the installed APK with WhatsApp, Telegram or any other app. From the computer, send `app/build/outputs/apk/release/app-release.apk` as a file. The receiver needs Android 11 or newer on a 64-bit ARM phone, opens the file and allows that app to install unknown apps. A shared copy uses the same cloud, so it spends the same credits. Shared copies carry the same signature, so a newer one installs over an older one.

## Tests

```sh
./gradlew :coach:test :core:test :data:testDebugUnitTest :engine:testDebugUnitTest :llm:testDebugUnitTest :app:testDebugUnitTest -x buildLlamaServer -x buildStockfish
```

`:app` runs the real services over real SQLite (Robolectric) and compares reviews and guess rounds with desktop recordings. `ScreensTest` walks through every tab and saves pictures to `app/build/screenshots`. To run Luna's real model on a computer, pass `-Pluna.hostLlamaServer=<llama-server> -Pluna.hostModel=<gguf>` to `:llm:testDebugUnitTest`.

## Not in the phone app

Human-move predictions (Maia can be played against, but the Human move section needs lc0) and the desktop's opening studio.
