#!/bin/sh
# Build OFFICIAL, UNMODIFIED Stockfish for Android (milestone A5, SPEC-ANDROID.md section 2.2).
#
# The read-only checkout is only ever READ: its sources are copied (rsync, APFS clone for the net)
# into the Gradle build tree, and make runs on the copy. No Stockfish file is edited or added to.
#
#   build-stockfish.sh --step sync|build|all --checkout DIR --work DIR --out DIR \
#                      --ndk DIR --props FILE [--arch armv8-dotprod] [--profile FILE] [--jobs 3]
#
#   --profile is an LLVM profile of Stockfish's own `bench` for this commit, arch and NDK (about +3% speed, same
#   search). To renew it after changing any of them: build with -fprofile-generate and -static, run `bench` on an
#   arm64 Linux or Android, then `llvm-profdata merge`. The source stays unmodified.
#
#   sync   copy src/ scripts/ Copying.txt AUTHORS README.md into WORK/sf-src, clone the net,
#          check the commit and the net's SHA-256, write WORK/sf-src/SOURCE_COMMIT.
#   build  make build + strip in WORK/sf-src/src under a macOS sandbox that denies all network
#          access and all writes to the checkout; then copy the executable to
#          OUT/arm64-v8a/libstockfish.so, check 16 KB LOAD alignment, write WORK/stockfish-build.txt.
set -eu

die() { echo "build-stockfish: error: $*" >&2; exit 1; }
log() { echo "build-stockfish: $*"; }

STEP=all CHECKOUT='' WORK='' OUT='' NDK='' PROPS='' ARCH=armv8-dotprod PROFILE_DATA='' JOBS=3
while [ $# -gt 0 ]; do
  case "$1" in
    --step) STEP=$2; shift 2 ;;
    --checkout) CHECKOUT=$2; shift 2 ;;
    --work) WORK=$2; shift 2 ;;
    --out) OUT=$2; shift 2 ;;
    --ndk) NDK=$2; shift 2 ;;
    --props) PROPS=$2; shift 2 ;;
    --arch) ARCH=$2; shift 2 ;;
    --profile) PROFILE_DATA=$2; shift 2 ;;
    --jobs) JOBS=$2; shift 2 ;;
    *) die "unknown argument: $1" ;;
  esac
done
[ -n "$CHECKOUT" ] && [ -n "$WORK" ] && [ -n "$PROPS" ] || die "--checkout, --work and --props are required"
[ -f "$PROPS" ] || die "missing $PROPS"
case "$STEP" in sync|build|all) ;; *) die "--step must be sync, build or all" ;; esac
# Heat rule (spec section 5.3): never more than 3 make jobs.
case "$JOBS" in 1|2|3) ;; *) die "--jobs must be 1, 2 or 3" ;; esac
# arm64-universal is not allowed here: in feb944e2 it ignores -DNNUE_EMBEDDING_OFF and embeds the net.
case "$ARCH" in armv8-dotprod|armv8) ;; *) die "unsupported --arch $ARCH (allowed: armv8-dotprod, armv8)" ;; esac

prop() { v=$(sed -n "s/^$1=//p" "$PROPS" | head -n 1); [ -n "$v" ] || die "$PROPS has no $1"; printf '%s' "$v"; }

CHECKOUT=$(cd "$CHECKOUT" && pwd -P)
mkdir -p "$WORK"
WORK=$(cd "$WORK" && pwd -P)
case "$WORK/" in "$CHECKOUT"/*) die "work dir must be outside the checkout" ;; esac
SF_SRC="$WORK/sf-src"
NET=$(prop net.file)
NET_SHA=$(prop net.sha256)
NET_SIZE=$(prop net.size)

file_size() { stat -f %z "$1"; }
sha256() { shasum -a 256 "$1" | cut -d ' ' -f 1; }

do_sync() {
  head=$(git -C "$CHECKOUT" rev-parse HEAD)
  [ "$head" = "$(prop sf.commit)" ] || die "checkout HEAD is $head, expected $(prop sf.commit)"
  [ -f "$CHECKOUT/src/$NET" ] || die "net $CHECKOUT/src/$NET is missing (the build never downloads it)"

  mkdir -p "$SF_SRC/src" "$SF_SRC/scripts"
  # Build outputs, host objects, make command records and the net are excluded. Excluded files in the
  # copy are kept by --delete, so incremental make still works.
  rsync -a --delete \
    --exclude '*.o' --exclude '*.d' --exclude '*.gcda' --exclude '*.profraw' --exclude '*.profdata' \
    --exclude '*.nnue' --exclude '.*.cmd' --exclude '/stockfish' --exclude '/temp_builds' \
    --exclude 'universal/network_dump.inc' --exclude '.git' \
    "$CHECKOUT/src/" "$SF_SRC/src/"
  rsync -a --delete "$CHECKOUT/scripts/" "$SF_SRC/scripts/"
  for f in Copying.txt AUTHORS README.md; do cp -p "$CHECKOUT/$f" "$SF_SRC/$f"; done

  # Clone the 138 MB net (APFS clonefile: no extra disk). Re-clone only when it changed.
  dst="$SF_SRC/src/$NET"
  if [ ! -f "$dst" ] || [ "$(file_size "$dst")" != "$(file_size "$CHECKOUT/src/$NET")" ] \
     || [ "$dst" -ot "$CHECKOUT/src/$NET" ]; then
    rm -f "$dst"
    cp -c -p "$CHECKOUT/src/$NET" "$dst"
  fi
  printf '%s\n' "$head" > "$SF_SRC/SOURCE_COMMIT"
  log "synced $head into $SF_SRC"
}

check_net() {
  # Guard against downloads: net.sh only fetches when the file is missing or fails its SHA check.
  [ -f "$SF_SRC/src/$NET" ] || die "net missing from the build tree; run --step sync"
  [ "$(file_size "$SF_SRC/src/$NET")" = "$NET_SIZE" ] || die "net size is not $NET_SIZE"
  got=$(sha256 "$SF_SRC/src/$NET")
  [ "$got" = "$NET_SHA" ] || die "net SHA-256 is $got, expected $NET_SHA"
  case "$NET" in "nn-$(printf '%s' "$got" | cut -c 1-12).nnue") ;; *) die "net name does not match its hash" ;; esac
}

do_build() {
  [ -n "$OUT" ] && [ -n "$NDK" ] || die "--out and --ndk are required for --step build"
  [ -f "$SF_SRC/SOURCE_COMMIT" ] || die "build tree not synced; run --step sync"
  check_net
  TOOLBIN="$NDK/toolchains/llvm/prebuilt/darwin-x86_64/bin"
  [ -x "$TOOLBIN/aarch64-linux-android29-clang++" ] || die "NDK clang not found in $TOOLBIN"
  [ -x "$TOOLBIN/llvm-readelf" ] || die "llvm-readelf not found in $TOOLBIN"

  # Belt and braces next to the sandbox: curl/wget shims that refuse to run.
  SHIM="$WORK/no-network-bin"
  mkdir -p "$SHIM"
  for t in curl wget; do
    printf '#!/bin/sh\necho "build-stockfish: %s blocked: the build must not use the network" >&2\nexit 1\n' "$t" > "$SHIM/$t"
    chmod +x "$SHIM/$t"
  done

  PROFILE="$WORK/no-network.sb"
  cat > "$PROFILE" <<EOF
(version 1)
(allow default)
(deny network*)
(deny file-write* (subpath "$CHECKOUT"))
EOF

  # GIT_*: the copy sits inside the luna repo, so the Makefile's own `git rev-parse HEAD` would read
  # luna's commit (and `git update-index` would touch luna's index). GIT_CEILING_DIRECTORIES stops git
  # discovery above the copy; the values Stockfish would have derived come from the pinned checkout.
  cxxflags=-DNNUE_EMBEDDING_OFF pgo='non-PGO make build'
  if [ -n "$PROFILE_DATA" ]; then
    [ -f "$PROFILE_DATA" ] || die "missing profile $PROFILE_DATA"
    cxxflags="$cxxflags -fprofile-use=$PROFILE_DATA" pgo="PGO, profile sha256 $(sha256 "$PROFILE_DATA")"
  fi
  set -- ARCH="$ARCH" COMP=ndk \
    EXTRACXXFLAGS="$cxxflags" \
    EXTRALDFLAGS=-Wl,-z,max-page-size=16384 \
    GIT_SHA="$(prop sf.gitSha)" GIT_DATE="$(prop sf.gitDate)"
  log "make -j$JOBS build $*"
  ( cd "$SF_SRC/src" && \
    env PATH="$SHIM:$TOOLBIN:/usr/bin:/bin:/usr/sbin:/sbin" GIT_CEILING_DIRECTORIES="$SF_SRC" \
      sandbox-exec -f "$PROFILE" make -j"$JOBS" build "$@" && \
    env PATH="$SHIM:$TOOLBIN:/usr/bin:/bin:/usr/sbin:/sbin" GIT_CEILING_DIRECTORIES="$SF_SRC" \
      sandbox-exec -f "$PROFILE" make strip "$@" )

  exe="$SF_SRC/src/stockfish"
  [ -f "$exe" ] || die "make produced no executable"
  mkdir -p "$OUT/arm64-v8a"
  cp -p "$exe" "$OUT/arm64-v8a/libstockfish.so"
  lib="$OUT/arm64-v8a/libstockfish.so"

  # 16 KB pages (Play, Android 15+): every LOAD segment must be aligned to 0x4000.
  hdr=$("$TOOLBIN/llvm-readelf" -h "$lib")
  printf '%s\n' "$hdr" | grep -q 'Machine:.*AArch64' || die "libstockfish.so is not AArch64"
  loads=$("$TOOLBIN/llvm-readelf" -lW "$lib" | awk '$1 == "LOAD" { print $NF }')
  [ -n "$loads" ] || die "no LOAD segments found"
  for a in $loads; do [ "$a" = "0x4000" ] || die "LOAD segment aligned to $a, not 0x4000"; done
  embedded=no
  [ "$(file_size "$lib")" -gt 50000000 ] && embedded=yes
  [ "$embedded" = no ] || die "libstockfish.so is $(file_size "$lib") bytes: the net was embedded"

  {
    echo "commit=$(cat "$SF_SRC/SOURCE_COMMIT")"
    echo "arch=$ARCH"
    echo "ndk=$NDK"
    echo "flags=COMP=ndk EXTRACXXFLAGS=-DNNUE_EMBEDDING_OFF EXTRALDFLAGS=-Wl,-z,max-page-size=16384 ($pgo)"
    echo "size_bytes=$(file_size "$lib")"
    echo "sha256=$(sha256 "$lib")"
    echo "load_alignment=$(printf '%s' "$loads" | tr '\n' ' ')"
    echo "elf_type=$(printf '%s\n' "$hdr" | sed -n 's/^ *Type: *//p')"
    echo "interpreter=$("$TOOLBIN/llvm-readelf" -lW "$lib" | sed -n 's/.*Requesting program interpreter: \(.*\)]/\1/p')"
  } > "$WORK/stockfish-build.txt"
  log "built $lib"
  cat "$WORK/stockfish-build.txt"
}

case "$STEP" in
  sync) do_sync ;;
  build) do_build ;;
  all) do_sync; do_build ;;
esac
