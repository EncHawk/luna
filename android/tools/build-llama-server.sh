#!/bin/sh
# Build llama.cpp's own llama-server for Android, unmodified, the way build-stockfish.sh builds Stockfish.
#
#   build-llama-server.sh --checkout DIR --work DIR --out DIR --ndk DIR --cmake DIR --props FILE [--jobs 3]
#
# The checkout is only read. Two CPU variants are built and shipped as executables named lib*.so, because
# Android only allows exec from nativeLibraryDir:
#   libllama-server.so        armv8.2-a+dotprod        every phone the app supports
#   libllama-server-i8mm.so   +i8mm                    2022+ SoCs: much faster prompt processing
# The app picks one from /proc/cpuinfo (LlamaServer.executable).
set -eu
die() { echo "build-llama-server: error: $*" >&2; exit 1; }
CHECKOUT='' WORK='' OUT='' NDK='' CMAKE='' PROPS='' JOBS=3
while [ $# -gt 0 ]; do
  case "$1" in
    --checkout) CHECKOUT=$2 ;; --work) WORK=$2 ;; --out) OUT=$2 ;; --ndk) NDK=$2 ;;
    --cmake) CMAKE=$2 ;; --props) PROPS=$2 ;; --jobs) JOBS=$2 ;; *) die "unknown argument: $1" ;;
  esac
  shift 2
done
[ -n "$CHECKOUT" ] && [ -n "$WORK" ] && [ -n "$OUT" ] && [ -n "$NDK" ] && [ -n "$CMAKE" ] && [ -f "$PROPS" ] || die "missing arguments"
case "$JOBS" in 1|2|3|4) ;; *) die "--jobs must be 1-4" ;; esac
prop() { v=$(sed -n "s/^$1=//p" "$PROPS" | head -n 1); [ -n "$v" ] || die "$PROPS has no $1"; printf '%s' "$v"; }
[ "$(shasum -a 256 "$CHECKOUT/include/llama.h" | cut -d ' ' -f 1)" = "$(prop llama.headerSha256)" ] || die "$CHECKOUT is not llama.cpp $(prop llama.commit)"

mkdir -p "$WORK/src" "$OUT/arm64-v8a"
rsync -a --delete --exclude '.git' --exclude '/build' --exclude '/models' --exclude '/media' --exclude '/docs' \
  --exclude '/llama-*' --exclude '/tools/server/webui' --exclude '/tools/server/public' --exclude '/tools/server/tests' \
  "$CHECKOUT/" "$WORK/src/"
READELF="$NDK/toolchains/llvm/prebuilt/darwin-x86_64/bin/llvm-readelf"
STRIP="$NDK/toolchains/llvm/prebuilt/darwin-x86_64/bin/llvm-strip"

build() { # name cpu-arch
  "$CMAKE/bin/cmake" -S "$WORK/src" -B "$WORK/$1" -G Ninja -DCMAKE_MAKE_PROGRAM="$CMAKE/bin/ninja" \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-30 \
    -DANDROID_STL=c++_static -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_EXE_LINKER_FLAGS="-Wl,-z,max-page-size=16384 -Wl,--gc-sections" -DBUILD_SHARED_LIBS=OFF \
    -DLLAMA_BUILD_COMMON=ON -DLLAMA_BUILD_TOOLS=ON -DLLAMA_BUILD_SERVER=ON -DLLAMA_BUILD_WEBUI=OFF \
    -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF -DLLAMA_OPENSSL=OFF \
    -DLLAMA_BUILD_NUMBER="$(prop llama.build)" -DLLAMA_BUILD_COMMIT="$(prop llama.commit)" \
    -DGGML_NATIVE=OFF -DGGML_CPU_ARM_ARCH="$2" -DGGML_OPENMP=OFF -DGGML_LLAMAFILE=OFF -DGGML_CPU_KLEIDIAI=OFF > "$WORK/$1-configure.log" 2>&1 \
    || { tail -30 "$WORK/$1-configure.log" >&2; die "cmake failed for $1"; }
  "$CMAKE/bin/ninja" -C "$WORK/$1" -j "$JOBS" llama-server > "$WORK/$1-build.log" 2>&1 || { tail -40 "$WORK/$1-build.log" >&2; die "build failed for $1"; }
  "$STRIP" -o "$OUT/arm64-v8a/lib$1.so" "$WORK/$1/bin/llama-server"
  for a in $("$READELF" -lW "$OUT/arm64-v8a/lib$1.so" | awk '$1 == "LOAD" { print $NF }'); do
    [ "$a" = "0x4000" ] || die "$1: LOAD segment aligned to $a, not 0x4000"
  done
  echo "built lib$1.so $(stat -f %z "$OUT/arm64-v8a/lib$1.so") bytes"
}
build llama-server "$(prop cpu.arch)"
build llama-server-i8mm "$(prop cpu.arch.i8mm)"
