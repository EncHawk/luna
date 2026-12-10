# M7 real-runtime approval and acceptance

No lc0, Maia weights or Stockfish were installed/downloaded for M7. The implementation and browser checks use scripted fixtures. The unconfigured path was also checked in the real app with no lc0 process. The items below are a proposed approval list, **not an installation performed by this milestone**.

## Binary and platform

- The protocol spike is pinned to **lc0 v0.31.2**, commit `8ba8aa426460bbeda452754ff7d6a9bb60bb0e54`. Runtime requires an `id name Lc0 v0.31.2` or newer version, plus advertised `VerboseMoveStats` and `WeightsFile`. Unknown flags, unsupported backends, load failures or incomplete policies leave Maia unavailable rather than guess a distribution.
- This machine reports **macOS 26.6.2 / arm64**. For this Apple Silicon Mac, the current [Homebrew lc0 formula](https://formulae.brew.sh/formula/lc0) reports **0.32.1**, licence **GPL-3.0-or-later**. Its `arm64_tahoe` compressed bottle is **19,498,217 bytes**, SHA-256 `7a1d1d13de8396fbf2c8b91fedb5e6e880f43c8b7a4a195351f78904da1dd6f3`. Size came from HTTP **HEAD only**, not a binary download. Other macOS bottles, installation size and dependencies can differ. Review the package-manager installation plan for this machine before approval. The [v0.31.2 release](https://github.com/LeelaChessZero/lc0/releases/tag/v0.31.2) lists no macOS archive, so that exact version requires an approved platform build/package. [lc0 COPYING](https://github.com/LeelaChessZero/lc0/blob/v0.31.2/COPYING) and file notices govern it.
- **0.32.1 is a candidate, not runtime-certified here.** The binary's default compiled backend is used; no GPU backend or extra runtime is installed by the app. Confirm its backend can load the original Maia convolutional `.pb.gz` nets on this Mac. The wrapper disables implicit `lc0.config` (`--config=`), sets `--policy-softmax-temp=1`, `--noise-epsilon=0`, `--temperature=0`, `--threads=1`, and enables verbose stats. Maia inference never performs an engine/model fetch.
- Real comparison flags also require **Stockfish 16+**, `ENGINE_THREADS=1`, and the same deterministic analysis settings used elsewhere. A narrator GGUF is not needed: use `NARRATOR_MODE=template`.

## Original Maia-1 weight files

Use the original lc0-compatible **Maia-1** networks, not Maia-2/3 checkpoints. Settings specifies ratings 1100–1900 in steps of 200; M7 supports these five files. Missing ratings are omitted from health and the selector. Installing only 1500 is enough for the first smoke run; no need to obtain all five first.

Metadata was read from the [official weights directory](https://github.com/CSSLab/maia-chess/tree/master/maia_weights) at commit **`749204cf5979ce7f8b0412e804a4ee7c83c49ff8`**, without fetching weight contents.

| Rating | File | Exact compressed bytes | Git blob SHA-1 (not a SHA-256 checksum) |
| --- | --- | ---: | --- |
| 1100 | maia-1100.pb.gz | 1,313,193 | 10838269d236a981a3139d8377c28ce67fa19e99 |
| 1300 | maia-1300.pb.gz | 1,244,431 | 97181c6cc59de5a2d0c2d6a0fe1eb440cf76d7f2 |
| 1500 | maia-1500.pb.gz | 1,258,199 | 651551e2603c3efba9c6ded3b87da302c40722fb |
| 1700 | maia-1700.pb.gz | 1,313,415 | ab4208a76eaf4ddca63df71664a2c38cd46c350e |
| 1900 | maia-1900.pb.gz | 1,262,607 | 52d22a8213ac82ffd4f9258c41f8dff8a4a00282 |
| **All five** | | **6,391,845** | |

The [Maia repository licence](https://github.com/CSSLab/maia-chess/blob/master/LICENSE) is **GPL-3.0**. In [the weights-licence discussion](https://github.com/CSSLab/maia-chess/issues/76#issuecomment-4982341747), the maintainer describes the release as GPL 3 and directs users to upstream licences. No separate, more permissive weight licence was found. Preserve the repository's licence/notices with any approved local copy; redistribution/bundling is not implemented or authorized by M7. No weights are checked in. [Maia's instructions](https://github.com/CSSLab/maia-chess#how-to-run-maia) specify lc0 and `go nodes 1`, with no search, for human move preferences.

After approval, obtain the selected files from that pinned upstream revision, verify their size and Git blob identity, and record SHA-256 hashes of the approved local copies for the real run. The app accepts a readable directory of these names and lets lc0 validate/load the contents; it does not claim filename/size alone authenticate a model.

## Real acceptance still required

1. Record the actual lc0 version/build, backend, package dependencies and approved weight SHA-256 hashes. Set `LC0_PATH` and `MAIA_WEIGHTS_DIR` to those existing local files; keep `ENGINE_THREADS=1` and `NARRATOR_MODE=template`.
2. Run `bun run doctor` with real Stockfish as well. It now verifies lc0's UCI handshake/options and a complete legal-policy `go nodes 1` response for every installed supported rating. It neither fetches nor installs anything.
3. Save a **real nodes-1 Maia transcript** for startpos and representative Black-to-move, castling, promotion, terminal/draw and tactical FENs. Confirm the assumed `info string <uci> (<index>) N: ... (P: <percent>%) ...` stdout format against the installed build. The cited recorded fixture is an older, non-Maia 861-node search, not this acceptance capture.
4. Paste those positions in the app. Confirm top-five raw-policy probabilities (normalized only for printed-P rounding) sum to at most 100, actual labels/SAN match the legal moves, rating changes select the expected file, repeated cold positions agree, and comparison flags use real before/after Stockfish expected scores for the mover.
5. Verify serialized/cancelled requests, stop draining, rating reload cost, first-use load time, CPU/RAM use and board responsiveness. Recheck that unsetting lc0 configuration hides the panel. A weight/backend load failure must show `maia.available=false` without breaking board/import or Stockfish analysis.

The fake tests certify the parser, plumbing, bounds, flags, optional behavior and cancellation. They do not establish Maia's calibration, version/backend compatibility, real policy quality, real latency or real Stockfish accuracy.
