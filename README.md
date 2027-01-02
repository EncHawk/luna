# Luna : The Talking Stockfish

<p align="center">
  <a href="https://huggingface.co/D-Leap07/Luna"><img alt="Model on Hugging Face" src="https://img.shields.io/badge/%F0%9F%A4%97%20Model-D--Leap07%2FLuna-ffcc4d?style=for-the-badge"></a>
  <a href="https://huggingface.co/datasets/D-Leap07/Luna-Dataset"><img alt="Dataset on Hugging Face" src="https://img.shields.io/badge/%F0%9F%A4%97%20Dataset-Luna--Dataset-ffcc4d?style=for-the-badge"></a>
  <img alt="Runs locally" src="https://img.shields.io/badge/100%25-local-8f7dff?style=for-the-badge">
  <img alt="Bun and TypeScript" src="https://img.shields.io/badge/Bun%20%2B%20TypeScript-0a0f1f?style=for-the-badge&logo=bun&logoColor=white">
</p>

<h3 align="center">Stop memorizing best moves. Start understanding them.</h3>

**Luna is the chess workspace that explains your games like a grandmaster coach sitting beside you.** It turns world-class engine analysis into clear, honest explanations, pitched at your rating. Analyze any position, review every game you play, build an opening repertoire, and drill your own mistakes until they are gone. It all runs on your own machine: no account, no subscription, no cloud.

---

## ✨ Why players love Luna

<table>
<tr>
<td width="50%" valign="top">

### 🧠 Explanations, not just evaluations
Every engine can give you "+1.4". Luna tells you *why*. It names the fork, the pin or the back-rank weakness, walks through the line that proves it, and shows the tempting move that fails. Every claim is checked against the engine's evidence before you see it.

</td>
<td width="50%" valign="top">

### 📈 Built for your level
Luna knows the difference between the best move and the move players at your rating actually play. It warns you about the popular blunder, and it tells you when the winning idea is one most players miss.

</td>
</tr>
<tr>
<td valign="top">

### 🔍 Review every game you play
Import from **Lichess**, **chess.com** or any PGN. Watch the review fill in live: every move classified, accuracy for both sides, an evaluation graph, and a one-click explanation for any move.

</td>
<td valign="top">

### 🃏 Turn mistakes into muscle memory
Your blunders become a personal **spaced-repetition deck**. Guess-the-move training with hints makes you find the right idea yourself before Luna reveals the answer.

</td>
</tr>
<tr>
<td valign="top">

### 📚 Opening prep, done right
**Prep Studio** gives you studies, chapters and full variation trees, 3,865 named opening lines, your own White and Black repertoires, budgeted engine exploration, and an Insights panel that spots critical moments and opponent surprises.

</td>
<td valign="top">

### 🔒 Private by design
Your games, your analysis and your notes never leave your computer. Luna runs entirely locally, and it is fast and keyboard-first, with light and dark themes.

</td>
</tr>
</table>

## ⚙️ How it works

<p align="center">
  <img src="docs/assets/how-it-works.svg" alt="Your position goes to the engines, their findings become verified facts, and Luna explains them" width="100%">
</p>

Luna never guesses at chess. **Stockfish** supplies the truth, a **human-move model** supplies how real players think at your rating, and Luna turns that evidence into coaching you can actually use.

## 🌙 Meet the Luna model

Luna's coaching voice is available as an open model and dataset on Hugging Face:

| On Hugging Face | What you get |
|---|---|
| 🤗 **[D-Leap07/Luna](https://huggingface.co/D-Leap07/Luna)** | The Luna coaching model, built on Gemma 4 E4B. It runs on a laptop as a single 5.3 GB GGUF, with no GPU required, and **92.7%** of its explanations on unseen positions pass strict fact verification. |
| 🤗 **[D-Leap07/Luna-Dataset](https://huggingface.co/datasets/D-Leap07/Luna-Dataset)** | 1,806 real positions with deep engine analysis and fact-verified, rating-aware explanations, covering 47 tactical and endgame motifs from 1100 to 2400. |

<table>
<tr>
<td width="42%" valign="top">
<img src="docs/assets/luna-example.gif" alt="White to move: Ne8+ forks the king and queen" width="100%">
<p align="center"><sub><b>White to move</b> · explained for a 1100 player · <a href="https://lichess.org/analysis/r1b3nr/ppqp2k1/3Npbpp/4n3/2BpP2P/8/PPP2PP1/R1BQK2R_w_KQ_-_6_13">open on Lichess</a></sub></p>
</td>
<td valign="top">

> White's knight on d6 is attacked and undefended, and Black's queen on c7 attacks the bishop on c4, so White needs a forcing move. **Ne8+** is the only good move: it checks the king on g7 and attacks the queen on c7 at the same time. After Kf7 Nxc7 wins the queen, and the knight on c7 is safe. Most players at this level find Ne8+, while Qxd4 and Nb5 are weaker. f4 leaves Black winning.

The **Luna model**, explaining a position it had never seen before.

</td>
</tr>
</table>

## 🚀 Get started in a minute

You need **[Bun](https://bun.sh) 1.3.3 or newer**. For analysis, install **Stockfish** too (on macOS, `brew install stockfish`).

On Apple silicon, a build from source reached the same depth about 3× faster than Homebrew's in our test. With a [Stockfish checkout](https://github.com/official-stockfish/Stockfish) at the commit in `android/engine/stockfish.properties`, run `sh scripts/build-stockfish.sh <checkout>` and set `STOCKFISH_PATH=./data/bin/stockfish` in `.env`.

```sh
git clone https://github.com/EncHawk/luna.git
cd luna
bun install
cp .env.example .env
bun run start
```

Open **http://127.0.0.1:3000** and paste a FEN, import a game, or just start playing.

**Talk to Luna.** The **Insights** tab streams the Luna model's read of the position, and you can ask it follow-up questions in plain English. Every move Luna names opens a mini-board on hover. To set it up, install [Ollama](https://ollama.com) and add the model once:

```sh
hf download D-Leap07/Luna luna-gemma4-insights-E4B-Q4_K_M.gguf --local-dir models
ollama create luna -f models/luna.Modelfile
```

Want human-move predictions as well? Add [lc0](https://github.com/LeelaChessZero/lc0) and the original [Maia](https://github.com/CSSLab/maia-chess) weights. The [development guide](docs/DEVELOPMENT.md) covers every engine, setting and option.

## ⌨️ Made for the keyboard

| Key | Action |
|---|---|
| ← / → | Step through moves or engine lines; at the end of a line, → plays Stockfish's best move for the side to move (Analyze, Review, Openings, and practice positions once the answer is shown) |
| Space | Play the engine's best move |
| X | Explain the current position or move |
| T | Show the opponent's threat |
| F | Flip the board |
| / | Jump to the FEN box |
| Esc | Cancel or close |

## 📖 Learn more

- [Development guide](docs/DEVELOPMENT.md): setup, engines, configuration and architecture
- [Prep Studio](docs/PREP-STUDIO.md): opening preparation in depth
- [Specification](SPEC.md): API and design rules

## 🙏 Built on the shoulders of giants

[Stockfish](https://stockfishchess.org) · [Maia Chess](https://maiachess.com) · [lc0](https://lczero.org) · [Lichess](https://lichess.org) open data and [chess-openings](https://github.com/lichess-org/chess-openings) (CC0) · [Gemma](https://ai.google.dev/gemma) · [chessops](https://github.com/niklasf/chessops)

<p align="center"><sub>Made with ♞ and late nights. If Luna helped your game, give it a ⭐</sub></p>
