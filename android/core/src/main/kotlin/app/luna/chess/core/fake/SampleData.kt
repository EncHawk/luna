package app.luna.chess.core.fake

import app.luna.chess.core.model.Side

/** Public-domain sample games so every screen has content before anything is imported. */
object SampleData {
    data class SampleGame(val id: String, val pgn: String, val side: Side?)

    val OPERA = SampleGame(
        "sample-opera",
        """
        [Event "Paris Opera"]
        [Site "Paris"]
        [Date "1858.??.??"]
        [White "Paul Morphy"]
        [Black "Duke Karl and Count Isouard"]
        [Result "1-0"]

        1. e4 e5 2. Nf3 d6 3. d4 Bg4 4. dxe5 Bxf3 5. Qxf3 dxe5 6. Bc4 Nf6 7. Qb3 Qe7
        8. Nc3 c6 9. Bg5 b5 10. Nxb5 cxb5 11. Bxb5+ Nbd7 12. O-O-O Rd8 13. Rxd7 Rxd7
        14. Rd1 Qe6 15. Bxd7+ Nxd7 16. Qb8+ Nxb8 17. Rd8# 1-0
        """.trimIndent(),
        null,
    )

    val IMMORTAL = SampleGame(
        "sample-immortal",
        """
        [Event "London casual game"]
        [Site "London"]
        [Date "1851.06.21"]
        [White "Adolf Anderssen"]
        [Black "Lionel Kieseritzky"]
        [Result "1-0"]

        1. e4 e5 2. f4 exf4 3. Bc4 Qh4+ 4. Kf1 b5 5. Bxb5 Nf6 6. Nf3 Qh6 7. d3 Nh5
        8. Nh4 Qg5 9. Nf5 c6 10. g4 Nf6 11. Rg1 cxb5 12. h4 Qg6 13. h5 Qg5 14. Qf3 Ng8
        15. Bxf4 Qf6 16. Nc3 Bc5 17. Nd5 Qxb2 18. Bd6 Bxg1 19. e5 Qxa1+ 20. Ke2 Na6
        21. Nxg7+ Kd8 22. Qf6+ Nxf6 23. Be7# 1-0
        """.trimIndent(),
        null,
    )

    /** A short learner game (you have Black) with a classic early blunder, for review and the deck. */
    val LEARNER = SampleGame(
        "sample-learner",
        """
        [Event "Casual blitz"]
        [White "Opponent"]
        [Black "You"]
        [WhiteElo "1320"]
        [BlackElo "1290"]
        [Result "1-0"]

        1. e4 e5 2. Bc4 Nc6 3. Qh5 Nf6 4. Qxf7# 1-0
        """.trimIndent(),
        Side.BLACK,
    )

    val GAMES = listOf(LEARNER, OPERA, IMMORTAL)

    /** Deck seed positions: (fen, label). Answers are computed by the fake engine. */
    val DECK_POSITIONS = listOf(
        "r1bqkbnr/pppp1ppp/2n5/4p2Q/2B1P3/8/PPPP1PPP/RNB1K1NR b KQkq - 3 3" to "Casual blitz, move 3",
        "rnbqkb1r/pppp1ppp/5n2/4p3/4P3/5N2/PPPP1PPP/RNBQKB1R w KQkq - 2 3" to "Petrov structure, move 3",
        "r1bqkb1r/pppp1ppp/2n2n2/4p2Q/2B1P3/8/PPPP1PPP/RNB1K1NR w KQkq - 4 4" to "Casual blitz, move 4",
        "6k1/5ppp/8/8/8/8/5PPP/3R2K1 w - - 0 1" to "Back-rank drill",
    )
}
