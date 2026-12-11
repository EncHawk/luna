#!/bin/sh
# A8 on-device acceptance and benchmark (SPEC-ANDROID.md 2.4 and the A8 row): one command once the phone is on USB.
#
#   tools/device-llm-bench.sh APK [MODEL] [OUT_DIR]
#     APK      app-debug.apk (contains lib/arm64-v8a/libluna_llm.so and the debug-only LlmBenchActivity)
#     MODEL    LFM2.5-350M-Q4_K_M.gguf (default: $LUNA_MODELS_DIR, <repo>/models, then ~/Documents/luna/models).
#              Never bundled in the APK: pushed once to /data/local/tmp and copied into the app's files/ with run-as.
#     OUT_DIR  default /tmp/luna-a8-device
#
# Steps (all at temperature 0, 150 tokens per brief):
#   1. load      load ms, RSS before/after load
#   2. stream    the 20 narrator briefs from android/parity/chat-template.json: TTFT (cold prefix / restored
#                prefix), tok/s, peak RSS (VmHWM)
#   3. cancel    stop after 5 pieces; at most 1 token may be produced after the cancel flag
#   4. prefix    cached-prefix output == whole-prompt output for the first two briefs of each level
#   5. low RAM   a faked isLowRamDevice gives template mode without loading the model
# Exit codes: 0 pass, 1 fail, 2 PENDING (no phone connected; not a failure, spec 6).
set -eu
PKG=app.luna.chess
ACTIVITY=app.luna.chess.llm.LlmBenchActivity
HERE=$(cd "$(dirname "$0")" && pwd -P)
ANDROID_DIR=$(cd "$HERE/.." && pwd -P)
REPO=$(cd "$ANDROID_DIR/.." && pwd -P)
PROPS="$ANDROID_DIR/llm/llama.properties"
prop() { sed -n "s/^$1=//p" "$PROPS" | head -n 1; }
MODEL_FILE=$(prop model.file)
MODEL_SHA=$(prop model.sha256)
ADB=${ADB:-adb}
TIMEOUT_S=${LUNA_BENCH_TIMEOUT_S:-1200}

APK=${1:?usage: device-llm-bench.sh APK [MODEL] [OUT_DIR]}
MODEL=${2:-}
OUT=${3:-/tmp/luna-a8-device}
if [ -z "$MODEL" ]; then
  for d in "${LUNA_MODELS_DIR:-}" "$REPO/models" "$HOME/Documents/luna/models"; do
    if [ -n "$d" ] && [ -f "$d/$MODEL_FILE" ]; then MODEL="$d/$MODEL_FILE"; break; fi
  done
fi
[ -n "$MODEL" ] && [ -f "$MODEL" ] || { echo "FAIL: $MODEL_FILE not found (pass MODEL or set LUNA_MODELS_DIR)"; exit 1; }
[ -f "$APK" ] || { echo "FAIL: no APK at $APK"; exit 1; }

# Host-side checks first, so they also run when no phone is connected.
unzip -l "$APK" | grep -q 'lib/arm64-v8a/libluna_llm.so' || { echo "FAIL: APK lacks lib/arm64-v8a/libluna_llm.so"; exit 1; }
if unzip -l "$APK" | grep -qi '\.gguf'; then echo "FAIL: the APK bundles a GGUF model"; exit 1; fi
host_sha=$(shasum -a 256 "$MODEL" | cut -d ' ' -f 1)
[ "$host_sha" = "$MODEL_SHA" ] || { echo "FAIL: $MODEL has SHA-256 $host_sha, expected $MODEL_SHA"; exit 1; }

mkdir -p "$OUT"
# The 20 briefs (system prompt + worked examples + brief) from the A1 parity fixture.
FIXTURE="$ANDROID_DIR/parity/chat-template.json"
if [ -f "$FIXTURE" ]; then
  cp "$FIXTURE" "$OUT/chat-template.json"
else
  git -C "$REPO" show ao/android/parity:android/parity/chat-template.json > "$OUT/chat-template.json" \
    || { echo "FAIL: android/parity/chat-template.json not found (merge ao/android/parity)"; exit 1; }
fi
python3 -I - "$OUT/chat-template.json" "$OUT/briefs.json" <<'EOF'
import json, sys
src, dst = sys.argv[1], sys.argv[2]
conv = json.load(open(src, encoding="utf-8"))["conversations"]
briefs = [{"name": c["name"], "messages": c["messages"]} for c in conv if c["name"].startswith("brief-")]
if len(briefs) != 20:
    sys.exit(f"expected 20 briefs in the fixture, found {len(briefs)}")
json.dump({"briefs": briefs}, open(dst, "w", encoding="utf-8"), ensure_ascii=False)
print(f"briefs: {len(briefs)} ({', '.join(b['name'] for b in briefs[:3])}, ...)")
EOF

n=$("$ADB" devices 2>/dev/null | awk 'NR > 1 && $2 == "device"' | wc -l | tr -d ' ')
if [ "$n" != 1 ]; then
  echo "PENDING: expected exactly one adb device, found $n (connect the phone over USB and allow debugging)"
  exit 2
fi
abi=$("$ADB" shell getprop ro.product.cpu.abi | tr -d '\r')
[ "$abi" = arm64-v8a ] || { echo "FAIL: device ABI is $abi"; exit 1; }
{
  echo "soc=$("$ADB" shell getprop ro.soc.model | tr -d '\r')"
  echo "model=$("$ADB" shell getprop ro.product.model | tr -d '\r')"
  echo "sdk=$("$ADB" shell getprop ro.build.version.sdk | tr -d '\r')"
  echo "asimddp_lines=$("$ADB" shell grep -c asimddp /proc/cpuinfo | tr -d '\r')"
  echo "features_lines=$("$ADB" shell grep -c Features /proc/cpuinfo | tr -d '\r')"
  echo "page_size=$("$ADB" shell getconf PAGE_SIZE | tr -d '\r')"
} | tee "$OUT/device.txt"

"$ADB" install -r "$APK" >/dev/null
"$ADB" shell am force-stop "$PKG"

# Model: push once (229 MB), then copy into files/models with the app's uid.
if [ "$("$ADB" shell "stat -c %s /data/local/tmp/$MODEL_FILE 2>/dev/null" | tr -d '\r')" != "$(stat -f %z "$MODEL")" ]; then
  "$ADB" push "$MODEL" "/data/local/tmp/$MODEL_FILE"
fi
"$ADB" shell run-as "$PKG" sh -c "'mkdir -p files/models files/bench && cp /data/local/tmp/$MODEL_FILE files/models/$MODEL_FILE && rm -f files/bench/result.json'"
dev_sha=$("$ADB" shell run-as "$PKG" sha256sum "files/models/$MODEL_FILE" | tr -d '\r' | cut -d ' ' -f 1)
[ "$dev_sha" = "$MODEL_SHA" ] || { echo "FAIL: model on device has SHA-256 $dev_sha"; exit 1; }
"$ADB" push "$OUT/briefs.json" /data/local/tmp/luna-briefs.json >/dev/null
"$ADB" shell run-as "$PKG" cp /data/local/tmp/luna-briefs.json files/bench/briefs.json

"$ADB" logcat -c
echo "running the benchmark on the phone (keep it unplugged from chargers that throttle; screen stays on)..."
"$ADB" shell am start -W -n "$PKG/$ACTIVITY" --ei maxTokens 150 >/dev/null
waited=0
result=""
while [ $waited -lt "$TIMEOUT_S" ]; do
  line=$("$ADB" logcat -d -s LunaBench:I LunaBench:E | grep -E 'LUNA_BENCH_(DONE|FAILED)' | tail -n 1 || true)
  if [ -n "$line" ]; then result=$line; break; fi
  sleep 5
  waited=$((waited + 5))
done
"$ADB" logcat -d -s LunaBench:V luna_llm:V llama.cpp:V AndroidRuntime:E DEBUG:V > "$OUT/logcat.txt" || true
case "$result" in
  *LUNA_BENCH_DONE*) ;;
  *LUNA_BENCH_FAILED*) echo "FAIL: $result (see $OUT/logcat.txt)"; exit 1 ;;
  *) echo "FAIL: no result after ${TIMEOUT_S}s (crash? see $OUT/logcat.txt)"; exit 1 ;;
esac
"$ADB" shell run-as "$PKG" cat files/bench/result.json > "$OUT/result.json"

python3 -I - "$OUT/result.json" <<'EOF'
import json, sys
r = json.load(open(sys.argv[1], encoding="utf-8"))
s = r["summary"]
print(f"system: {r['systemInfo'].strip()}")
print(f"threads {r['threads']}, n_ctx {r['nCtx']}, load {r['loadMs']} ms, "
      f"rss before/after load {r['rssBeforeLoadKb'] // 1024}/{r['rssAfterLoadKb'] // 1024} MB, peak {s['peakRssMb']:.0f} MB")
print(f"{'brief':<12} {'prefix':<8} {'ttft ms':>8} {'tok/s':>7} {'tokens':>6}")
for b in r["briefResults"]:
    print(f"{b['name']:<12} {'hit' if b['prefixHit'] else 'eval':<8} {b['ttftMs']:>8.0f} {b['tokensPerSecond']:>7.1f} {b['generatedTokens']:>6}")
print(f"median TTFT warm {s['medianTtftWarmMs']:.0f} ms, cold {s['medianTtftColdMs']:.0f} ms; median {s['medianTokensPerSecond']:.1f} tok/s")
c = r["cancel"] or {}
print(f"cancel: {c.get('tokensAfterCancel')} token(s) after the flag, stopped in {c.get('stopMs', 0):.0f} ms")
for p in r["prefixEquality"]:
    print(f"prefix {p['name']} ({p['cachedPath']}): {'equal' if p['equal'] else 'DIFFERS at char ' + str(p['firstDifference'])}")
print(f"low RAM: template={r['lowRam']['template']} ({r['lowRam']['reason']})")
# Spec 2.4 targets are estimates: reported, not gated.
t = [("cold load < 3 s", r["loadMs"] < 3000), ("warm TTFT < 1 s", s["medianTtftWarmMs"] < 1000),
     (">= 20 tok/s", s["medianTokensPerSecond"] >= 20),
     ("narrator peak RSS < 350 MB", (r["peakRssKb"] - r["rssBeforeLoadKb"]) / 1024 < 350)]
print(f"narrator peak RSS (process peak - RSS before load): {(r['peakRssKb'] - r['rssBeforeLoadKb']) / 1024:.0f} MB")
print("targets: " + ", ".join(f"{n}: {'yes' if ok else 'no'}" for n, ok in t))
checks = [("20 briefs streamed", s["briefs"] == 20 and s["streamOk"]), ("cancel within one token", s["cancelOk"]),
          ("temp-0 prefix equality", s["prefixEqualOk"]), ("fake low RAM gives template", s["lowRamGivesTemplate"])]
for n, ok in checks:
    print(f"{'PASS' if ok else 'FAIL'}: {n}")
sys.exit(0 if all(ok for _, ok in checks) else 1)
EOF
