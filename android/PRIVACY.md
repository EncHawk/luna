# Knightly privacy policy

Effective 2 January 2027, for the Knightly Android app (`app.luna.chess`).

Knightly has no accounts and no ads. It uses Google Analytics for Firebase to count how the app is used, described below. It never asks for your name, email address, location, contacts or a password.

## What stays on your phone

Your games, reviews, puzzles, openings, settings and the Lichess or Chess.com usernames you enter are stored on your phone. If you use Android's backup, Google keeps a copy of them in your own Google account, under Google's terms.

## What leaves your phone, and why

| What | Goes to | Why |
| --- | --- | --- |
| The username you enter | Lichess or Chess.com, whichever you chose | To get that player's public games. Knightly reads only what is public. While you follow a player, it asks again about every hour. |
| Chess positions, with the search depth and number of lines | Knightly's server | Stockfish calculates there when a game is reviewed or you use the Analyze tab online. The review of a game you play in Knightly starts by itself when the game ends. |
| Your questions to Luna, the conversation so far, the position, engine facts about it, and the rating you chose in Settings | Knightly's server | Luna, an AI model, writes the answers there when you are online. |
| When you tap Move in a game: facts about the position and its best move | Knightly's server | Luna writes the short reason there when you are online. Hints are worked out on your phone. |
| An answer you report, the question before it, the position, the reason and the app's version | Knightly's server | Only when you tap Report and Send. The developer reads reports to stop bad answers. |
| Statistics about using the app: when it is first opened, opened, updated or removed and for how long it is used, with the kind of phone, Android and app version, language, approximate location (from a shortened internet address) and a random number for this installation | Google (Firebase) | To see how many people use Knightly, and on which phones. Never your usernames, games, positions or questions. |
| A request for Luna's model file | Hugging Face | Only if you choose to download the model for use without internet. |

As with any internet connection, these services see your internet address. Knightly does not store it or connect it to what you ask.

Everything is sent encrypted (HTTPS). Knightly's server runs at [Modal](https://modal.com), which processes the data for Knightly and nobody else. Google handles the statistics under [its own terms](https://firebase.google.com/support/privacy). Knightly does not read your phone's advertising ID and has turned off the use of the statistics for personalised ads. Your data is never sold, shared for advertising, or used to train a model.

## How long it is kept

- **Questions and answers:** Knightly does not store them on its server. They are used to write the answer.
- **Positions:** Stockfish's result for a position is kept so that nobody has to wait for the same search twice. It holds the position and the engine's lines, nothing about who asked, and is deleted after 7 days without use.
- **Reports:** kept until they have been dealt with, at most 12 months. They hold nothing that says who sent them, unless you wrote it in your question.
- **Statistics:** Google deletes what belongs to a single installation after at most 14 months. Totals, such as the number of users in a month, stay.

## Your choices

- Without internet, Stockfish works on your phone, and so does Luna if you downloaded its model. Then no positions or questions are sent.
- Remove a followed player in Train → Players, and Knightly stops asking for that player's games.
- Deleting the app, or clearing its storage in Android's settings, deletes everything it kept on the phone, also the random number for the statistics; a new installation gets a new one. A copy in your Android backup is managed in your Google account.

## Children

Knightly is not directed at children under 13.

## Changes and contact

A new version of this policy comes with the app version it belongs to, and the date above changes. Questions, or a request about a report you sent: use the developer's email address on Knightly's Google Play page, or [open an issue](https://github.com/EncHawk/luna/issues) (issues are public, so leave out anything private).
