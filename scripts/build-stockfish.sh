#!/bin/sh
# Build the desktop's Stockfish: official sources, unmodified, profile-guided, for this machine's processor.
# It is the same commit the phone app ships (android/engine/stockfish.properties), so both give the same analysis.
#   sh scripts/build-stockfish.sh [checkout]      then set STOCKFISH_PATH=./data/bin/stockfish in .env
# The checkout is only read; everything happens in a temporary copy.
set -eu
die() { echo "build-stockfish: $*" >&2; exit 1; }
ROOT=$(cd "$(dirname "$0")/.." && pwd -P)
SRC=${1:-$HOME/Documents/SF-engine/stockfish}
prop() { sed -n "s/^$1=//p" "$ROOT/android/engine/stockfish.properties" | head -n 1; }
NET=$(prop net.file)
[ "$(git -C "$SRC" rev-parse HEAD)" = "$(prop sf.commit)" ] || die "$SRC is not at $(prop sf.commit)"
[ "$(shasum -a 256 "$SRC/src/$NET" | cut -d ' ' -f 1)" = "$(prop net.sha256)" ] || die "$SRC/src/$NET is missing or damaged"

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
git -C "$SRC" archive HEAD | tar -x -C "$WORK"
cp "$SRC/src/$NET" "$WORK/src/"
# The profile run plays Stockfish's own benchmark, then the compiler optimises for what that run used.
(cd "$WORK/src" && GIT_CEILING_DIRECTORIES="$WORK" make -j4 profile-build ARCH=native \
  GIT_SHA="$(prop sf.gitSha)" GIT_DATE="$(prop sf.gitDate)") > "$WORK/build.log" 2>&1 || { tail -30 "$WORK/build.log" >&2; die "build failed"; }
mkdir -p "$ROOT/data/bin"
# Rename into place: a running app keeps its old engine until it restarts.
cp "$WORK/src/stockfish" "$ROOT/data/bin/stockfish.new"
mv "$ROOT/data/bin/stockfish.new" "$ROOT/data/bin/stockfish"
"$ROOT/data/bin/stockfish" bench 2>&1 | grep -E "Nodes"
echo "built data/bin/stockfish"
