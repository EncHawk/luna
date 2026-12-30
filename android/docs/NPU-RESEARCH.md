# NPU, GPU and CPU acceleration for luna on Android: research

Dec 11, 2026 · research note for the native Android port (see `android/SPEC-ANDROID.md`, commit `21018fc`). Nothing here has been built or run on a phone. Figures marked **(measured, source)** come from a cited source. Figures marked **(estimate)** are my own arithmetic and must be confirmed by the benchmark plan in section 4. Sources are listed in section 7 as `[S#]`. All web sources were read on 2026-12-11.

The user asked: *"explore running on Android NPUs for the models to make them fast. Especially Stockfish."*

## 0. Executive summary

1. **Stockfish should not run on an NPU, DSP or GPU.** Its NNUE eval takes about a microsecond on a CPU core and is incremental: each node updates its parent's accumulator. Any phone accelerator call costs 250–650 µs per round trip (measured, [S11]), which is several hundred evals' worth of time.
2. The only way to amortise that cost is to batch hundreds of leaf evals. That breaks alpha-beta's sequential cutoffs. Even the best case, about 256 Lazy-SMP threads each waiting on the NPU, only reaches about one phone big core's speed (section 1.5). No prior art shows otherwise: Stockfish's own FAQ says "CPU only" [S17].
3. **The Stockfish wins are on the CPU:** build `ARCH=arm64-universal` (armv8 plus armv8-dotprod with runtime dispatch, already in the checkout), pick threads per big core, watch thermal headroom, and search less (MultiPV and depth). There is no i8mm or SVE path in Stockfish to unlock.
4. **Expected Stockfish speed** (estimate): about 0.6–1.3 Mnps per big core on 2023–2025 flagships, 0.3–0.5 Mnps on mid-range cores, about 0.1 Mnps on little cores. A5/A20 measure the real numbers on the user's phone.
5. **For the LLM narrator, accelerators help prefill, not decode.** On Snapdragon 8 Elite, Liquid reports LFM2.5-1.2B prefill at 335 tok/s on CPU against 4,391 tok/s on the NPU, but decode at 70 against 82 tok/s [S9].
6. For our ~350M model, CPU llama.cpp should already reach about 1,000 tok/s prefill and 120–200 tok/s decode on a flagship (estimate). That meets the spec's targets, so an NPU is an optimisation, not a requirement.
7. **Runtime support for LFM2 on NPUs is thin today.** LiteRT-LM does not list LFM2 [S4]. ExecuTorch ships LFM2 recipes only for XNNPACK and MLX [S7]. Liquid's LEAP SDK is **deprecated** in favour of plain llama.cpp [S10]. NexaSDK runs LFM2.5 on Hexagon, but commercial NPU use needs a paid licence [S24].
8. **Best open path: llama.cpp's own backends.** b8855 (our pinned copy) already contains `ggml-opencl` (Adreno GPU) and `ggml-hexagon` (HTP NPU), both MIT. Hexagon only offloads Q4_0/Q8_0/MXFP4 weights (not our Q4_K_M) and lacks `CONCAT`, which LFM2 uses. Building it needs Qualcomm's proprietary Hexagon SDK.
9. **Licensing:** do not bundle Qualcomm's QNN libraries (about 100 MB per SoC [S14], proprietary, and a GPLv3 problem). Only `dlopen` the phone's own system libraries (`libcdsprpc.so`, `libOpenCL.so`), with CPU fallback everywhere.
10. **Proposed path:** A19 device probe and bench harness → A20 Stockfish CPU tuning → A21 Adreno OpenCL spike → A22 Hexagon spike (only with approval: SDK, disk, Q4_0) → A23 runtime backend selector. Maia (deferred) is a natural GPU/NPU fit, but needs only one eval per move, so CPU is fine there too.

## 0.1 Measured on 2026-12-30

Everything below this section is the original research; these are measurements that settle its open points. Mac: M4, 16 GB, on battery with other apps open.

**Stockfish on the Apple Neural Engine: slower than one CPU core.** The dense layers of the net (1024 → 32 → 32 → 1, float16, random weights, as 1×1 convolutions) ran through Core ML with `cpuAndNeuralEngine`. The accumulator, which is 98% of the net, was left out, so this flatters the accelerator.

| Positions per call | Placed on | Median per call | Per position |
| --- | --- | --- | --- |
| 1 | CPU (Core ML does not use the Neural Engine for it) | 14.6 µs | 14.6 µs |
| 64 | Neural Engine | 119 µs | 1.86 µs |
| 1,024 | Neural Engine | 679 µs | 0.66 µs |
| 4,096 | Neural Engine | 2,519 µs | 0.62 µs |

Stockfish needs about 0.5–0.6 µs for a whole node on one core (search, move generation, accumulator and these layers), and it cannot supply batches (section 1.5). D13 stands.

**What did speed Stockfish up.** Time to depth 18, MultiPV 3, Hash 64, one thread, six positions, median of three rounds:

| Desktop build | Time | Speed |
| --- | --- | --- |
| Homebrew Stockfish 19 | 9.80 s | 0.50 Mnps |
| `feb944e2`, profile-guided (`scripts/build-stockfish.sh`) | 3.04 s | 1.63 Mnps |

The phone build now uses a profile too (`engine/stockfish-armv8-dotprod.profdata`): 1.80 → 1.85 Mnps (+3%, median of four alternating runs, same node count), measured with static builds in arm64 Linux on the M4, not on a phone.

**The test phone has no usable NPU.** Geekbench lists the OnePlus CPH2467 with Qualcomm's `holi` board, the Snapdragon 480/695 family; Qualcomm's brief gives the 695 a Hexagon 686 and it has an Adreno 619. llama.cpp's Hexagon backend starts at v73, and its OpenCL backend calls A6xx phone GPUs "likely not supported". A21 and A22 therefore need another phone. Confirm with `adb shell getprop ro.soc.model`.

**Luna: Gemma 4's drafter (speculative decoding), not yet shipped.** llama.cpp `333ab2e` with Google's E4B MTP drafter (172 MB), M4 GPU, held-out insight prompts, greedy. About 57% of the guesses were accepted, although the drafter was made for the base model and not for Luna's fine-tune. Mean of three alternating rounds:

| Setup | Decode | Range |
| --- | --- | --- |
| No drafter | 16.2 tok/s | 13.9–18.0 |
| Drafter, 2 tokens | 18.9 tok/s | 18.8–19.0 |
| Drafter, 2 tokens, `--swa-full` | 22.0 tok/s | 17.9–25.3 |
| Drafter, 3 tokens, `--swa-full` | 21.1 tok/s | 17.5–25.9 |

The spread is too wide to call this final: repeat on mains power. The pinned b8855 has no `draft-mtp`, so shipping it means a newer llama.cpp. On the phone's CPU it is unmeasured.

## 1. Stockfish on an NPU

### 1.1 How NNUE evaluation works in this checkout

Read from `/Users/dilip/Documents/SF-engine/stockfish` at `feb944e2` (2026-12-08, `stockfish-dev-20261208-feb944e2`), read-only. Paths are relative to `src/`. Only facts and identifiers are reported here; no code is copied.

**Architecture (SFNNv20 and later, net `nn-6abd563d6cfa.nnue`, 138,360,528 bytes):**

| Part | What the source says | Where |
| --- | --- | --- |
| Input feature sets | Three sets, summed into one accumulator: **K32H3** piece-square features (32 king buckets with horizontal mirroring × 11 piece types × 64 squares × 3 "blocks", where the block is chosen by opponent-queen/rook presence) = 67,584 inputs, up to 32 active; **FullThreats** (piece-attacks-piece features, introduced as SFNNv10 on 2025-11-11, commit `8e5392d7`) = 59,808 inputs, up to 256 active; **PP_3Wide** pawn-pair features = 4,560 inputs | `nnue/features/k32h3.h:73-108`, `k32h3.cpp:119`, `full_threats.h:43,57`, `pp_3wide.h:37` |
| First layer (feature transformer) | 131,952 inputs → **L1 = 1024** int16 accumulator per perspective. Weights are **int8** (`WeightType`, `ThreatWeightType`), biases int16 | `nnue/nnue_architecture.h:45`, `nnue/nnue_common.h:59-61` |
| Transform | Each perspective's 1024 values are split in two halves, clipped, and multiplied pairwise into 512 **uint8** outputs, giving 1024 bytes for both perspectives. Non-zero positions are tracked for the next layer | `nnue/nnue_feature_transformer.h:263+`, `nnue/nnz_helper.h` |
| Layer stacks | **192** raw buckets chosen by piece count, queens, pawn layout and "officers" (SFNNv20, commit `26647279`); impossible buckets are pruned at training and stored once with fallbacks. From the file size, about 90 stacks are stored (estimate) | `nnue/nnue_architecture.h:49`, `nnue/network.cpp:140-157, 360-395` |
| Per-stack MLP | `fc_0`: 1024 → 32, a **sparse-input** affine (skips zero inputs); square-clipped-ReLU and clipped-ReLU concatenated; `fc_1`: 64 → 32; `fc_2`: 128 → 1; plus a skip term from `fc_0`. Roughly 35,000 int8 MACs if `fc_0` were dense | `nnue/nnue_architecture.h:52-150` |
| Output | Scaled to centipawn-like units, then scaled by material and the 50-move counter | `nnue/nnue_architecture.h` (end of `propagate`), `evaluate.cpp:39` |

**Size check (estimate from the dimensions):** 67,584 × 1024 B (PSQ) + 64,368 × 1024 B (threats + pawn pairs) ≈ 135.1 MB of first-layer weights, plus about 3.2 MB of layer stacks, which matches the 138.4 MB file. **98% of the net is the sparse first layer**, which is a lookup table, not a dense matrix.

**Incremental accumulator (the key point).** Each search node keeps an `AccumulatorStack`. Moving a piece changes only a few features: about 2–4 PSQ features per perspective, and a handful to a few dozen threat features (the moved piece's attacks, attacks on it, and discovered sliding lines). So a child's accumulator is the parent's plus or minus a few 1024-wide int8 rows (`forward_update_incremental`, `backward_update_incremental` in `nnue/nnue_accumulator.h:132-149`). King moves that change bucket use a per-thread refresh cache ("Finny tables", `nnue_accumulator.h:49-54`). Per node, that means reading roughly 10–70 KB of weights from a 138 MB table (estimate), plus about 35K MACs in the small MLP.

**SIMD on ARM.** The Makefile builds `ARCH=armv8` (NEON) and `ARCH=armv8-dotprod`, which adds `-march=armv8.2-a+dotprod -DUSE_NEON_DOTPROD` (`Makefile:380-386, 861-862`). Dotprod (`vdotq_s32`) is used in the dense and sparse affine layers (`nnue/simd.h:399-405`, `nnue/layers/affine_transform.h`, `nnue/layers/affine_transform_sparse_input.h`). Accumulator updates are int16 adds and gain nothing from dotprod. **There is no i8mm, SVE or SME code anywhere in `src/`** (checked with grep). Upstream has been actively tuning NEON in 2026, mostly 0.5–1.5% gains each, measured on Apple M1/M3 (commits `f614ff90`, `0e78190b`, `24a55189`, `2cbf39f8`, `2d239de4`).

**Android specifics in the source.** NUMA binding and thread affinity are compiled out on Android (`numa.h:45, 403, 448`), as are huge pages and the shared-memory net (`memory.cpp:28-37`). Stockfish threads go wherever the kernel's scheduler puts them.

**Speed anchor (measured, from commit messages in the checkout):** single-thread `bench` on Apple M1 is about 1.31 Mnps (`24a55189`, 2026-05), and on Apple M3 Pro about 1.57–1.61 Mnps (`f614ff90`, `2d239de4`, 2026-03/07). So one node, including move generation, search and eval, costs about **0.6–0.8 µs** on a top ARM core.

### 1.2 The per-eval budget

| Quantity | Value | Basis |
| --- | --- | --- |
| Time per node on a flagship phone big core | ~0.8–1.7 µs | (estimate) the M1/M3 anchor scaled by phone single-core speed (section 1.7) |
| Share of that spent in NNUE (accumulator + transform + MLP) | roughly half | (estimate) typical for NNUE engines; A20 can profile it with `simpleperf` |
| Evals per second per big core | ~0.5–1.2 million | follows from the two rows above |
| Data touched per eval | ~10–70 KB of weight rows, 1–2 KB accumulator, ~35 KB MLP weights | from 1.1 (estimate) |
| Dependency | Each eval needs its parent's accumulator, and the eval result decides whether siblings are searched at all | alpha-beta |

### 1.3 Accelerators on Android phones

| Accelerator / API | How an app reaches it | Fit for NNUE |
| --- | --- | --- |
| **Qualcomm Hexagon NPU (HTP)** | Through QNN / QAIRT (proprietary SDK, versioned stub and skel libraries [S13]), the LiteRT Qualcomm accelerator (`CompiledModel`, AOT or on-device compile; SM8450 to SM8850 [S3]), or custom HVX/HMX code over FastRPC/dspqueue (llama.cpp's `ggml-hexagon`). Every path goes over **FastRPC** to a separate DSP with no shared cache; data crosses through DRAM [S12] | Poor: round trip 250–650 µs (section 1.4); graph compilers expect static dense tensors, and NNUE's first layer is a data-dependent sparse gather from 135 MB |
| **MediaTek APU (NeuroPilot)** | LiteRT MediaTek accelerator, AOT or on-device compile [S2] | Same as Hexagon: per-model invocations through a driver; no incremental state |
| **Google Tensor TPU** | LiteRT Google Tensor accelerator, **AOT only** [S2] | Same; AOT-only also means one precompiled model per Tensor generation |
| **Samsung Exynos NPU (ENN / "Exynos AI LiteCore")** | LiteRT Samsung accelerator [S2] | Same |
| **Android NNAPI** | **Deprecated in Android 15** [S1]; LiteRT's `CompiledModel` API has no NNAPI accelerator [S1b] | Do not use |
| **Mobile GPU (Adreno / Mali via OpenCL or Vulkan)** | `dlopen` of the vendor `libOpenCL.so` or Vulkan compute | Poor: kernel launch plus sync costs tens to hundreds of µs (estimate; Qualcomm says a DSP round trip is slower than a GPU round trip [S12]); only pays off with large batches |

### 1.4 Dispatch latency against the budget

- **Measured FastRPC cost:** a fused FastRPC call that carries buffers but does no work takes **about 0.25 ms** at the DSP's top clock with polling, 0.35 ms at the low-voltage corner, and **0.65 ms with driver defaults**. Six separate calls cost 2.3 ms more per frame than one fused call, "almost all of it round-trip overhead" [S11] (HexVIO, arXiv 2610.03283, Oct 2026).
- llama.cpp's Hexagon backend uses the lower-overhead `dspqueue` shared-memory queue plus `fastrpc_mmap`'d buffers (`ggml/src/ggml-hexagon/ggml-hexagon.cpp:30, 177, 1813-1870` in b8855), and enables FastRPC QoS mode. That shortens each hop but does not change the order of magnitude. No published per-op number was found (to measure in A22).
- **Ratio:** one 250 µs round trip is worth about **150–500 CPU evals** (estimate: 250–650 µs ÷ ~0.8–1.7 µs). An NPU call per eval would make Stockfish **hundreds of times slower**, even if the NPU's compute took zero time.

### 1.5 Batching, and why it breaks alpha-beta

The only way to hide a 250 µs dispatch is to send hundreds of positions per call. The options:

1. **Batch the children of a node.** Alpha-beta searches the first (best-ordered) move and usually cuts off immediately at cut nodes. Evaluating all children up front wastes most of the work, and leaf evals are already preceded by quiescence search, which is itself sequential.
2. **Many threads, one eval each (Lazy-SMP batching)**, as suggested on TalkChess: "each thread evaluates exactly one position and you then effectively have a batch size of 256" [S19]. Arithmetic: 256 threads each blocked for one ~300 µs round trip per node gives 256 / 300 µs ≈ **0.85 Mnps in total**. That is about what **one** flagship big core does alone (section 1.7), while Lazy-SMP with 256 threads scales poorly in strength. Phones also cannot run 256 search threads usefully.
3. **Lose incrementality.** An accelerator would have to rebuild the accumulator from all active features (up to 32 PSQ + 256 threat features ≈ 290 rows of 1 KB per perspective) instead of patching a few rows. That costs 5–30 times more memory traffic per eval (estimate), and the NPU's small on-chip memory cannot hold a 135 MB table.
4. **Change the search (MCTS/PUCT with virtual loss).** That is what lc0 does, and it is why lc0 is a GPU engine [S21]. It would no longer be Stockfish. The spec also requires Stockfish to be built **unmodified** (`SPEC-ANDROID.md` §0, §2.2), so any of options 1–3 would mean forking the engine.

**Prior art.** Stockfish's FAQ: "No, Stockfish is a chess engine that uses the CPU only for chess evaluation" [S17]. Lichess fishnet: "Stockfish is a classical alpha-beta engine. The neural network evaluation of Stockfish NNUE works efficiently on CPUs" [S18]. A Hacker News comment suggested running a full engine instance per GPU thread [S20], which is concurrent rather than batched evaluation. No working implementation was found. NNUE was designed for CPUs, and its Wikipedia summary contrasts it with GPU-based engines [S22b]. **I found no published NNUE-on-GPU/NPU engine that beats a CPU, and no "batch NNUE" work in Stockfish's repository** (searches of the web, developer indexes and the checkout's history, 2026-12-11).

### 1.6 Verdict

**No NPU, DSP or GPU work for Stockfish.** No part of the eval runs usefully off the CPU: the sparse first layer is a cache-bound gather with a per-node dependency, and the dense MLP (~35K MACs) finishes in well under a microsecond on NEON, far below one accelerator round trip. The engine stays an unmodified CPU build, and the effort goes into the CPU wins below. This only changes if a future SoC offers accelerator dispatch under ~1 µs from user space (no announced phone does) or Stockfish adopts a batched search (no sign of that).

### 1.7 Realistic CPU wins

| # | Change | Expected effect | Cost / note |
| --- | --- | --- | --- |
| C1 | **`ARCH=arm64-universal COMP=ndk`** instead of `armv8-dotprod` alone. In this checkout it builds the `armv8` and `armv8-dotprod` slices into one binary, and `universal/entry_arm64.cpp:57` picks one at start-up from `getauxval(AT_HWCAP) & HWCAP_ASIMDDP`. The plain `build` goal is non-PGO (`Makefile` §6, `build: UOBJ_TGT := universal-object-nopgo`) | Same speed as `armv8-dotprod` on dotprod phones, and still runs on pre-2018 cores. It **replaces D4's second binary** | Builds twice the objects (about 1 more minute, about 2 MB larger). A5 must verify it links with NDK 27.3 and `-DNNUE_EMBEDDING_OFF`. **A5 result: not usable.** Universal builds ignore `-DNNUE_EMBEDDING_OFF` and always embed the 138 MB net (with NDK clang 18 through a ~550 MB hexdump). The build stays `armv8-dotprod`; see SPEC-ANDROID.md 2.2 item 4 |
| C2 | Keep dotprod (already in the spec) | Gain over plain NEON is probably 5–15% (estimate): dotprod helps only the affine layers, not accumulator updates | A20 measures `bench` for both slices |
| C3 | **No i8mm / SVE / SME build.** Stockfish has no such code paths, and `smmla` (i8mm) needs matrix-matrix shapes that a batch-1 eval does not have. Phone SVE2 is 128-bit, the same width as NEON | None | Avoid spending time here |
| C4 | **Threads = big cores, not all cores.** Stockfish does no affinity on Android (§1.1), and Lazy-SMP threads on little cores (A55/A510/A520, ~5–10× slower) drag the shared search and add heat. Use `Threads` = number of prime + big cores, capped at 2 for interactive and 1 for evidence (spec §2.2 item 7). Use 4 only for a user-started "deep analysis" on ≥ 8-core flagships with thermal headroom | Avoids slow-core stragglers; the 2nd thread gives roughly +60–90% nps (estimate) | Spec already caps at 2. Read core clusters from `cpu_capacity` / `cpuinfo_max_freq` |
| C5 | **Optional affinity (only if A20 shows misplacement).** Without modifying Stockfish: from our JNI code, after starting the process, call `sched_setaffinity` for each thread id in `/proc/<pid>/task` (same UID, so allowed), restricted to big cores. Re-apply after `setoption name Threads`, since new threads inherit the creating thread's mask. Android's cpuset for the app's state still bounds it | Prevents EAS from parking a search thread on a little core during bursts | Our own C code (MIT/GPL-compatible). Verify on device that the app process may do this |
| C6 | **Thermal-aware threads.** Besides the spec's `addThermalStatusListener` (§5.4), poll `PowerManager.getThermalHeadroom(10)` (API 30+) during long analyses and drop to `Threads 1` before throttling starts, not after | Higher sustained nps; sustained multi-core loads on phones throttle within minutes (estimate) | Small Kotlin change in the engine pool |
| C7 | **Search less.** Depth-limited analysis (spec: depth 18), `MultiPV` only where the UI shows several lines (MultiPV 3 costs roughly 1.5–2.5× MultiPV 1 to the same depth, estimate), and reuse the analysis cache | Often the largest real-world win: a 2× cut in nodes is worth more than any SIMD tweak | Product decision per screen |
| C8 | **Hash.** 32 MB is fine for depth-18 analysis (spec). Use 64 MB on devices with ≥ 8 GB RAM for review jobs; send `ucinewgame` between unrelated games. No large pages on Android (`memory.cpp`) | Small gains on long searches | Keep RAM budget (spec §2.3) |
| C9 | **Keep the engine warm.** Loading the 138 MB net is a one-off cost per process start; keep one process alive while the app is foreground (already pool size 1) | Removes start-up latency | Already in the spec |
| C10 | *(Not recommended now)* **On-device PGO:** build an instrumented binary, run `bench` on the phone over adb, pull the `.profraw`, rebuild. The spec forbids `profile-build` on the host | Perhaps +3–8% (estimate) | Extra heavy build plus device run; decision D19 |

**Estimated `bench` speed (single thread, current net).** Method: the M1 anchor of 1.31 Mnps (§1.1), scaled by each core's approximate single-core performance against an M1 P-core (my rough recollection of public Geekbench 6 single-core medians; check them on [S23], as no individual scores were read in this session), times 0.7–0.9 because phones have smaller caches and slower memory than an M1 for a 138 MB table. All of these are **estimates** until A20 runs on the user's phone.

| SoC class (2023–2025) | Big core | Est. Mnps, 1 thread | Est. Mnps, 2 threads |
| --- | --- | --- | --- |
| Snapdragon 8 Elite / 8 Elite Gen 5 (Oryon) | Oryon prime / perf | 0.9–1.3 | 1.6–2.3 |
| Snapdragon 8 Gen 3, Dimensity 9300 | Cortex-X4 | 0.7–1.0 | 1.2–1.8 |
| Snapdragon 8 Gen 2, Tensor G3/G4 | Cortex-X3 / X4 at lower clocks | 0.5–0.9 | 0.9–1.6 |
| Mid-range (Snapdragon 7 Gen 1–3, Dimensity 7xxx, Exynos 13xx) | Cortex-A78 / A710 / A715 | 0.3–0.5 | 0.5–0.9 |
| Any little core | Cortex-A55 / A510 / A520 | 0.07–0.15 | n/a |

At about 0.8 Mnps, a depth-18 middlegame search (typically a few hundred thousand to a few million nodes, estimate) takes about 0.5–3 s on one flagship big core. That fits the spec's interactive design.

## 2. LLM narrator (LFM2.5-350M) on NPU or GPU

### 2.1 Workload shape

- Model: `LFM2.5-350M-Q4_K_M.gguf`, 229 MB; 16 blocks, mostly gated short-convolution with a few attention blocks; 82 Q4_K + 11 Q6_K tensors (spec §1).
- Per explanation: a cached prefix (system prompt and worked examples, restored with `llama_state_seq_set_data`, spec §2.4), plus an uncached brief of a few hundred tokens (estimate), plus 40–150 output tokens.
- **Prefill** is compute-bound and batched: NPUs and GPUs help a lot. **Decode** is one token at a time and bound by memory bandwidth (229 MB read per token): accelerators help little, as LFM2.5-1.2B shows below.
- Second-order win: running the LLM **off the CPU** leaves the big cores to Stockfish. The spec currently drops background analysis to 1 thread while narrating (§2.4).

### 2.2 Runtime survey and LFM2 support (Dec 2026)

| Runtime | Accelerator | LFM2 / LFM2.5 support today | Licence / distribution | Verdict |
| --- | --- | --- | --- | --- |
| **llama.cpp CPU** (b8855, local) | NEON dotprod/i8mm repack (spec §1) | **Yes** (`lfm2` arch) | MIT, built from source | **Default** (A8) |
| **llama.cpp `ggml-opencl`** (in b8855) | Adreno GPU; supported on Adreno 750 / 830 / X85, "A6x GPUs in phones are likely not supported" [S6] | Not listed or tested by upstream for LFM2. `supports_op` in b8855 accepts `SSM_CONV`, `CONCAT` and matmul for Q4_0, Q4_K and Q6_K, so the graph should fit; **optimised for pure Q4_0** [S6] | MIT. Loads the phone's `libOpenCL.so` at runtime; the build needs OpenCL headers and an ICD loader (Khronos, Apache-2.0) | **Spike A21** |
| **llama.cpp `ggml-hexagon`** (in b8855, "experimental") | Hexagon HTP v73/v75/v79/v81 [S5] (v73 = 8 Gen 2, v75 = 8 Gen 3, v79 = 8 Elite per [S14]; v81 = 8 Elite Gen 5 is my inference) | **Partial.** Only Q4_0, Q8_0 and MXFP4 weights are repacked for the NPU (`developer.md`), so our Q4_K_M stays on the CPU; a **Q4_0 GGUF is required**. `SSM_CONV` is supported, but `CONCAT` (used in `src/models/lfm2.cpp`) is not, so each conv block splits back to the CPU (graph split overhead, estimate) | MIT source, but the build **requires Qualcomm's Hexagon SDK** (proprietary) inside an x86-64 Docker image [S5]. At runtime it `dlopen`s the phone's `libcdsprpc.so` (`htp-drv.cpp:314`); no QNN libraries are shipped | **Spike A22 only with approval** |
| **ExecuTorch** | XNNPACK (CPU), QNN, MediaTek, MLX backends | LFM2/LFM2.5 recipes exist for **XNNPACK and MLX only** [S7]. Liquid needed "2-3 weeks of graph reworking" just to export LFM2 [S8] | BSD; the QNN backend needs the QAIRT SDK and ships QNN libraries | No (no NPU recipe; duplicates llama.cpp on CPU) |
| **LiteRT-LM** (Google AI Edge; MediaPipe LLM Inference is maintenance-only and points here [S25]) | CPU, GPU, NPU (Android) [S4] | **Not listed** (Gemma, Llama, Phi-4, Qwen only, page updated 2026-10-06 [S4]). NPU needs **per-SoC AOT model files**, e.g. about 690 MB per SoC for Gemma 3 1B [S14] | Apache-2.0; the NPU path ships the vendor dispatch library and, for Qualcomm, QNN libraries | No for LFM2 (conversion of a hybrid conv model would be custom work) |
| **Qualcomm AI Hub / Genie / GenieX** | HTP, Adreno, CPU [S26] | No LFM2 model found (2026-12-11) | Proprietary runtime libraries | No |
| **NexaSDK (NexaML)** | Hexagon NPU; Liquid launch partner [S9] | **Yes:** LFM2.5-1.2B on 8 Elite NPU at 4,391 tok/s prefill and 82 decode [S9] | "Commercial NPU use requires contacting Nexa AI for licensing… Personal NPU use can receive a free one-device key" [S24] (secondary source; primary terms not read) | No: licence key and terms are incompatible with a GPLv3, no-network app |
| **Liquid LEAP SDK** | Wraps llama.cpp | Yes, but "**The LEAP SDK is deprecated** … Build on llama.cpp directly instead" (v0.10.7) [S10]; its downloader needs `INTERNET` [S10] | Kotlin Multiplatform binaries | No (Liquid itself points to llama.cpp, which we already use) |

### 2.3 Expected prefill and decode speeds

Primary measurements:

| Source | Device | Model | Backend | Prefill tok/s | Decode tok/s |
| --- | --- | --- | --- | --- | --- |
| Liquid [S9] | Galaxy S25 Ultra (8 Elite) | LFM2.5-1.2B Q4_0 | llama.cpp CPU | 335 | 70 |
| Liquid [S9] | ROG Phone 9 Pro (8 Elite) | LFM2.5-1.2B | NexaML NPU | 4,391 | 82 |
| llama.cpp README [S5] (build 6733, Oct 2025) | Hexagon v79 (8 Elite) | Llama-3.2-1B Q4_0 | ggml-hexagon | 169 (pp128) | 51.5 (tg64) |
| LiteRT-LM [S4] | Galaxy S26 Ultra | Gemma4-E2B | CPU / GPU | 557 / 3,808 | 47 / 52 |
| LiteRT-LM [S4] | Galaxy S24 Ultra | Qwen2.5-0.5B | CPU | 251 | 30 |

Two lessons. (1) Accelerators multiply **prefill** by 7–13×, while decode moves by 0–20%. (2) The open-source Hexagon backend's published prefill (169 tok/s for a 1.2B model, HVX-era build 6733) was **slower than the CPU** on the same SoC class. b8855 now carries HMX matmul kernels (`ggml/src/ggml-hexagon/htp/hmx-matmul-ops.c`), which may change this, but that has not been measured.

Estimates for **LFM2.5-350M** (3.4× fewer parameters than 1.2B; Q4_K_M at 229 MB):

| Phone class | CPU prefill | CPU decode | GPU (OpenCL, Adreno 7xx/8xx) | NPU (HTP, Q4_0) |
| --- | --- | --- | --- | --- |
| Flagship 2024–2025 | ~800–1,200 tok/s | ~120–200 tok/s | prefill 2–5× CPU, decode ≈ CPU (estimate) | prefill up to ~10× CPU with a mature runtime; ggml-hexagon unknown (A22) |
| Mid-range (A78/A715) | ~200–400 tok/s | ~40–70 tok/s | depends on Adreno generation; A6xx likely unsupported [S6] | HTP v73+ is mostly on 8-series parts |

**What this means for our targets** (spec §2.4: TTFT < 1 s warm, ≥ 20 tok/s, 150 tokens in < 8 s): a 400-token uncached brief takes about 0.4 s prefill plus about 1 s decode on a flagship CPU, and about 1–2 s plus 2–4 s on mid-range (estimates). **The CPU path already meets the targets**, so accelerators would improve TTFT on mid-range phones and free CPU for Stockfish, but they are not needed to ship.

### 2.4 Licensing and distribution constraints

- **GPLv3 and proprietary libraries.** GPLv3 exempts "System Libraries" that are part of the OS environment [S27 §1]. The phone's own `/vendor/lib64/libcdsprpc.so` and `libOpenCL.so`, which we `dlopen` and do not ship, fit that exemption. **QNN libraries we would bundle in the APK** (`libQnnHtp.so`, `libQnnSystem.so`, stubs and skels; about 100 MB for one SoC generation, of which 84–86 MB is `libQnnHtpPrepare.so` [S14]) do not: they would be proprietary code loaded into our GPLv3 process, so we could not give "Corresponding Source". The only workaround is a GPLv3 §7 additional permission from the app's copyright holders for linking those libraries [S27 §7]. That is possible for our own code (llama.cpp is MIT; Stockfish runs as a separate process and is not linked), but it complicates distribution and rules out F-Droid. The QAIRT licence's own redistribution terms were **not** read in this session and would need checking.
- **Hexagon skel built with the Hexagon SDK.** `ggml-hexagon`'s NPU-side library is compiled from MIT sources with Qualcomm's Hexagon toolchain, and its stubs and skels are generated from an IDL by SDK tools [S13]. Whether SDK runtime pieces end up inside the skel, and under what terms, must be checked before shipping (open question, D17). A pure open-toolchain HVX build is possible in principle (`lightforge-hvx` [S16]), but not for llama.cpp today.
- **Device access.** An app needs `<uses-native-library android:name="libcdsprpc.so" android:required="false"/>`, the phone must list that library in `/vendor/etc/public.libraries.txt`, and the cDSP must offer an **unsigned protection domain**. A Qualcomm forum report says the HTP "is reachable from unsigned PD on some firmware" and fails on others [S15, S16]. So the NPU is never guaranteed, even on Snapdragon.
- **Play Store size:** base module ≤ 200 MB compressed, each asset pack ≤ 1.5 GB [S22]. Per-SoC NPU model files (LiteRT style) multiply download size and need device targeting. With llama.cpp, one GGUF serves CPU, GPU and NPU, but only if it is **pure Q4_0** for the NPU (decision D18).
- **No `INTERNET` permission.** llama.cpp (all backends), LiteRT and ExecuTorch run offline. LEAP's downloader and any licence-key activation (NexaSDK) would break the rule. Models stay user-imported via SAF (spec D6).

### 2.5 Recommendation

1. **Ship CPU llama.cpp (A8) as the default and only required backend.** It meets the targets and is MIT, offline and already planned.
2. **Next, measure an Adreno GPU backend (A21)** if the user's phone is Snapdragon with Adreno 7xx/8xx. It is MIT, needs no proprietary SDK, uses only a system library, and the b8855 op coverage fits LFM2.
3. **Hexagon NPU (A22) only after approval** and only if A8/A21 show a real gap on the user's phone. It needs the proprietary Hexagon SDK and Docker (multi-GB, x86-64 emulation on this Apple-Silicon Mac, which has 11 GiB free), a Q4_0 model, and luck with OEM firmware.
4. **Do not use** QNN-direct, LiteRT-LM or ExecuTorch NPU for LFM2 (no support, proprietary libraries, per-SoC builds), NexaSDK (licence), or LEAP (deprecated).
5. **Runtime fallback chain** (section 4): HTP (if built, probed and passing) → OpenCL GPU (if probed and passing) → CPU (best variant) → template mode. All backends run in the `:llm` process (spec A8b), so a vendor-driver crash falls back instead of killing the app.

## 3. Maia / lc0 (deferred; spec D8)

- **Model shape.** Maia-1 networks are lc0-format residual CNNs, **64 filters × 6 blocks with SE**, about 3.3 MB as ONNX [S21b]. Lc0 nets in general are SE-ResNets (10×128 up to 24×320) [S21].
- **Why it suits accelerators:** dense 3×3 convolutions on an 8×8×112 input are exactly what NPU and GPU compilers handle well, and lc0's PUCT search batches many leaves.
- **Why the CPU may still be enough:** Maia plays human-like moves from the **policy head at 1 node**. That is one network call per move, roughly 30–60 MFLOP (estimate), about 5–20 ms on a phone big core. Accelerator dispatch latency does not matter at one call per move.
- **Options for a later phase:**
  1. lc0 as a separate executable (like Stockfish), built for Android with a BLAS/Eigen CPU backend. The lc0 project documents running it on Android [S21c]. Upstream GPU backends are CUDA, HIP, SYCL, Metal and onnxruntime variants, not mobile GPUs [S21].
  2. Convert weights with lc0's `leela2onnx` (community Maia ONNX exports exist, card licence GPL-3.0 [S21d]). Then run ONNX Runtime Mobile on CPU (its NNAPI provider is pointless now that NNAPI is deprecated), or convert ONNX → `.tflite` and run LiteRT `CompiledModel` on GPU/NPU (per-SoC AOT for NPUs).
  3. Our own small Kotlin input encoder (board → 112 planes) and policy decoder around option 2, with no lc0 process at all.
- **Recommendation for later:** option 2/3 on CPU first (smallest, GPLv3-compatible weights), with the LiteRT GPU accelerator as an optional speed-up. Decide at D8.

## 4. Device detection and the benchmark plan

### 4.1 Runtime backend selection

`DeviceProfile` (new, Kotlin, collected once per `Build.FINGERPRINT` and app version, stored in preferences):

| Field | How | Notes |
| --- | --- | --- |
| SoC vendor / model | `Build.SOC_MANUFACTURER`, `Build.SOC_MODEL` (API 31+); on API 29–30 use `Build.HARDWARE` / `Build.BOARD` | `getprop ro.soc.model` / `ro.board.platform` are the adb equivalents. Avoid hidden `SystemProperties` |
| CPU features | `getauxval(AT_HWCAP/AT_HWCAP2)` through JNI, or `/proc/cpuinfo` `Features`: `asimddp`, `i8mm`, `sve2`, `bf16` | Already needed for the spec's dotprod gate |
| Core clusters | `/sys/devices/system/cpu/cpu*/cpu_capacity` and `cpufreq/cpuinfo_max_freq` | Prime / big / little counts for `Threads` and llama.cpp `nThreads` |
| RAM / thermal | `ActivityManager.MemoryInfo`, `PowerManager.currentThermalStatus`, `getThermalHeadroom` | As in spec §2.4 / §5.4 |
| GPU | `dlopen("libOpenCL.so")` → `clGetPlatformIDs` / `clGetDeviceInfo` name (e.g. "QUALCOMM Adreno(TM) 830") | Manifest: `<uses-native-library android:name="libOpenCL.so" android:required="false"/>` (to verify on device) |
| NPU | `dlopen("libcdsprpc.so")`, open an unsigned-PD session on the cDSP, read the HTP arch (llama.cpp logs "Hexagon Arch version v79") | Requires the manifest entry above (§2.4). Map SM8550 → v73, SM8650 → v75, SM8750 → v79 [S14] |

**Probe and fallback rules:**

1. Candidate list in order: `HTP` → `OPENCL` → `CPU_I8MM` (if D5 builds all variants) → `CPU_DOTPROD` → `TEMPLATE`.
2. For each candidate, run a **golden probe** in the `:llm` process: load the model, run a fixed 16-token prompt at temperature 0, and require the top-1 token sequence to match the CPU reference (allow small logit differences on GPU/NPU; require ≥ 95% top-1 agreement over the probe set), within a 10 s timeout.
3. Record pass, fail or crash per `(SOC_MODEL, FINGERPRINT, backend, llama.cpp build)`. A crash marks the backend bad until the next OTA or app update. Never retry a crashing backend in the same session.
4. Settings → Diagnostics shows the chosen backend and lets the user force "CPU only".
5. Stockfish needs no backend choice: `arm64-universal` picks its own slice, and the app only chooses `Threads` from the core clusters.

### 4.2 Benchmark plan on the user's phone (adb)

The phone model is unknown. With the phone connected (`adb devices` shows exactly one device), the first step is read-only identification:

```sh
adb shell getprop ro.soc.manufacturer; adb shell getprop ro.soc.model
adb shell getprop ro.board.platform;  adb shell getprop ro.product.model
adb shell getprop ro.build.version.sdk
adb shell 'grep -m1 Features /proc/cpuinfo'
adb shell 'for c in /sys/devices/system/cpu/cpu[0-9]*; do echo $c $(cat $c/cpu_capacity 2>/dev/null) $(cat $c/cpufreq/cpuinfo_max_freq); done'
adb shell 'grep -E "cdsprpc|OpenCL" /vendor/etc/public.libraries.txt'
adb shell 'ls /vendor/lib64 | grep -iE "opencl|cdsprpc|QnnHtp"'
adb shell dumpsys thermalservice | head -40
```

Then, using **only binaries built in approved milestones** (A5, A8, and A21/A22 if approved):

| Step | Command (on device, in `/data/local/tmp`) | Records |
| --- | --- | --- |
| SF-1 slices | `./stockfish bench 16 1 13 default depth` × 3 for the `armv8` and `armv8-dotprod` builds (or the universal binary with each slice forced) | nps median, spread |
| SF-2 cores | `taskset <mask> ./stockfish bench 16 1 13` for the prime, one big and one little core (masks from the capacity list) | nps per core type |
| SF-3 threads | `bench 32 T 16` for T = 1, 2, 4, all | nps scaling |
| SF-4 sustained | 5 minutes of repeated `go depth 22` with T = 2 and T = 4, logging nps per search and `dumpsys thermalservice` every 30 s | throttling curve, time to `MODERATE` |
| LLM-1 CPU | `llama-bench -m LFM2.5-350M-Q4_K_M.gguf -p 128,512 -n 64,150 -t 2,4 -r 3` | pp/tg tok/s |
| LLM-2 GPU | same with `--device GPUOpenCL -ngl 99` (A21 build) | pp/tg, top-1 agreement vs CPU |
| LLM-3 NPU | same with `--device HTP0 -ngl 99` on a Q4_0 file (A22 build, only if approved) | pp/tg, agreement, graph splits |
| SYS-1 combined | SF `go depth 18` with T = 2 while the narrator generates 150 tokens, LLM on CPU vs GPU/NPU | SF nps drop, TTFT, peak RSS (`VmHWM`), battery current (`/sys/class/power_supply/battery/current_now`) |

Rules: let the phone cool to thermal status 0 between runs; USB charging adds heat, so note battery temperature and repeat the key runs; never leave infinite searches running (spec §5.4); remove pushed files afterwards. When no phone is connected, steps are reported as **pending**, not failed (spec §6).

## 5. Proposed milestones

These continue the spec's numbering (A0–A18). "Heavy" follows spec §5.2.

| # | Deliverable | Depends on | Heavy | Acceptance criteria | Mac disk / phone heat |
| --- | --- | --- | --- | --- | --- |
| **A19** | `DeviceProfile` collector + Diagnostics fields; `tools/android-bench/` adb scripts from §4.2 (identification, SF and LLM runners, CSV output) | A0; A5 for SF steps; A8 for LLM steps | no (Kotlin + shell) | Identification output recorded for the user's phone; SoC, HTP arch guess, OpenCL presence and core clusters shown in Diagnostics; scripts produce a CSV | ~0 GB / none beyond short runs |
| **A20** | Stockfish CPU tuning (can be folded into A18): `ARCH=arm64-universal` build, SF-1…SF-4, `Threads`/`Hash` defaults per device class, thermal-headroom thread drop, optional affinity experiment (C5) | A5, A19 | yes (one SF build) | Bench table for the user's phone; universal binary runs `uci`/`bench` on device; defaults chosen from data; no source change to Stockfish (`git status` clean) | +0.03 GB / ~15 min of load, cooled between runs |
| **A21** | Adreno GPU spike: llama.cpp b8855 with `GGML_OPENCL=ON` in the `:llm` build (behind a flag), LLM-1/2 and SYS-1 | A8 (A8b recommended), A19; Snapdragon with Adreno 7xx/8xx; **approval to fetch OpenCL headers and ICD loader** (Khronos, Apache-2.0) | yes | LFM2.5-350M runs with all layers on GPU from the app (not only adb); top-1 agreement ≥ 95% vs CPU over 20 briefs at temperature 0; pp/tg and SYS-1 recorded; a forced driver failure falls back to CPU without an app crash | +0.3–0.5 GB / short GPU bursts |
| **A22** | Hexagon NPU spike: `GGML_HEXAGON=ON`, LLM-3 and SYS-1 on a Q4_0 GGUF | A21 results, D16, D17, D18; Snapdragon 8 Gen 2 or newer | yes (x86-64 Docker on Apple Silicon) | HTP session opens **inside the app** (unsigned PD) on the user's phone; LFM2.5 Q4_0 generates; agreement and speed recorded; graph splits counted; clean fallback when the session fails | **Hexagon SDK + Docker image: several GB (estimate 5–12 GB, not measured)**, more than the current free space without D10 cleanup / moderate |
| **A23** | Backend selector: ordered chain, golden probe, crash marking, "Accelerator: Auto / CPU only" setting, thermal-aware `nThreads` | A8b, A19, and A21/A22 outcomes | no (yes for device tests) | Killing the `:llm` process during a GPU/NPU probe marks that backend bad and the next request uses the CPU; the setting persists; template fallback unchanged | ~0 / none |
| **A24** | *(later, with D8)* Maia spike: ONNX → LiteRT or ONNX Runtime Mobile on CPU, optional LiteRT GPU | D8 | yes | Policy-only move in < 50 ms on a big core; same top move as lc0 on desktop for a fixed FEN set | ~0.1 GB / negligible |

## 6. Open decisions for the user

Numbering continues the spec's D1–D12.

| # | Decision | Recommendation |
| --- | --- | --- |
| **D13** | Accept the verdict: **no NPU/GPU work for Stockfish**; spend the effort on CPU tuning (A20) | Yes |
| **D14** | Replace D4's optional second binary with Stockfish's `ARCH=arm64-universal` (runtime dotprod dispatch, one file) | **Closed by A5: no.** Universal embeds the net regardless of `NNUE_EMBEDDING_OFF` (SPEC-ANDROID.md 2.2 item 4). A plain `armv8` second binary stays a later D4 item |
| **D15** | Run the Adreno OpenCL spike (A21) after A8, if the phone is a Snapdragon with Adreno 7xx/8xx? It needs a small download (OpenCL headers / ICD loader) | Yes, after A8 numbers exist |
| **D16** | Approve the Hexagon NPU spike (A22): install Qualcomm's proprietary Hexagon SDK and its Docker toolchain (multi-GB, x86-64 emulation on this Mac) | **Defer.** Only if A8/A21 show the CPU/GPU misses targets on the user's phone, and only after D10 frees disk |
| **D17** | Licensing stance for vendor runtimes: (a) never bundle proprietary QNN/vendor libraries and only `dlopen` system libraries, or (b) add a GPLv3 §7 linking exception for our own code so QNN libraries could be bundled | (a). It keeps the app GPLv3-clean and F-Droid-compatible; revisit only with legal review |
| **D18** | Model format if an NPU path proceeds: one **pure Q4_0** GGUF for every backend (needed by Hexagon, best on Adreno), or keep Q4_K_M for CPU and import a second Q4_0 file | Keep Q4_K_M (spec D3) unless A22 is approved; then test Q4_0 quality on the desktop harness first |
| **D19** | Allow a one-off on-device PGO build of Stockfish (instrumented binary run over adb)? The spec currently forbids `profile-build` | No for now; maybe in A20 if the user wants the last few percent |

## 7. Sources

Local (read-only):

- **[L1]** Stockfish checkout `/Users/dilip/Documents/SF-engine/stockfish` @ `feb944e2` (2026-12-08): `src/nnue/*`, `src/Makefile`, `src/universal/entry_arm64.cpp`, `src/numa.h`, `src/memory.cpp`, `src/evaluate.cpp`; commit messages `8e5392d7` (2025-11-11), `f614ff90`, `0e78190b`, `24a55189`, `2cbf39f8`, `2d239de4` (2026), `26647279` (2026-11-09), `a0eb0b75` (2026-12-08). Tags: `sf_18` 2026-01-16, `sf_19` 2026-09-05.
- **[L2]** llama.cpp b8855 at `/Users/dilip/.unsloth/llama.cpp`: `docs/backend/snapdragon/{README,developer}.md`, `docs/backend/OPENCL.md`, `ggml/src/ggml-hexagon/*`, `ggml/src/ggml-opencl/ggml-opencl.cpp`, `src/models/lfm2.cpp`.

Web (read 2026-12-11; "updated" is the page's own date where shown):

- **[S1]** Android NDK, "NNAPI Migration Guide" (NNAPI deprecated in Android 15): https://developer.android.com/ndk/guides/neuralnetworks/migration-guide
- **[S1b]** Android Developers, "Migrate from the TensorFlow Lite Interpreter to CompiledModel" ("the `CompiledModel` API has no NNAPI accelerator"): https://developer.android.com/agents/skills/device-ai/litert/litert-runtime/references/migration
- **[S2]** Google AI Edge, "NPU acceleration with LiteRT" (Google Tensor AOT only; Qualcomm, MediaTek, Samsung Exynos AI LiteCore AOT + on-device): https://developers.google.com/edge/litert/next/npu
- **[S3]** Google AI Edge, "Qualcomm NPU (AI Engine Direct) with LiteRT" (supported SoCs SM8450–SM8850), updated 2026-05-28: https://developers.google.com/edge/litert/next/qualcomm
- **[S4]** Google AI Edge, "LiteRT-LM Overview" (supported models and benchmarks), updated 2026-10-06: https://developers.google.com/edge/litert-lm/overview
- **[S5]** llama.cpp, Snapdragon backend docs (Hexagon + OpenCL; benchmarks from build 6733, Oct 2025): https://github.com/ggml-org/llama.cpp/tree/master/docs/backend/snapdragon (same text in [L2])
- **[S6]** llama.cpp, OpenCL backend docs (Adreno support, Q4_0 optimisation): https://github.com/ggml-org/llama.cpp/blob/master/docs/backend/OPENCL.md (same text in [L2])
- **[S7]** PyTorch ExecuTorch, LFM2 example README (XNNPACK and MLX exports): https://github.com/pytorch/executorch/blob/main/examples/models/lfm2/README.md
- **[S8]** Liquid AI, "How Liquid AI Uses ExecuTorch…", 2025-10-22: https://www.liquid.ai/blog/how-liquid-ai-uses-executorch-to-power-efficient-flexible-on-device-intelligence
- **[S9]** Liquid AI, "Introducing LFM2.5", 2026-01-05 (modified 2026-11-01), inference speed table: https://www.liquid.ai/blog/introducing-lfm2-5-the-next-generation-of-on-device-ai
- **[S10]** Liquid AI docs, LEAP SDK Quick Start (deprecation notice, v0.10.7, `INTERNET` for the downloader): https://docs.liquid.ai/deployment/on-device/sdk/quick-start
- **[S11]** "HexVIO: Towards All-Day Stereo-Inertial Tracking Through Commodity DSPs", arXiv 2610.03283v1, Oct 2026 (FastRPC round-trip costs): https://arxiv.org/html/2610.03283v1
- **[S12]** Qualcomm, Game Developer Guide, "Qualcomm Hexagon DSP" (FastRPC is IPC, slower than a GPU round trip, no shared caches), updated 2026-09-22: https://docs.qualcomm.com/bundle/publicresource/topics/80-78185-2/dsp.html
- **[S13]** Qualcomm Developer Blog, "How AI models reach the Hexagon NPU: QAIRT, FastRPC, Stubs & Skels explained", Oct 2026: https://www.qualcomm.com/developer/blog/2026/10/how-ai-models-reach-hexagon-npu-qairt-fastrpc-hexagon-explained
- **[S14]** llamadart issue #2454, "Qualify an app-distributed Qualcomm Hexagon kit for LiteRT-LM on Snapdragon" (QAIRT file sizes, per-SoC model sizes, SoC → HTP mapping): https://github.com/leehack/llamadart/issues/2454
- **[S15]** Qualcomm support forum, "QNN HTP context binary from a third-party Android app on SM8635 (V73): fails on OEM firmware…": https://mysupport.qualcomm.com/supportforums/s/question/0D5dK00000VebVrSAJ/
- **[S16]** LibreStatic, `lightforge-hvx` (requirements: `libcdsprpc.so` in `public.libraries.txt`, unsigned PD shell; open-source-only HVX build): https://github.com/LibreStatic/lightforge-hvx
- **[S17]** Stockfish Docs, FAQ, "Can Stockfish use my GPU?": https://official-stockfish.github.io/docs/stockfish-wiki/Stockfish-FAQ.html
- **[S18]** lichess-org/fishnet README, "Will fishnet use my GPU?": https://github.com/lichess-org/fishnet/blob/main/README.md
- **[S19]** TalkChess, "Why is there no bulk evaluation happening in Alpha Beta?": https://talkchess.com/viewtopic.php?t=78598&start=10 and https://talkchess.com/viewtopic.php?p=911181
- **[S20]** Hacker News, "The neural network of the Stockfish chess engine" (comment on per-thread GPU instances): https://news.ycombinator.com/item?id=25759430
- **[S21]** Leela Chess Zero README (backends: BLAS/DNNL, CUDA/cuDNN, HIP, onnxruntime, Metal, experimental SYCL): https://github.com/LeelaChessZero/lc0 ; lczero.org "Backend" (SE-ResNet topology, weights format): https://lczero.org/dev/backend/
- **[S21b]** `play-lc0` (Maia 1100–2200: 64×6-SE, 3.3 MB ONNX): https://github.com/hunterchen7/play-lc0
- **[S21c]** lczero.org, "Running lc0 on Android with a Chess App": https://lczero.org/dev/wiki/running-lc0-on-android-with-a-chess-app/
- **[S21d]** Hugging Face `cstr/maia-chess-onnx-opset15` (Maia ONNX via `leela2onnx`, licence gpl-3.0): https://huggingface.co/cstr/maia-chess-onnx-opset15
- **[S22]** Google Play Console Help, app size limits (base module 200 MB, asset packs 1.5 GB), via https://support.google.com/googleplay/android-developer/answer/9859372#size_limits (quoted in https://support.google.com/googleplay/android-developer/thread/311558496)
- **[S22b]** Wikipedia, "Efficiently updatable neural network": https://en.wikipedia.org/wiki/Efficiently_updatable_neural_network
- **[S23]** Geekbench Browser, Android Benchmarks chart (where to check the single-core ratios assumed in §1.7; not read in detail): https://browser.geekbench.com/android-benchmarks
- **[S24]** Explore AI Directory, "Nexa SDK Review, Pricing & Alternatives (2026)" (secondary source on NPU licensing): https://www.exploreai.directory/tools/nexa-sdk ; Qualcomm Developer Blog, "NexaSDK for Android", Nov 2025: https://www.qualcomm.com/developer/blog/2025/11/nexa-ai-for-android-simple-way-to-bring-on-device-ai-to-smartphones-with-snapdragon
- **[S25]** Hugging Face `litert-community/Phi-4-mini-instruct` commit "mark the MediaPipe LLM Inference API maintenance-only": https://huggingface.co/litert-community/Phi-4-mini-instruct/commit/edafb1440931b748aeb7d0ae767109903d3d6d8d
- **[S26]** Qualcomm `GenieX` (llama.cpp and QAIRT engines; QAIRT models precompiled from AI Hub): https://github.com/qualcomm/GenieX
- **[S27]** GNU General Public License v3, §1 "System Libraries" and §7 "Additional Terms": https://www.gnu.org/licenses/gpl-3.0.html

**Not verified in this session (flagged for follow-up):** QAIRT/QNN licence redistribution terms; the Hexagon SDK licence's effect on built skels; exact `uses-native-library` behaviour for `libOpenCL.so` on the user's phone; ADPF / affinity permissions for a child process; per-op `dspqueue` latency; any measured Stockfish nps on a 2023–2025 phone (no reliable published figure was found).
