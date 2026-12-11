#!/bin/sh
# A5 on-device acceptance (SPEC-ANDROID.md 6.2): runs the packaged libstockfish.so on the phone over adb.
#
#   tools/device-engine-smoke.sh APK NET [OUT_DIR]
#     APK  app-debug.apk containing lib/arm64-v8a/libstockfish.so
#     NET  nn-6abd563d6cfa.nnue (debug APKs never contain it; it is pushed once and copied with run-as)
#
# Checks: uci -> uciok with the pinned `id name`; `go depth 18` on startpos -> bestmove; records peak RSS
# (VmHWM), nps at depth 18, and `bench` (default: 16 MB hash, 1 thread, depth 13).
# Exit codes: 0 pass, 1 fail, 2 PENDING (no phone connected; not a failure, spec 6).
#
# Note: commands run as the app's uid through `run-as` (debuggable builds only). That proves the
# executable, its extraction to nativeLibraryDir and the net path; the exec from the app process's own
# ProcessBuilder is exercised by the I2 integration step.
set -eu
PKG=app.luna.chess
APK=${1:?usage: device-engine-smoke.sh APK NET [OUT_DIR]}
NET=${2:?usage: device-engine-smoke.sh APK NET [OUT_DIR]}
OUT=${3:-/tmp/luna-a5-device}
HERE=$(cd "$(dirname "$0")" && pwd -P)
PROPS="$HERE/../engine/stockfish.properties"
prop() { sed -n "s/^$1=//p" "$PROPS" | head -n 1; }
VERSION_ID=$(prop sf.versionId)
NET_NAME=$(prop net.file)
NET_SHA=$(prop net.sha256)
ADB=${ADB:-adb}

n=$("$ADB" devices | awk 'NR > 1 && $2 == "device"' | wc -l | tr -d ' ')
if [ "$n" != 1 ]; then
  echo "PENDING: expected exactly one adb device, found $n (connect the phone over USB and allow debugging)"
  exit 2
fi
abi=$("$ADB" shell getprop ro.product.cpu.abi | tr -d '\r')
[ "$abi" = arm64-v8a ] || { echo "FAIL: device ABI is $abi"; exit 1; }
[ "$(basename "$NET")" = "$NET_NAME" ] || { echo "FAIL: NET must be $NET_NAME"; exit 1; }
mkdir -p "$OUT"

"$ADB" install -r "$APK" >/dev/null
LIBDIR=$("$ADB" shell dumpsys package "$PKG" | tr -d '\r' | sed -n 's/^ *legacyNativeLibraryDir=//p' | head -n 1)/arm64
EXE="$LIBDIR/libstockfish.so"
"$ADB" shell ls -l "$EXE" | tee "$OUT/exe.txt"

# Net: push once to /data/local/tmp, copy into the app's filesDir/engine (spec 2.2 item 6).
if [ "$("$ADB" shell "stat -c %s /data/local/tmp/$NET_NAME 2>/dev/null" | tr -d '\r')" != "$(stat -f %z "$NET")" ]; then
  "$ADB" push "$NET" "/data/local/tmp/$NET_NAME"
fi
"$ADB" shell run-as "$PKG" sh -c "'mkdir -p files/engine && cp /data/local/tmp/$NET_NAME files/engine/$NET_NAME'"
dev_sha=$("$ADB" shell run-as "$PKG" sha256sum "files/engine/$NET_NAME" | tr -d '\r' | cut -d ' ' -f 1)
[ "$dev_sha" = "$NET_SHA" ] || { echo "FAIL: net on device has SHA-256 $dev_sha"; exit 1; }

# The on-device driver: feeds UCI through a fifo, waits for bestmove, samples /proc/<pid>/status.
cat > "$OUT/sf-drive.sh" <<'EOF'
set -u
EXE=$1; NET=$2; cd files/engine
rm -f sf.in sf.out; mkfifo sf.in
"$EXE" < sf.in > sf.out 2>&1 &
PID=$!
exec 3> sf.in
printf 'uci\n' >&3
i=0; until grep -q '^uciok' sf.out; do sleep 0.1; i=$((i+1)); [ $i -lt 100 ] || break; done
printf 'setoption name EvalFile value %s\nsetoption name Threads value 1\nsetoption name Hash value 32\nisready\n' "$PWD/$NET" >&3
i=0; until grep -q '^readyok' sf.out; do sleep 0.1; i=$((i+1)); [ $i -lt 300 ] || break; done
printf 'ucinewgame\nposition startpos\ngo depth 18\n' >&3
start=$(date +%s)
i=0; until grep -q '^bestmove' sf.out; do sleep 0.2; i=$((i+1)); [ $i -lt 1500 ] || break; done
end=$(date +%s)
grep -E '^Vm(HWM|RSS)' /proc/$PID/status
echo "elapsed_s $((end - start))"
printf 'quit\n' >&3; exec 3>&-
wait $PID
echo "exit $?"
echo "----- engine output"
cat sf.out
rm -f sf.in sf.out
EOF
"$ADB" push "$OUT/sf-drive.sh" /data/local/tmp/luna-sf-drive.sh >/dev/null
"$ADB" shell run-as "$PKG" sh /data/local/tmp/luna-sf-drive.sh "$EXE" "$NET_NAME" | tr -d '\r' > "$OUT/depth18.txt"

"$ADB" shell run-as "$PKG" sh -c "'cd files/engine && $EXE bench 2>&1'" | tr -d '\r' > "$OUT/bench.txt"

ok=1
grep -qx "id name $VERSION_ID" "$OUT/depth18.txt" || { echo "FAIL: id name is not '$VERSION_ID'"; ok=0; }
grep -qx uciok "$OUT/depth18.txt" || { echo "FAIL: no uciok"; ok=0; }
grep -q '^info string .*'"$NET_NAME" "$OUT/depth18.txt" || echo "note: no 'info string' naming the net"
best=$(grep '^bestmove ' "$OUT/depth18.txt" | tail -n 1)
[ -n "$best" ] || { echo "FAIL: no bestmove for go depth 18"; ok=0; }
grep -q '^info depth 18 ' "$OUT/depth18.txt" || { echo "FAIL: search did not reach depth 18"; ok=0; }
nps18=$(grep '^info depth 18 ' "$OUT/depth18.txt" | tail -n 1 | sed -n 's/.* nps \([0-9]*\).*/\1/p')
{
  echo "device=$("$ADB" shell getprop ro.product.model | tr -d '\r') soc=$("$ADB" shell getprop ro.soc.model | tr -d '\r') sdk=$("$ADB" shell getprop ro.build.version.sdk | tr -d '\r')"
  echo "exe=$EXE"
  echo "bestmove_depth18=$best"
  echo "nps_depth18=$nps18"
  grep -E '^(VmHWM|VmRSS|elapsed_s)' "$OUT/depth18.txt"
  grep -E '^(Total time|Nodes searched|Nodes/second)' "$OUT/bench.txt"
} | tee "$OUT/summary.txt"
[ $ok = 1 ] && { echo PASS; exit 0; }
exit 1
