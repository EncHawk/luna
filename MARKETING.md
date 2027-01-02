# Knightly: what the app does

A reference for anyone writing about Knightly. It describes the Android app, version 0.9.5, as of 2 January 2027. Everything here is in the app today. If something isn't in this file, please ask before you write it.

## In one line

Knightly turns the mistakes in your own chess games into puzzles, and has a coach you can ask why.

## In a paragraph

You already play on Lichess or Chess.com. Give Knightly your username and it reads your public games, finds the moves that cost you, and gives them back to you as puzzles. Stockfish does the analysis. Luna, an AI coach inside the app, answers questions about a position in words. You can also play, analyze and work on your openings.

## Names

- **Knightly** is the app. In the app, Knightly is also the talking knight who shows you around on first launch.
- **Luna** is the AI coach inside it. In the app, Luna is "it".
- **Knightly: Luna Chess Coach** is the name prepared for Google Play. Two other chess apps there are already called Knightly, so use the full name when people need to find it.

## Status

- Android only: Android 11 or newer, on a 64-bit ARM phone. There is no iPhone version.
- It is **not on Google Play yet**. Don't give a launch date or a download link until the developer gives you one.
- It is new. There are no download numbers, ratings or user quotes to use.
- Free. No ads, no account, nothing to buy in the app.
- The app is in English.

## Who it's for

People who play online, look at a lost game, see "blunder" next to a move, and still don't know what they should take from it. You need to know how the pieces move; the app doesn't teach the rules.

## What it does

### Puzzles from your own games

- Follow one or more public Lichess or Chess.com usernames. No password.
- Up to 12 puzzles a day, each a position where you went wrong in a real game.
- After you answer, it shows what you played in the game.
- Miss one and the right move appears on the board: an arrow, and a shadow of the piece where it should have gone.
- What you miss comes back soon. What you solve comes back later.
- Up to three hints per puzzle, a daily streak, and a list of your weakest themes.
- It looks for new games about every hour, also with the app closed. Android can delay that to save battery.
- A notification tells you when there are new puzzles, if you allow it.

### Game review

- Stockfish goes through the game move by move: accuracy for both sides, a graph, and the critical moments with the better move shown on the board.
- While the full review runs, one tap gives you a quick, rougher one to read. The full one goes on and tells you when it is ready.
- Bring in games by username, Lichess game link, pasted PGN or PGN file, or by sharing one from another app.
- From a mistake you can ask Luna about it, or try to find the better move yourself.
- One tap turns the mistakes of a reviewed game into puzzles.

### Luna, the coach

- Ask about the position on the board: "What's the plan here?", "What is threatened?", or your own question.
- Tap a move Luna names to see it on a small board.
- You can set your rating, so Luna knows who it is talking to.
- The app compares the moves in an answer with the engine and marks what it couldn't verify.
- Luna can still be wrong, and an answer can be reported from the chat.

### Play

- Stockfish at eight levels, at a chosen rating (1400, 1700, 2000 or 2400), or at full strength.
- Maia at five ratings from 1100 to 1900. Maia learned from people's games, so it plays more like a person, mistakes included.
- In each game, six hints that say what to look for, and three times the best move with a short reason. Take-backs too. Games have no clock.
- Play White, Black or a colour drawn at random.
- Every game you play is kept under Games → Local games, also when you leave it unfinished.
- Every game ends with a result screen: won, lost or drawn, and how. Stockfish starts to review the game by itself, whoever you played, and goes on while you play the next one.

### Analyze

- Move the pieces for both sides, or load a position or a game.
- See Stockfish's best lines and what the opponent threatens. Add notes and side lines.

### Openings

- 28 openings to start from, and a search by name or ECO code.
- Build your own chapters with moves and notes, or import a PGN.
- "Weak spots" shows where your openings go wrong, in practice and in your own games.

### On the board

Next to each player you see which pieces they are ahead by, and by how many points: a small queen and "+9", for example.

### Look and feel

Twelve board colours, light and dark mode, and four sets of move sounds.

## Online and offline

| | With internet | Without internet |
| --- | --- | --- |
| Play, puzzles you already have, openings | On the phone | On the phone |
| Game review and Analyze | On Knightly's server | On the phone: a quick review first, a full one if you ask for it, which takes much longer |
| Luna | On Knightly's server | Only if you downloaded its model: 5.3 GB, on a phone with at least 6 GB of memory |
| Getting new games | Yes | No |

So "works offline" needs its second half: Luna doesn't, unless you download it.

## Privacy, in plain words

- No account, no ads.
- Google Analytics for Firebase counts how the app is used: opens, time, kind of phone, rough region. Never usernames, games or questions.
- Games, puzzles and settings are stored on the phone.
- Online, the positions you analyze and your questions to Luna go to Knightly's server to be answered. Questions and answers aren't stored there, unless you report an answer.
- Usernames go only to Lichess or Chess.com, to fetch public games.

The full version is [android/PRIVACY.md](android/PRIVACY.md). If the two ever differ, that one is right.

## How to sound

Like a chess friend, not a launch campaign. Short sentences and ordinary words. Start from a moment people know, then say what the app does about it. A little humour about blunders is fine, as long as nobody is made to feel stupid.

Lines that fit:

- "You missed it once. Find it this time."
- "Your own mistakes, back as puzzles."
- "The engine says it's a blunder. Ask Luna why."
- "Maia plays like people do, mistakes and all."

A short post could read:

> I kept losing to the same kind of move and never noticed, because I'd look at the review and close it. Knightly keeps those positions and asks me again a few days later.

That is an example of the tone. Don't publish it, or anything like it, as a real person's experience.

## Please don't say

| Don't | Because |
| --- | --- |
| "You'll gain rating" or "improve fast" | Nobody has measured it |
| "Luna is always right", "grandmaster-level", "verified answers" | Luna makes mistakes, also about which side a piece belongs to |
| "Replaces a coach" | It doesn't |
| "Everything stays on your phone" or "100% local" | Online, reviews, analysis and Luna use a server |
| "Fully offline" | See the table above |
| "Instant" analysis, or any speed | It depends on the game, the settings and the connection |
| "Official", "partner of", or the logos of Lichess, Chess.com, Stockfish or Maia | Knightly isn't connected with any of them. Naming them to explain what the app does is fine |
| "No tracking" or "no analytics" | From 0.9.3 the app has usage statistics |
| "Unlimited" or "free forever" | It is free now. That is all we can say |
| Anything about coming features | This file lists what exists |

The [README](README.md) in this folder is about **Luna for the computer**, a separate version that runs on your own machine. Its claims, such as "100% local" and the 92.7% figure, are not about the Android app. Don't mix them.

## Pictures and store texts

- Screenshots: [android/play/pictures](android/play/pictures). They show a sample game, not a real player's.
- Icon: [android/play/icon-512.png](android/play/icon-512.png)
- Banner: [android/play/feature-1024x500.png](android/play/feature-1024x500.png)
- Google Play texts: [android/play/listing.md](android/play/listing.md)

## Credit

Knightly is free software under the GPL, version 3. It is built on other people's work: Stockfish, Maia, llama.cpp, Google's Gemma (Luna's model is based on it) and the Lichess opening names. Mention them when there is room.
