# Lichess analysis-board parity

Reference: the public Lichess analysis board (behaviour only; no Lichess code, CSS, pieces, sounds, icons or branding are reused). Status is for branch `ao/stockfish/lichess-board-features` on top of `ao/stockfish/no-scroll-layout`.

Owners: **board** = luna-12 (`web/components/board/*`), **layout** = luna-10 (page composition, BoardFrame, tools column, MoveList/PvLines, orientation), **narration** = luna-9, **graph** = luna-11, **out** = out of scope (online-only or multiplayer).

## Layout

| Feature | Lichess | Ours | Owner |
| --- | --- | --- | --- |
| Board + vertical eval bar on the left, fits viewport | yes | partial (board column; no-scroll work in progress) | layout |
| Tools column: engine header (toggle, depth, nps), PV lines | yes | partial (tab-hidden behind "Engine & moves") | layout |
| Two-column move table (white/black per row, move numbers) | yes | partial (one ply per row) | layout |
| Pinned controls under the move list (first/prev/next/last, menu) | yes | partial (toolbar under the board) | layout |
| Single-open tabs under the board (explorer, practice, etc.) | yes | missing | layout |
| Eval graph under the board | yes | partial (Review only) | graph |
| Page stays short (no long scroll) | yes | partial | layout |

## Board interaction

| Feature | Lichess | Ours | Owner |
| --- | --- | --- | --- |
| Click-click and drag-drop moves, touch | yes | have | board |
| Drag ghost (piece follows pointer, faded origin) | yes | have | board |
| Legal-move dots and capture rings | yes | have | board |
| Last-move, check and selected-square highlights | yes | have (radial check glow) | board |
| Hover-target highlight while dragging | yes | have | board |
| Smooth piece animation, respects reduced motion | yes | have | board |
| Promotion picker overlaid on the board | yes | have | board |
| Right-drag arrows, right-click circles, modifier colours, left-click clears | yes | have | board |
| Engine best-move arrow (toggle) | yes | have (Settings + A; layout passes the move) | board |
| Threat arrow | yes (X) | have (T) | board |
| Coordinates inside / outside / off | yes | have | board |
| Board colour themes, piece size | yes | have (own palettes, our pieces) | board |
| Move / capture sounds (on by default, four sound sets) | yes | have (Web Audio, no files) | board |
| Premoves | play only | n/a in analysis | out |
| Board orientation rules, flip | yes | have (being reworked) | layout |

## Navigation and keyboard

| Feature | Lichess | Ours | Owner |
| --- | --- | --- | --- |
| Left/Right one ply | yes | have (bug fix in progress) | layout |
| Up/Down or Home/End first/last | yes | have | board |
| F flip | yes | have | — |
| A best-move arrow, Space play best move | yes | have | board |
| L / Z engine toggles | yes | partial (E) | — |
| Shortcut help | yes (?) | have (status bar list, README) | board |
| Scroll wheel over board steps moves | yes | missing | board |

## Analysis tree

| Feature | Lichess | Ours | Owner |
| --- | --- | --- | --- |
| Variations: playing from an earlier ply branches, inline parenthesised side lines | yes | have in store + `moveListModel`; MoveList render pending | board (store) + layout (MoveList) |
| Promote / delete variation | yes | have | board |
| Move glyphs/annotations from review | yes | have (Review) | — |
| Comments, NAG editing (! ? !! ?? !? ?!) | yes | have (imported from PGN too) | board |
| FEN input/copy, PGN import | yes | have | — |
| PGN export of the tree (copy, download), FEN copy | yes | have | board |
| Review: explore side lines without touching the stored game | yes | missing (wired after BoardFrame lands) | board |
| Opening name | yes | have when an optional local `data/openings.tsv` exists (not downloaded) | board |

## Out of scope (online-only)

Opening explorer and tablebase lookups, cloud eval, multiplayer, studies sync, chat, broadcast, practice-with-computer servers. Guess, Socratic and Train boards stay quizzes: no variations there.
