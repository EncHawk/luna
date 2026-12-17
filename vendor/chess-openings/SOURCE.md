# chess-openings (vendored data)

Opening names by ECO code and move sequence, for the desktop `server/chess/openings.ts` loader (copy or link to `data/openings.tsv`) and the Android app (bundled as an asset). This is **data only**: no code, assets or branding from the source project are used.

| Field | Value |
| --- | --- |
| Source | https://github.com/lichess-org/chess-openings |
| Commit | `48a8c0e733facfdc9a3723fe882e51ec28014074` (2026-11-20T22:34:56Z, "Merge pull request #425 from YiheHuang/fix/null-move-crash-minimal") |
| Licence | **CC0 1.0 Universal** (public domain dedication). GitHub reports `CC0-1.0`; the full legal code is in `COPYING.txt`, copied unchanged |
| Retrieved | 2026-12-10, from `raw.githubusercontent.com` at the commit above |
| Approved by | The user (decision D9 in `android/SPEC-ANDROID.md`) |

## Files

| File | Contents | SHA-256 |
| --- | --- | --- |
| `openings.tsv` | `a.tsv` … `e.tsv` combined: the shared header `eco<TAB>name<TAB>pgn` once, then the data rows of a, b, c, d and e in that order, unchanged. 3,865 openings, 3,866 lines, LF endings | `ea20307b7d5edba152ca69f2f9c8f92cb2260169d53e3596ea6fadbeca916b18` |
| `COPYING.txt` | CC0 1.0 Universal legal code from the source repository, unchanged | `a2010f343487d3f7618affe54f789f5487602331c0a8d03f49e9a7c547cf0499` |

Each downloaded file matched its git blob SHA in the source tree at the commit above:

| Upstream file | Git blob SHA | Lines (incl. header) |
| --- | --- | --- |
| `a.tsv` | `561099854a15dfb523759aa87993a1fe480a6abc` | 824 |
| `b.tsv` | `81e29d1a65aa7e7f0c607b5e47c140a08cfb72ae` | 782 |
| `c.tsv` | `c882c56bcf34c6325b9ca60d20afac2e55604f08` | 1,251 |
| `d.tsv` | `a829bac9d2f288b033d605e842f3b802379e3455` | 645 |
| `e.tsv` | `93a82e1f505e06256530736b45460738bd50e897` | 368 |
| `COPYING.txt` | `0e259d42c996742e9e3cba14c677129b2c1b6311` | — |

## Updating

Fetch the five TSVs and `COPYING.txt` at a new pinned commit, check each against `git hash-object` and the tree's blob SHAs, combine them the same way, and update this file. The PGN column uses SAN with move numbers (`1. e4 e5 2. Nf3`); the desktop loader strips move numbers and matches SAN after replaying each line.
