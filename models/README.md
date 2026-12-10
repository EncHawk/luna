# Narrator candidates and approval checklist

No weights are bundled, downloaded, or selected as a default. `manifest.json` pins candidate download URLs to Hugging Face commits and records publisher LFS SHA-256 values and exact byte counts. Metadata and small model cards/licences were read on 2026-12-10; no GGUF content was downloaded. A real harness run is still required for each candidate, in model mode, before selecting the smallest passing file. The 350M candidate should additionally be evaluated in hybrid mode.

| Repository | Exact file | Bytes | Decimal GB | Licence observed | Configured llama.cpp floor |
| --- | --- | ---: | ---: | --- | --- |
| [LiquidAI/LFM2.5-350M-GGUF](https://huggingface.co/LiquidAI/LFM2.5-350M-GGUF) | LFM2.5-350M-Q4_K_M.gguf | 229,312,224 | 0.229 | LFM Open License v1.0 | b8110 |
| [LiquidAI/LFM2-1.2B-GGUF](https://huggingface.co/LiquidAI/LFM2-1.2B-GGUF) | LFM2-1.2B-Q4_K_M.gguf | 730,893,248 | 0.731 | LFM Open License v1.0 | b8110 |
| [lmstudio-community/LFM2.5-2.6B-GGUF](https://huggingface.co/lmstudio-community/LFM2.5-2.6B-GGUF) | LFM2.5-2.6B-Q4_K_M.gguf | 1,674,454,368 | 1.674 | LFM Open License v1.0 | b10287 |
| [ggml-org/gemma-4-E2B-GGUF](https://huggingface.co/ggml-org/gemma-4-E2B-GGUF) | gemma-4-E2B-Q8_0.gguf | 4,967,473,184 | 4.967 | Apache-2.0 | b10287 |
| [ggml-org/gemma-4-E4B-GGUF](https://huggingface.co/ggml-org/gemma-4-E4B-GGUF) | gemma-4-E4B-Q8_0.gguf | 8,031,218,528 | 8.031 | Apache-2.0 | b10287 |
| [ggml-org/gemma-4-12B-GGUF](https://huggingface.co/ggml-org/gemma-4-12B-GGUF) | gemma-4-12B-Q8_0.gguf | 12,669,623,008 | 12.670 | Apache-2.0 | b10287 |

Total for these six files: **28,302,974,560 bytes (28.303 GB)**. Downloading candidates one at a time reduces disk requirements. Additional disk space is required for partial files, runtime context, and reports. No projector weights are needed for text-only narration. These exact ggml-org revisions offer Q8_0 and BF16, not Q4_K_M; using a different quantizer/file requires a new pinned manifest entry and evaluation.

## Licence review

All three LFM repositories include the **LFM Open License v1.0**. It has a commercial-use revenue threshold of USD 10 million and redistribution/notice obligations; review the actual licence for the intended user/entity and distribution. Sources: [350M licence](https://huggingface.co/LiquidAI/LFM2.5-350M-GGUF/blob/657e078c94084481950a2d555a941481f715536b/LICENSE), [1.2B licence](https://huggingface.co/LiquidAI/LFM2-1.2B-GGUF/blob/5399e76c648f4eb8c053feb1ab747277dea5bf8b/LICENSE), [2.6B licence](https://huggingface.co/lmstudio-community/LFM2.5-2.6B-GGUF/blob/32706da824510cace8c8a267b8134073a0c30fec/LICENSE).

The converted Gemma cards and the upstream Google [E2B](https://huggingface.co/google/gemma-4-E2B), [E4B](https://huggingface.co/google/gemma-4-E4B), and [12B](https://huggingface.co/google/gemma-4-12B) cards label these releases **Apache-2.0**. This differs from SPEC.md's older claim about separate Gemma terms. No LICENSE file was available at the inspected converted revisions; confirm the upstream licence/notice package before any redistribution. This metadata review is not redistribution approval. Nothing is bundled by M4, and fetch-on-install still requires the user to accept the relevant terms.

## Runtime compatibility is not yet certified

Installed `llama-server` reports **8110 (237958db3)**. Its help confirms the flags used by the manager, including `--offline`. The OpenAI-compatible transport and process lifecycle are tested with a fake server, not real GGUF files.

[llama.cpp b8110 source](https://github.com/ggml-org/llama.cpp/blob/b8110/src/llama-arch.cpp) contains `lfm2` and no `gemma4`. [b10287 source](https://github.com/ggml-org/llama.cpp/blob/b10287/src/llama-arch.cpp) contains `gemma4`, and the pinned 2.6B model card says its conversion used b10287. Accordingly the latter four candidates have a conservative b10287 floor. **These are compatibility floors, not measured minimum supported releases.** Exact file/tokenizer support, especially the newer 12B variant, may require a later build and remains unverified until a real load. The installed b8110 cannot be assumed to serve Gemma. No software update was performed.

The manager checks available RAM >= file size × 1.3 before loading. On macOS this is vm_stat (free + inactive + speculative + purgeable) pages × the reported page size; other platforms use os.freemem(). A failed vm_stat read falls back to os.freemem(); an invalid/unavailable measurement refuses model loading. Doctor and health report the same measurement algorithm, byte count and method. This is the spec's uncalibrated heuristic; context and platform overhead may require more. The 12B file needs at least 16,470,509,911 free bytes under this heuristic, so this 16-GiB machine is not a practical target for that file with other services running.

## Commands after explicit user approval

Listing candidates never downloads:

```sh
bun run models:fetch
```

After approving a specific file's size and licence, fetch only that file:

```sh
bun run models:fetch --model LFM2-1.2B-GGUF --accept-license
NARRATOR_MODEL_PATH=./models/LFM2-1.2B-Q4_K_M.gguf NARRATOR_MODE=model bun run doctor
NARRATOR_MODE=model bun run eval:narrator --model LFM2-1.2B-GGUF > /tmp/narrator-lfm12-model.json
NARRATOR_MODE=hybrid bun run eval:narrator --model LFM2.5-350M-GGUF > /tmp/narrator-lfm350-hybrid.json
```

The example hybrid command needs the 350M file separately approved and fetched first. Run model mode once for **each** candidate file, with real Stockfish 16+, then compare report sizes and acceptance. Record the actual llama.cpp build, CPU/GPU settings and hardware with the reports. A failure to load, absent memory/token telemetry, synthetic evidence, a cached result, or fewer than 200 cases prevents acceptance. Reports include every quality gate, p50/p95 latency/throughput, cold load, mean peak RSS, tokens per explanation, exact model hash and machine details.

The downloader resumes `.part` files only with matching Content-Range, restarts if Range is ignored, checks size and SHA-256 incrementally, and atomically renames a verified complete file. No app request downloads models. The default model path remains unselected (`models/narrator.gguf`); set NARRATOR_MODEL_PATH to a pinned filename after evaluating it.

With the pinned Bun 1.3.3 runtime, setting any HTTP_PROXY, HTTPS_PROXY or ALL_PROXY variable (including lowercase variants) disables model transport, even if NO_PROXY is also set. This conservative guard prevents an ambient proxy from receiving position briefs; model loading/generation falls back to templates before any HTTP request. Launch with those variables unset to use a local model. The newer `proxy: false` fetch option is not assumed available on Bun 1.3.3. This does not affect the explicit model downloader.
