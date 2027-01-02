# Luna for Android: screen map

> **2026-12-24:** the app now runs Luna through `llama-server` and uses the internet for the model download and game import. Where this document describes the template/hybrid narrator, JNI llama.cpp or "no INTERNET", it is history; see [README](../README.md).

Every surface of the web app (`web/` at luna-12, hash routes in `App.tsx`) and where it lives in the native app. Package `app.luna.chess`, module `:app`. The navigation table is `nav/NavSpec.kt`. `NavSpecTest` checks that every destination is reachable and that the settings gear works from every tab.

**Legend.** *Tab* is a bottom-bar destination. *Pushed* is a full screen with a back arrow. *Dialog* is a full-screen dialog destination. *Sheet* is a modal bottom sheet. *Section* is one of the collapsible tool sections under a board, and only one section is open at a time.

## 1. Navigation frame

| Web | Android | Where |
| --- | --- | --- |
| `AppHeader` (logo, page links, Import game button) | Top app bar on every screen: title, status chip, a context action (**Import** on Games), and the **settings gear** at the top right | `nav/LunaApp.kt` |
| `AppHeader` page links | Bottom navigation bar with 5 tabs: **Analyze · Games · Learn · Train · Play** | `nav/LunaApp.kt`, `Tab` in `NavSpec.kt` |
| `#/analyze` (the default route) | **Analyze** tab, start destination, route `analyze?fen={fen}&pgn={pgn}&at={at}&bottom={bottom}`. Opened from a game it gets the whole game as PGN (`GameAt`) and stands at that move, with the same side at the bottom; if the PGN cannot be read, it starts from `fen` | `ui/analyze/AnalyzeScreen.kt` |
| `#/review/:id` | **Review** pushed from Games, route `review/{reviewId}`. The Games tab stays selected | `ui/review/ReviewScreen.kt` |
| `#/socratic?…` (query `fen`, `review`, `ply`, `card`) | **Learn** tab, route `learn?fen=&reviewId=&ply=&cardId=`. Starts a round on its own when it gets arguments | `ui/learn/LearnScreen.kt` |
| `#/train` | **Train** tab | `ui/train/TrainScreen.kt` |
| `#/settings` | **Settings**, pushed from the gear on any screen (not a tab) | `ui/settings/SettingsScreens.kt` |
| (no web page; the web app lists games inside `ImportDialog`) | **Games** tab: list of stored games with players, result, plies and review status. Tapping a game starts or opens its review (using the review depth, or Quick review). The 🗑 button deletes a game after confirmation | `ui/games/GamesScreen.kt` |
| (new on Android) | **Play** tab: play Stockfish (Level 1–8, a rating, or full strength) or Maia 1100–1900, chosen from `PlayStrength.GROUPS` | `ui/play/PlayScreen.kt` |
| (new on Android) | **Share sheet**: PGN text or a `.pgn` file shared from any app (including the Lichess and chess.com apps) opens the Import dialog with the text filled in | `MainActivity.kt`, `SharedInbox` |
| (new on Android) | **Loading screen**: the logo until the settings are loaded and Stockfish has started, at most 10 s; not shown while the app is still in memory | `ui/loading/LoadingScreen.kt`, `AppContainer.startup` |
| `StatusBar` (engine, pool, Maia and narrator health) | **Status chip** in the top bar (engine state dot and narrator mode). Tapping it opens the **Status** sheet with full details | `ui/status/StatusViews.kt`, `StatusSheet` in `LunaApp.kt` |
| `StatusBar` → "Keyboard shortcuts" | Settings → **Help & gestures** (pushed). Lists the touch equivalents of every shortcut (table in section 7) | `HelpScreen` |
| "Skip to main content" link, focusing the page `h1` | Not needed: the top-bar title is the first TalkBack element on each screen | — |
| `talking-stockfish:focus-fen` event | Analyze ⋮ → **Load FEN** opens the Position section with the FEN field | `AnalyzeScreen.kt` |

## 2. Board frame (shared by Analyze, Review, Learn, Train and Play)

| Web | Android | Where |
| --- | --- | --- |
| `frame/BoardFrame` | `BoardScreenLayout`: player strips, a full-width board with the eval bar beside it, a one-line move strip, a control bar, then the tools area filling the rest. The page never scrolls | `ui/common/BoardScreen.kt` |
| `board/Board`, `Piece`, `SquareLayer`, `Arrows` | `ChessBoard` (Canvas). The pieces are our own geometric vectors, drawn in `PieceArt.kt`. Last-move, check, selection and legal-target highlights. Arrows for best move, threat, PV, claims and human moves. After a mistake the piece that should have moved stands on its square as a shadow (`shadowsOf`), with the best-move arrow: in reviews and their side lines, Daily, the deck, Learn and opening chapters | `ui/board/ChessBoard.kt`, `PieceArt.kt` |
| `useBoardInput` (drag or click to move) | Tap a piece, then tap a target. A horizontal swipe on the board steps exactly **one ply** per gesture | `ChessBoard.kt` |
| `useBoardMotion`, `animation.ts` | Slide animation on moves; turned off by Settings → Animate moves | `ChessBoard.kt` |
| `board/PromotionDialog` | `PromotionDialog` (Q/R/B/N picker) | `ChessBoard.kt` |
| `board/ExplainBadge` | "?" badge on the last move's destination square. Tapping it opens the **Explanation sheet** | `ChessBoard.kt` (`badgeSquare`) |
| `board/BoardSettings` (theme, piece size, coordinates, best-move arrow, animation, sounds) | Settings → **Board** section | `SettingsScreen` |
| `board/sounds.ts` | The sounds setting is stored. Sounds are not played yet (no audio assets shipped); see section 8 | — |
| `board/prefs.ts`, `orientation.ts` | `BoardPrefs` and `OrientationPref` in `:core` `SettingsStore`. **The board never flips after a move.** Only the Flip button or the orientation setting changes it | `ChessBoard`, every ViewModel |
| `EvalBar` | `EvalBar`, vertical, beside the board. It flips with the board | `ui/board/EvalViews.kt` |
| `MoveList` | `MoveStrip`, a one-line horizontal `LazyRow` under the board that scrolls to the current move. Side lines are marked, and the full tree is in the **Moves** section | `BoardScreen.kt`, `TreeViews.kt` |
| `frame/TreeMoveTable` | **Moves** section: `TreeMoves` (flowing main line with indented variations in parentheses, NAG glyphs, tap to jump) | `ui/common/TreeViews.kt` |
| First, previous, next, last buttons and "More actions" | `ControlBar`: ⏮ ◀ ▶ ⏭, Flip, Info (opens the Explanation sheet) and the ⋮ overflow menu. ◀ and ▶ step one ply | `BoardScreen.kt` |
| "More tools" and "Tools" disclosure | `ToolSections`: a chip row where only one section is open at a time | `BoardScreen.kt` |
| `PvLines` | `PvLines`: rank, eval, bold first move, PV. Tapping a line previews it on the board, where ◀ and ▶ step the PV and ✕ exits. **Play** applies the first move | `BoardScreen.kt` |
| `LevelSelect`, `SharedLevelSelect` | `LevelChips` (Beginner, Intermediate, Advanced) inside each explanation, shared through Settings | `BoardScreen.kt` |
| `FenInput` | FEN field in the Position section (Analyze) and the FEN sections (Learn, Train). Tolerant parsing, warnings as a banner, errors under the field | `AnalyzeScreen.kt`, `LearnScreen.kt`, `TrainScreen.kt` |
| `ThreatToggle` | **Threats** section switch, plus the ⋮ menu "Threat arrow" (a red arrow and summary) | `AnalyzeScreen.kt` |

## 3. Analyze (`#/analyze`)

| Web element | Android |
| --- | --- |
| Board, eval bar, engine header ("Engine details") | Board and eval bar. `EngineHeader` (depth, eval, engine name, a spinner while searching) sits at the top of the **Engine** section |
| Engine lines | **Engine** section → `PvLines` and an on/off switch. ⋮ → "Analysis on/off" |
| Threats (`ThreatToggle`) | **Threats** section |
| `HumanVsEngine` (Maia probabilities, hard-to-find, popular mistake) | **Human move** section: a rating picker, move probability bars, and the "hard to find" and "popular mistake" flags. It only exists when `Feature.HUMAN_MOVES` is on and the engine reports Maia; phone v1 has no lc0/Maia (D8), so it is hidden there |
| "Play a move" field | **Moves** section → a SAN/UCI input field |
| Annotate (move quality NAGs, comment, promote, delete), `AnalysisTools` | **Annotate** section: NAG chips (one quality NAG), comment field, **Promote variation**, **Delete from here** |
| PGN and FEN (copy PGN, copy FEN, paste PGN) | **PGN tools sheet** (ModalBottomSheet), from ⋮ → "FEN & PGN": copy or share the PGN, copy the FEN, paste and load a PGN |
| FEN input | **Position** section (Load FEN), material and opening name |
| PV preview, "Exit (Esc)", previous and next PV move | Tap a line to preview it. The control bar steps through it and ✕ exits |
| Play best (Space) | ⋮ → "Play best move" |
| Reset board, Retry position | ⋮ → "Reset board"; retry buttons on errors |
| Import game | ⋮ → "Import game" opens the **Import dialog** |
| `NarrationPanel` (Explain, "What is threatened?", "Why was my move bad?", stop, retry, claim pages) | **Explanation sheet**: question buttons, level chips, streaming text with a status line, claim chips (tap one to highlight its squares and arrows on the board), Stop and Retry. Opened by the board badge or the Info button |
| `LessonText` pagination | The sheet scrolls, so the text needs no pages. The word limits stay in the narrator |
| `EvidenceDrawer` (position evidence, raw packet, retry) | **Evidence sheet** from ⋮ → "Evidence" or the sheet's Evidence button: facts grouped by kind, with the raw packet behind a toggle and a Retry button |
| "Guess from this position" (deep link to Socratic) | ⋮ → "Guess from this position" opens **Learn** with `fen` |

## 4. Review (`#/review/:id`)

| Web element | Android |
| --- | --- |
| Progress bar, "Cancel review", "Retry review" | **Summary** section: progress bar, Cancel. ⋮ → "Cancel review". Retry on error. While a full review runs, "Quick review now" puts a quick one on the screen, made by the phone's own Stockfish so that it does not wait for the cloud; the full one goes on, and "Show it" opens it at the same move |
| Accuracy and counts per class | **Summary** (result line, accuracy for White and Black, inaccuracy, mistake and blunder counts) and the **Accuracy** section |
| `EvalGraph` (tap to jump) | **Accuracy** section → `EvalGraph` (Canvas). Tapping or dragging jumps to the nearest ply, and a cursor marks the current ply |
| Critical moments | **Critical moments** section. Tapping one jumps to it, and the board shows the right move as an arrow and a shadow piece |
| Move result (classification and best move) | Summary row for the selected ply: classification glyph and colour, played move vs best move |
| Engine lines at the ply | **Engine lines** section. Tapping a line shows its arrow |
| Exploring off the game and "Back to game" | Playing a different move on the board opens a **side line**. Its moves are graded like the game's, and the review itself stays as it is. A "Back to game" banner returns to the game |
| Make cards | Summary → Knightly's cloud says "Create puzzles from this game", and what went wrong if it did. As soon as the game has puzzles Knightly is gone, also when the review is opened again, and one line has "Open puzzles" (the deck). Also ⋮ → "Create puzzles" |
| Train / Socratic links | ⋮ → "Open blunder deck" (Train), "Train this game", "Guess from this mistake" (Learn with `reviewId` and `ply`), "Analyze from here" (Analyze with the whole game, and the side line if the board is in one, at that move) |
| (new on Android) New game | Summary → "Start new game", for a game from the Play tab that has ended: opens Play at the choice of colour and opponent, with the last ones chosen |
| FEN and PGN fields | **PGN tools sheet** (⋮ → "FEN & PGN") |
| Explain this move | Summary → "Explain" opens the **Explanation sheet** (`REVIEW_MOVE`) |

## 5. Learn: Socratic (`#/socratic`)

| Web element | Android |
| --- | --- |
| "Choose a position" (Socratic source: current position, a review, the deck, or a FEN) | Source chooser when idle: From a FEN, From my last review, From the blunder deck |
| Start round, New round | "Start round" and "New round" buttons |
| Round FEN | FEN field in the chooser |
| Hint buttons with the score cap | Three hint buttons, each showing its remaining cap. Hint squares are highlighted on the board |
| Pending guess, then confirm | The first move made on the board becomes the pending guess, shown with a Confirm button. Once confirmed it is locked |
| Reveal (rank, loss, classification, score) | Reveal card with the best move's arrow, and its shadow piece when the guess was not accepted |
| `LessonTabs` (Result, Explanation), "Read the explanation" | Reveal card → "Read the explanation" opens the **Explanation sheet** (`SOCRATIC_REVEAL`) |

## 6. Train (`#/train`)

| Web element (`TrainPage`, `DeckPanel`) | Android |
| --- | --- |
| Due card, "find the best move" | **Card** section: prompt, guess on the board, then Grade |
| Result and next due date | Result card after grading, with engine lines shown only after grading, and **Next card** |
| "Read the explanation" | Opens the **Explanation sheet** (`WHY_MISTAKE`) |
| Card list, "Refresh deck" | **Due list** section, where tapping a card opens it. ⋮ → "Refresh deck" |
| "Your patterns": mistakes by theme and by phase, "Your recurring pattern" | **Patterns** section: bars by theme and by phase, and the recurring-pattern line |
| Card FEN | **FEN** section (copy) |
| Socratic practice on a card | ⋮ → "Practise this card with hints" opens **Learn** with `cardId` |

## 7. Settings (`#/settings`), Import, Status, Help

| Web | Android |
| --- | --- |
| `SettingsPage` and `SettingsPanel` → "Analysis and learning" (level, depth, MultiPV, review depth) | Settings → **Analysis and learning**. Sliders and chips, with values clamped to the web ranges. Review depth stops at 16 unless `Feature.DEEP_REVIEW` is on. Adds the phone key **Quick review** |
| (phone keys, SPEC-ANDROID 3.7) | Settings → **Engine**: engine version and state, **Threads** 1–4, **Hash** 16/32/64/128 MB. Settings → Narration: **Unload the model after** 1/5/10/30 min | `SettingsScreen` |
| → "Board and appearance", "Board display" | Settings → **Appearance** (theme mode) and **Board** (colours, piece size, coordinates, orientation, best-move arrow, animation, sounds) |
| → "Human play · lc0 / Maia" | Settings → **Human play** (rating), shown only when `Feature.HUMAN_MOVES` is on |
| → "Local narration" | Settings → **Narration** (mode) and the link **Narrator models** |
| "Discard edits", "Retry settings" | Not needed: Android settings apply immediately (with clamping). There is a "Reset to defaults" action |
| `NarratorModels` (Installed, delete with confirmation, Curated catalog with licence acceptance and Download, pause/resume/cancel, Install from Hugging Face with List GGUF files, Import local GGUF) | **Narrator models**, pushed from Settings (`settings/models`), backed by `ModelStore`. Installed cards show the verification status (Verified, Unverified source, Changed), a RAM check line ("Needs 298 MB, 1900 MB available → OK"), **Accept licence** for LFM files, **Activate**, **Verify** and **Delete**. **Import GGUF…** uses the system file picker (SAF) and copies the file in. The catalog, Hugging Face and download controls only appear with `Feature.NETWORK`, which phone v1 leaves off (D6) |
| `StatusBar` → Keyboard shortcuts | **Help & gestures**, pushed (`settings/help`) |
| `ImportDialog` ("Import a game", source tabs PGN / Lichess / Chess.com / file, "Choose a game", close) | **Import dialog**: a full-screen dialog (`games/import`) opened by the Games **Import** FAB, the top-bar **+** action on Games, Analyze ⋮ → "Import game", or a share from another app. Phone v1 offers paste, **Choose file** and the share sheet. The Lichess and Chess.com sources appear only with `Feature.NETWORK`. Then a games picker and **Review** of the chosen game |
| `StatusBar` | **Status chip** in the top bar and the **Status sheet** (engine version, narrator state and the reason for template mode) |

**Keyboard shortcuts (`hooks/shortcuts.ts`) and their touch equivalents**

| Key | Web action | Android |
| --- | --- | --- |
| ← → | previous / next move | ◀ ▶ in the control bar, or swipe on the board (one ply) |
| ↑ / Home, ↓ / End | start / end | ⏮ ⏭ |
| A | best-move arrow | ⋮ → "Best-move arrow" (Analyze), and the Settings → Board switch |
| Space | play best | ⋮ → "Play best move" |
| F | flip | ⇅ Flip in the control bar |
| E | engine on/off | ⋮ → "Analysis on/off" |
| X | explain | Info button or the board badge |
| T | threat | ⋮ → "Threat arrow" or the Threats section |
| / | focus FEN | ⋮ → "Load FEN" |
| Esc | close, exit preview | system Back, or ✕ in the preview |

## 8. Play (new on Android, SPEC-ANDROID 4.2)

| Spec item | Android |
| --- | --- |
| Colour and strength | Setup, without a chip of its own: You play White, Black or Random (drawn at each start), and an **Opponent** drop-down (Stockfish Level 1–8 = Skill Level 0/4/8/12/14/16/18/19, Elo 1400/1700/2000/2400, Full strength, Maia 1100/1300/1500/1700/1900), stored as `Settings.playLevel` and `Settings.playSide` |
| Engine replies | `EngineAnalysis.bestMove(fen, PlayStrength, history)`: Stockfish with `go movetime` 300–1000 ms, or one evaluation of a Maia network |
| Takeback | Game section and ⋮ → "Take back" (your move and the engine's reply) |
| Hint | Game section and ⋮ → "Hint · 6": six for each game (`PlayHelp`). The first names what the best move is for and highlights where to look; a second on the same move leaves two squares to choose from. The phone's own Stockfish looks at depth 14 |
| (new on Android) Move | Game section and ⋮ → "Move · 3": three for each game. Shows the best move as an arrow, with one short sentence from Luna in the cloud, or one written by code (`MoveIdeas`) when she is offline or takes longer than 2.5 s. Asking again about the same position is free |
| (new on Android) Result screen | In front of the board after every game: won, lost or drawn, how it ended, and the number of moves. **Review**, **New game** (the choice of colour and opponent), "See the board" and "Ask Luna". A mate or a draw is seen on the board for 1.2 s first; the same position for the third time is a draw too. Back goes to the board. "Show the result" in the Game section comes back to it |
| "Review this game" | Starts by itself when the game ends (`AppContainer.openReview`: the settings' options, or the quick review without internet) and goes on during the next game. On the phone's own Stockfish the opponent's moves and hints go first. The result screen shows its progress, then both accuracies; **Review** opens it, finished or not |
| (new on Android) Kept games | From your first move on, the game is stored as PGN after every move, take back and resignation (Games → Local games). ⋮ → "Analyze this position" takes that PGN along |
| Board | Your colour at the bottom for the whole game. It never flips after a move |

## 9. Known gaps and follow-ups

- **Sounds:** the setting is stored but no audio is played yet. The sound assets have to be our own, and Lichess sounds are not allowed.
- **Two-pane layout at 600 dp and above** (SPEC-ANDROID §4.1): this build is phone-portrait first. Wide windows still use the stacked layout, with the board capped by height.
- **Diagnostics and About and licences screens** (SPEC-ANDROID §3.7, §2.2 item 8 with the GPLv3 source offer): these are planned as Settings sub-screens once the real engine reports its version, net hash and CPU features. Today the engine version shows in Settings → Engine and the Status sheet.
- **Narrator benchmark button** (SPEC-ANDROID §4.2 ModelManager): waits for the A8 benchmark.
- **Navigation library:** SPEC-ANDROID §3.8 suggests a hand-rolled sealed `Screen` state. This task asked for Navigation Compose, which is what it uses (no KSP or kapt, so no extra build heat).
- **Core contract:** the interfaces the screens use, and how each covers SPEC-ANDROID §2.1.1, are listed in `docs/CORE-CONTRACT.md`.
