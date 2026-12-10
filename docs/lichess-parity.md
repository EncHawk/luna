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
| Drag ghost (piece follows pointer, faded origin) | yes | missing | board |
| Legal-move dots and capture rings | yes | have | board |
| Last-move, check and selected-square highlights | yes | partial (flat check fill) | board |
| Hover-target highlight while dragging | yes | missing | board |
| Smooth piece animation, respects reduced motion | yes | missing | board |
| Promotion picker overlaid on the board | yes | partial (modal dialog) | board |
| Right-drag arrows, right-click circles, modifier colours, left-click clears | yes | missing | board |
| Engine best-move arrow (toggle) | yes | partial (hover arrow only) | board (+ layout passes the move) |
| Threat arrow | yes (X) | have (T) | board |
| Coordinates inside / outside / off | yes | partial (inside only) | board |
| Board colour themes, piece size | yes | missing | board |
| Move / capture sounds (off by default here) | yes | missing (synthesised, no files) | board |
| Premoves | play only | n/a in analysis | out |
| Board orientation rules, flip | yes | have (being reworked) | layout |

## Navigation and keyboard

| Feature | Lichess | Ours | Owner |
| --- | --- | --- | --- |
| Left/Right one ply | yes | have (bug fix in progress) | layout |
| Up/Down or Home/End first/last | yes | partial (Up/Down only) | board |
| F flip | yes | have | — |
| A best-move arrow, Space play best move | yes | missing | board |
| L / Z engine toggles | yes | partial (E) | — |
| Shortcut help | yes (?) | partial (status bar list) | board |
| Scroll wheel over board steps moves | yes | missing | board |

## Analysis tree

| Feature | Lichess | Ours | Owner |
| --- | --- | --- | --- |
| Variations: playing from an earlier ply branches, inline parenthesised side lines | yes | missing (truncates) | board (store) + layout (MoveList), design approval first |
| Promote / delete variation | yes | missing | as above |
| Move glyphs/annotations from review | yes | have (Review) | — |
| Comments, NAG editing | yes | missing | out (v1) |
| FEN input/copy, PGN import | yes | have | — |
| PGN export of the tree | yes | missing | out (v1; follow-up) |
| Opening name | yes | missing | out (needs opening DB) |

## Out of scope (online-only)

Opening explorer and tablebase lookups, cloud eval, multiplayer, studies sync, chat, broadcast, practice-with-computer servers.
