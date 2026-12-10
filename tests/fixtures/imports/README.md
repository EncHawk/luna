Recorded on 2026-12-09 via HTTPS, with User-Agent
`TalkingStockfish/0.1 (+https://github.com/EncHawk/luna)`:

- `lichess.pgn`: response (trailing blank lines normalized) to `https://lichess.org/api/games/user/DrNykterstein?max=2`.
- `chesscom.json`: first two game objects, unchanged, from `https://api.chess.com/pub/player/hikaru/games/2026/01`. The full monthly archive has more than the app's 50-game limit and is not checked in.

These are famous players' public games. Tests read these files and never call either service.
The first game in `lichess.pgn` is the 40-move acceptance fixture; the fake UCI engine supplies synthetic scores.
