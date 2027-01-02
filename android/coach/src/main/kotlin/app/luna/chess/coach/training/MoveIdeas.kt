package app.luna.chess.coach.training

import app.luna.chess.coach.Constants
import app.luna.chess.coach.WinProb
import app.luna.chess.coach.analysis.AnalysisResult
import app.luna.chess.coach.analysis.ProbeResult
import app.luna.chess.coach.chess.Attacks
import app.luna.chess.coach.chess.LocatedPiece
import app.luna.chess.coach.chess.Move
import app.luna.chess.coach.chess.MoveFlag
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.chess.See
import app.luna.chess.coach.chess.materialAlongPv
import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.facts.Fact
import app.luna.chess.coach.facts.FactCommon
import app.luna.chess.coach.facts.discoveredByMove
import app.luna.chess.coach.facts.hangingFacts
import app.luna.chess.coach.facts.lineFacts
import app.luna.chess.coach.facts.moveTactics
import app.luna.chess.coach.facts.phase
import app.luna.chess.coach.facts.structureFacts

/**
 * One thing the best move does. [hint] points at it without naming the move, [squares] is where to look, and [does]
 * finishes the sentence "Nf3 …". [about] is the square it is about: two ideas about one square say the same thing twice.
 */
data class MoveIdea(val hint: String, val squares: List<String>, val does: String, val about: String? = null)

/**
 * What the engine's best move is for, read off the board before and after it, most important first. This is what a
 * hint in Play says; there is always at least one idea. [threat] is what the opponent would play if it were their
 * turn. Finding it takes another search, so it is only worth asking for when nothing else [speaks] for the move.
 */
class MoveIdeas(private val position: Position, private val analysis: AnalysisResult, private val threat: ProbeResult? = null) {
    private val line = requireNotNull(analysis.lines.firstOrNull()) { "No engine line for this position" }
    val best: Move = line.move
    private val me = position.turn
    private val before = position.pieces()
    private val after = position.play(best.uci)
    private val board = after.pieces()
    private val mover = before.first { it.square == best.from }
    private val moved = board.first { it.square == best.to }
    private val safe = MoveFlag.CASTLE in best.flags || See.captureGains(board, best.to).none { it.gain > 0 }

    private val found: List<MoveIdea> = buildList {
        mate()?.let { add(it); return@buildList }
        check()?.let(::add)
        stopsMate()?.let(::add)
        promotion()?.let(::add)
        takes()?.let(::add)
        sacrifice()?.let(::add)
        fork()?.let(::add)
        rescue()?.let(::add)
        castle()?.let(::add)
        combination()?.let(::add)
        pin()?.let(::add)
        unpin()?.let(::add)
        discovery()?.let(::add)
        trade()?.let(::add)
        givesCheck()?.let(::add)
        attack()?.let(::add)
        passedPawn()?.let(::add)
        activity()?.let(::add)
        develop()?.let(::add)
        centre()?.let(::add)
        opensBishop()?.let(::add)
        room()?.let(::add)
        kingWalk()?.let(::add)
        loosePawn()?.let(::add)
        stopsThreat()?.let(::add)
    }

    /** False when only a general remark is left. */
    val speaks: Boolean get() = found.isNotEmpty()

    val all: List<MoveIdea> = found.ifEmpty { listOf(onlyMove() ?: quiet()) }.fold(emptyList()) { kept, idea ->
        if (idea.about != null && kept.any { it.about == idea.about }) kept else kept + idea
    }

    /** The idea, and where to look. */
    fun first(): SquaresHint = all.first().let { SquaresHint(it.hint, it.squares) }

    /** The piece, and two squares of which one is right. */
    fun second(): SquaresHint {
        val piece = "Your ${name(mover.type)} on ${best.from}"
        if (MoveFlag.CASTLE in best.flags) return SquaresHint("Your king wants to castle.", listOf(best.from))
        val others = position.legalMoves().filter { it.from == best.from && it.to != best.to }
        val ranked = analysis.lines.map { it.move.uci }
        val decoy = others.minWithOrNull(compareBy({ ranked.indexOf(it.uci).let { i -> if (i < 0) 99 else i } }, { if (position.see(it) >= 0) 0 else 1 }, { Attacks.distance(it.to, best.to) }, { it.to }))
            ?: return SquaresHint("$piece has only one move, and it is the right one.", listOf(best.from))
        val (a, b) = listOf(best.to, decoy.to).sorted()
        return SquaresHint("$piece makes the move. It goes to $a or $b.", listOf(best.from, a, b))
    }

    /** One sentence about the move, from at most two ideas. */
    fun reason(): String = "${best.san} ${does()}."
    fun does(): String = all.take(2).joinToString(" and ") { it.does }

    private fun name(type: String) = NAMES.getValue(type)
    private fun worth(type: String) = if (type == "k") 1000 else Constants.PIECE_VALUES.getValue(type)
    private fun typeAt(square: String, pieces: List<LocatedPiece> = before) = pieces.first { it.square == square }.type

    private fun mate(): MoveIdea? {
        if (MoveFlag.MATE in best.flags) return MoveIdea("There is checkmate in one. Look at every check.", emptyList(), "is checkmate")
        val n = line.score.mate?.let { if (me == Color.WHITE) it else -it } ?: return null
        if (n !in 1..6) return null
        val start = if (MoveFlag.CHECK in best.flags) "It starts with a check" else "It starts with a quiet move"
        return MoveIdea("You can force checkmate in $n. $start.", listOf(best.from), "forces checkmate in $n")
    }

    private fun check(): MoveIdea? {
        if (!position.status().check) return null
        val king = before.first { it.type == "k" && it.color == me }.square
        val attackers = position.attackers(king, me.opposite)
        return when {
            best.to in attackers -> MoveIdea("You are in check. The piece giving check can be taken.", attackers, "takes the ${name(typeAt(best.to))} that gives check", best.to)
            best.from == king -> MoveIdea("You are in check. Your king has to walk.", listOf(king), "walks out of the check")
            else -> MoveIdea("You are in check. Put a piece in the way.", listOf(king) + attackers, "blocks the check")
        }
    }

    private fun stopsMate(): MoveIdea? {
        if (position.status().check) return null
        val threat = FactCommon.forTurn(position, me.opposite)?.legalMoves()?.firstOrNull { MoveFlag.MATE in it.flags } ?: return null
        if (after.legalMoves().any { MoveFlag.MATE in it.flags }) return null
        return MoveIdea("Careful: your opponent threatens checkmate on ${threat.to}.", listOf(threat.from, threat.to), "stops checkmate on ${threat.to}", threat.to)
    }

    private fun promotion(): MoveIdea? = best.promotion?.let {
        MoveIdea("One of your pawns can become a ${name(it)}.", listOf(best.from), "makes a new ${name(it)}")
    }

    /** Never "wins": it may be taking back, which a single position does not show. */
    private fun takes(): MoveIdea? {
        val victim = best.captured ?: return null
        val gain = position.see(best)
        if (gain <= 0 || best.promotion != null) return null
        val what = name(victim)
        if (MoveFlag.EN_PASSANT in best.flags) return MoveIdea("You can take a pawn en passant.", listOf(best.from), "takes a pawn en passant")
        return if (gain >= worth(victim)) MoveIdea("Their $what on ${best.to} can be taken. Which piece should do it?", listOf(best.to), "takes the $what on ${best.to}", best.to)
        else MoveIdea("You can win material on ${best.to}. Count who attacks it and who defends it.", listOf(best.to), "wins material on ${best.to}", best.to)
    }

    /** More given than taken, and the engine still likes it. */
    private fun sacrifice(): MoveIdea? {
        if (MoveFlag.CASTLE in best.flags || best.promotion != null || position.see(best) > -2 || WinProb.forSide(line.score, me).winPct < 50) return null
        val what = name(mover.type)
        return MoveIdea("A sacrifice works here. Look at your $what on ${best.from}.", listOf(best.from), "is a sacrifice that works")
    }

    private fun fork(): MoveIdea? {
        val fork = moveTactics(position).firstOrNull { it.type == "fork" && it.side == me && (it.data["move"] as Move).uci == best.uci } ?: return null
        @Suppress("UNCHECKED_CAST")
        val types = (fork.data["targets"] as List<String>).map { typeAt(it, board) }.sortedByDescending(::worth).take(2)
        if (types.all { it == "p" }) return null
        val targets = if (types[0] == types[1]) "two ${name(types[0])}s" else "the ${name(types[0])} and a ${name(types[1])}".replace("a queen", "the queen")
        return MoveIdea("Your ${name(mover.type)} can fork: it attacks $targets at once.", listOf(best.from), "forks $targets")
    }

    /** Your most valuable piece that the opponent would win, if the move settles that. */
    private fun rescue(): MoveIdea? {
        fun loses(p: Position) = hangingFacts(p).filter { it.side == me && (it.data["seeGain"] as Int) > 0 }
        val still = loses(after).map { it.squares[0] }
        val danger = loses(position).maxByOrNull { it.data["seeGain"] as Int } ?: return null
        val square = danger.squares[0]
        val what = name(danger.data["piece"] as String)
        if ((if (square == best.from) best.to else square) in still || best.captured != null && square == best.from) return null
        return if (square == best.from) MoveIdea("Your $what on $square is in danger and has to move.", listOf(square), "takes your $what out of danger", square)
        else MoveIdea("Your $what on $square is in danger. Protect it or block the attack.", listOf(square), "keeps your $what on $square safe", square)
    }

    /** Material won by force a few moves later, when nothing on the board shows it yet. */
    private fun combination(): MoveIdea? {
        if (takes() != null || fork() != null || sacrifice() != null) return null
        val balance = materialAlongPv(position, line.pvUci.take(6))
        val last = balance.getOrNull((balance.size / 2) * 2 - 1) ?: return null
        val gain = (last - position.material().balance) * (if (me == Color.WHITE) 1 else -1)
        if (gain < 2) return null
        return MoveIdea("There is a combination that wins material. Start from your ${name(mover.type)} on ${best.from}.", listOf(best.from), "starts a combination that wins material")
    }

    private fun lineFact(position: Position, side: Color) = lineFacts(position).filter { it.side == side }
    private fun Fact.ends() = squares[1] to squares[2]

    private fun pin(): MoveIdea? {
        if (!safe) return null
        val old = lineFact(position, me).filter { it.squares[0] == best.from }.map { it.type to it.ends() }
        val new = lineFact(after, me).firstOrNull { it.squares[0] == best.to && it.type to it.ends() !in old && typeAt(it.squares[1], board) != "p" && typeAt(it.squares[2], board) != "p" } ?: return null
        val front = name(typeAt(new.squares[1], board))
        val back = name(typeAt(new.squares[2], board))
        val piece = name(mover.type)
        return if (new.type == "pin") MoveIdea("Your $piece can pin a $front to the $back behind it.", listOf(best.from), "pins the $front to the $back", new.squares[1])
        else MoveIdea("Your $piece can skewer a $front: when it moves, the $back behind it falls.", listOf(best.from), "skewers the $front and the $back", new.squares[1])
    }

    private fun unpin(): MoveIdea? {
        val pins = { p: Position -> lineFact(p, me.opposite).filter { it.type == "pin" } }
        val pin = pins(position).firstOrNull { typeAt(it.squares[1]) != "p" && typeAt(it.squares[2]) in "kq" } ?: return null
        if (pin.squares[1] == best.from || pins(after).any { it.squares[1] == pin.squares[1] }) return null
        val what = name(typeAt(pin.squares[1]))
        return MoveIdea("Your $what on ${pin.squares[1]} is pinned. Free it.", listOf(pin.squares[1], pin.squares[0]), "breaks the pin on your $what")
    }

    private fun discovery(): MoveIdea? {
        for (fact in discoveredByMove(position, best)) {
            val slider = typeAt(fact.data["slider"] as String, board)
            val target = typeAt(fact.data["target"] as String, board)
            if (target == "p" || worth(target) <= worth(slider) && after.defenders(fact.data["target"] as String).isNotEmpty()) continue
            return MoveIdea("Your ${name(slider)} on ${fact.data["slider"]} is blocked by your own ${name(mover.type)}. Open its line.",
                listOf(fact.data["slider"] as String, best.from), "opens your ${name(slider)}'s attack on the ${name(target)}")
        }
        return null
    }

    private fun castle(): MoveIdea? = if (MoveFlag.CASTLE !in best.flags) null else
        MoveIdea("Your king is still in the middle. Get it to safety.", listOf(best.from), "gets your king safe")

    private fun trade(): MoveIdea? {
        val victim = best.captured ?: return null
        if (position.see(best) != 0 || after.attackers(best.to, me.opposite).isEmpty()) return null
        val mine = name(mover.type)
        val theirs = name(victim)
        return MoveIdea("There is a good trade for your $mine on ${best.from}.", listOf(best.from), if (mine == theirs) "trades ${mine}s" else "trades your $mine for a $theirs")
    }

    private fun givesCheck(): MoveIdea? = if (MoveFlag.CHECK !in best.flags) null else
        MoveIdea("There is a strong check with your ${name(mover.type)}.", listOf(best.from), "gives check")

    private fun attack(): MoveIdea? {
        if (!safe || MoveFlag.CASTLE in best.flags) return null
        val target = board.filter { p ->
            p.color != me && p.type !in "kp" && Attacks.attacks(board, best.to, p.square) && !Attacks.attacks(before, best.from, p.square) &&
                (worth(p.type) > worth(moved.type) || after.defenders(p.square).isEmpty())
        }.maxByOrNull { worth(it.type) } ?: return null
        val what = name(target.type)
        return MoveIdea("Their $what on ${target.square} can be attacked. Gain time by chasing it.", listOf(target.square), "attacks the $what on ${target.square}", target.square)
    }

    private fun passedPawn(): MoveIdea? {
        if (mover.type != "p") return null
        fun passed(p: Position) = structureFacts(p).filter { it.side == me && it.data["type"] == "passed" }.flatMap { it.squares }
        return when {
            best.to !in passed(after) -> null
            best.from in passed(position) -> MoveIdea("No enemy pawn can stop your pawn on ${best.from}. Use that.", listOf(best.from), "pushes your passed pawn")
            else -> MoveIdea("You can make a passed pawn: one that no enemy pawn can stop.", listOf(best.from), "makes a passed pawn")
        }
    }

    private fun activity(): MoveIdea? {
        fun kinds(p: Position, square: String) = structureFacts(p).filter { it.type == "activity" && it.side == me && it.data["square"] == square }.map { it.data["kind"] as String }
        // A castled rook changes file too, but that is not what castling is for.
        if (MoveFlag.CASTLE in best.flags) return null
        val file = "${best.to[0]}-file"
        return when ((kinds(after, best.to) - kinds(position, best.from).toSet()).firstOrNull().takeIf { best.to[0] != best.from[0] || it == "seventh_rank" || it == "outpost" }) {
            "open_file" -> MoveIdea("There is an open file for one of your rooks.", listOf(best.from), "takes the open $file")
            "semi_open_file" -> MoveIdea("One of your rooks can put pressure on a half-open file.", listOf(best.from), "puts your rook on the half-open $file")
            "seventh_rank" -> MoveIdea("Your rook can get in among the enemy pawns.", listOf(best.from), "brings your rook to ${if (me == Color.WHITE) "the seventh rank" else "the second rank"}")
            "outpost" -> MoveIdea("Your knight on ${best.from} can reach an outpost: a square no pawn can chase it from.", listOf(best.from), "gives your knight an outpost")
            else -> null
        }
    }

    private fun develop(): MoveIdea? {
        if (position.fullmoves > 15) return null
        val home = if (me == Color.WHITE) '1' else '8'
        if (best.from[1] != home) return null
        return when {
            mover.type == "n" && best.from[0] in "bg" -> MoveIdea("Your knight on ${best.from} is still at home. Bring it towards the centre.", listOf(best.from), "gets your knight into the game")
            mover.type != "b" || best.from[0] !in "cf" -> null
            best.to in LONG_DIAGONAL -> MoveIdea("Your bishop on ${best.from} is still at home. A long diagonal is waiting for it.", listOf(best.from), "puts your bishop on the long diagonal")
            else -> MoveIdea("Your bishop on ${best.from} is still at home. Find it an active diagonal.", listOf(best.from), "gets your bishop into the game")
        }
    }

    private fun centre(): MoveIdea? {
        if (mover.type != "p" || best.captured != null || phase(position) == "endgame") return null
        return when {
            best.to in CENTRE -> MoveIdea("Fight for the centre with a pawn.", listOf(best.from), "takes space in the centre")
            best.to in listOf("c4", "f4", "c5", "f5") && CENTRE.any { Attacks.attacks(board, best.to, it) } && best.to[1] == (if (me == Color.WHITE) '4' else '5') ->
                MoveIdea("Put pressure on the centre with a pawn from the side.", listOf(best.from), "fights for the centre from the side")
            else -> null
        }
    }

    /** A pawn that was in the way of a bishop still at home. */
    private fun opensBishop(): MoveIdea? {
        if (mover.type != "p" || best.captured != null || position.fullmoves > 15) return null
        val home = if (me == Color.WHITE) '1' else '8'
        val bishop = before.filter { it.type == "b" && it.color == me && it.square in listOf("c$home", "f$home") }
            .firstOrNull { reach(board, it.square) >= reach(before, it.square) + 2 } ?: return null
        return MoveIdea("Your bishop on ${bishop.square} is shut in. Open a diagonal for it.", listOf(bishop.square), "opens a diagonal for your bishop")
    }

    private fun loosePawn(): MoveIdea? {
        if (!safe || MoveFlag.CASTLE in best.flags) return null
        val pawn = board.firstOrNull { p -> p.color != me && p.type == "p" && Attacks.attacks(board, best.to, p.square) && !Attacks.attacks(before, best.from, p.square) && after.defenders(p.square).isEmpty() } ?: return null
        return MoveIdea("Their pawn on ${pawn.square} has no protection. Attack it.", listOf(pawn.square), "attacks the loose pawn on ${pawn.square}", pawn.square)
    }

    /** The best move keeps the score, so a threat that would cost this much has been answered by it. */
    private fun stopsThreat(): MoveIdea? {
        val move = threat?.takeIf { (it.swingPct ?: 0.0) >= 15 }?.threatMove ?: return null
        return MoveIdea("Your opponent would like to play ${move.san}. Do something about it.", listOf(move.from, move.to), "answers the threat of ${move.san}", move.to)
    }

    /** Small pawn moves that make room for a bishop or the king. */
    private fun room(): MoveIdea? {
        if (mover.type != "p") return null
        val home = if (me == Color.WHITE) '1' else '8'
        val bishop = when (best.from[0]) { 'b' -> "c$home"; 'g' -> "f$home"; else -> null }
        if (bishop != null && before.any { it.square == bishop && it.type == "b" && it.color == me } && Attacks.distance(best.from, best.to) == 1) {
            return MoveIdea("Make room for your bishop on $bishop.", listOf(bishop), "makes room for your bishop on the long diagonal")
        }
        val king = before.first { it.type == "k" && it.color == me }.square
        if (king[1] == home && king[0] in "abgh" && Attacks.distance(king, best.from) == 1 && best.from[0] in "ah") {
            return MoveIdea("Your king is short of squares. Give it some air.", listOf(king), "gives your king an escape square")
        }
        return null
    }

    private fun kingWalk(): MoveIdea? = if (mover.type != "k" || MoveFlag.CASTLE in best.flags || phase(position) != "endgame") null else
        MoveIdea("In the endgame your king is a strong piece. Use it.", listOf(best.from), "brings your king into the fight")

    private fun onlyMove(): MoveIdea? {
        val second = analysis.lines.getOrNull(1) ?: return null
        if (WinProb.forSide(line.score, me).winPct - WinProb.forSide(second.score, me).winPct < 15) return null
        return MoveIdea("Only one move is good here, and your ${name(mover.type)} on ${best.from} makes it.", listOf(best.from), "is the only good move here")
    }

    private fun quiet(): MoveIdea {
        if (mover.type == "p") {
            val wing = when (best.from[0]) { in "abc" -> "on the queenside"; in "fgh" -> "on the kingside"; else -> "in the centre" }
            val far = if (me == Color.WHITE) best.to[1] >= '4' else best.to[1] <= '5'
            return MoveIdea("A pawn move $wing helps you most.", listOf(best.from), if (far) "gains space $wing" else "makes your pawns $wing more solid")
        }
        if (mover.type == "k") return MoveIdea("Your king on ${best.from} is not on its best square.", listOf(best.from), "puts your king on a better square")
        val what = name(mover.type)
        val more = reach(board, best.to) > reach(before, best.from)
        return MoveIdea("Your $what on ${best.from} could do more. Find it a better square.", listOf(best.from), if (more) "gives your $what more squares" else "puts your $what on a better square")
    }

    private fun reach(pieces: List<LocatedPiece>, from: String) = (0 until 64).count { Attacks.attacks(pieces, from, Attacks.squareAt(it % 8, it / 8)!!) }

    private companion object {
        val NAMES = mapOf("p" to "pawn", "n" to "knight", "b" to "bishop", "r" to "rook", "q" to "queen", "k" to "king")
        val CENTRE = listOf("d4", "e4", "d5", "e5")
        val LONG_DIAGONAL = listOf("b2", "g2", "b7", "g7")
    }
}

data class SquaresHint(val text: String, val squares: List<String>)
