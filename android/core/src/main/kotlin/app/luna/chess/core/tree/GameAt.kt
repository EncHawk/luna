package app.luna.chess.core.tree

import app.luna.chess.core.model.Side

/** A game as PGN, and the place in it that is meant: [at] is the moves to there in UCI, separated by spaces. [bottom] is the side it is seen from. */
data class GameAt(val pgn: String, val at: String, val bottom: Side)

/** This game at [id]; [pgn] is this tree written out. */
fun MoveTree.gameAt(id: Int, pgn: String, bottom: Side): GameAt = GameAt(pgn, path(id).joinToString(" ") { node(it).uci }, bottom)

/** The move that [GameAt.at] leads to, or null when this tree does not have all of them. */
fun MoveTree.find(at: String): Int? =
    at.split(' ').filter { it.isNotEmpty() }.fold(MoveTree.ROOT as Int?) { id, uci -> id?.let { child(it, uci) } }
