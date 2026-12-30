package app.luna.chess.engine.maia

import app.luna.chess.coach.chess.Move
import app.luna.chess.coach.chess.MoveFlag
import app.luna.chess.coach.chess.Position
import java.io.InputStream
import java.util.zip.GZIPInputStream
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

/**
 * A Maia-1 network (lc0 format, 64 filters × 6 SE residual blocks) in plain Kotlin. Maia plays from its policy
 * alone, one evaluation per move without a search, so the phone needs no lc0. MaiaNetTest compares it with lc0.
 */
class MaiaNet private constructor(
    private val input: Conv, private val blocks: List<Block>, private val policyHidden: Conv, private val policyOut: Conv,
) {
    /** 3×3 convolution over the 8×8 board, batch normalisation already folded into [weights] and [bias]. */
    private class Conv(val inputs: Int, val outputs: Int, val weights: FloatArray, val bias: FloatArray) {
        fun run(x: FloatArray): FloatArray {
            // The input shifted once per kernel cell, so the hot loop is a plain multiply-add over 64 squares.
            val shifted = Array(9) { k ->
                val dy = k / 3 - 1
                val dx = k % 3 - 1
                FloatArray(inputs * 64).also { s ->
                    for (y in max(0, -dy)..minOf(7, 7 - dy)) for (f in max(0, -dx)..minOf(7, 7 - dx)) {
                        val to = y * 8 + f
                        val from = to + dy * 8 + dx
                        for (c in 0 until inputs) s[c * 64 + to] = x[c * 64 + from]
                    }
                }
            }
            val out = FloatArray(outputs * 64)
            val sum = FloatArray(64)
            for (o in 0 until outputs) {
                sum.fill(bias[o])
                for (c in 0 until inputs) {
                    val w = (o * inputs + c) * 9
                    val at = c * 64
                    for (k in 0 until 9) addScaled(sum, shifted[k], at, weights[w + k])
                }
                System.arraycopy(sum, 0, out, o * 64, 64)
            }
            return out
        }

        private fun addScaled(sum: FloatArray, x: FloatArray, at: Int, w: Float) {
            for (i in 0 until 64) sum[i] += w * x[at + i]
        }
    }

    private class Dense(val weights: FloatArray, val bias: FloatArray) {
        fun run(x: FloatArray) = FloatArray(bias.size) { o ->
            var s = bias[o]
            for (i in x.indices) s += weights[o * x.size + i] * x[i]
            s
        }
    }

    private class Block(val conv1: Conv, val conv2: Conv, val squeeze: Dense, val excite: Dense) {
        fun run(x: FloatArray): FloatArray {
            val y = conv2.run(relu(conv1.run(x)))
            val channels = conv2.outputs
            val mean = FloatArray(channels) { c -> var s = 0f; for (i in 0 until 64) s += y[c * 64 + i]; s / 64 }
            val se = excite.run(relu(squeeze.run(mean)))
            for (c in 0 until channels) {
                val scale = 1f / (1f + exp(-se[c]))
                val shift = se[channels + c]
                for (i in c * 64 until c * 64 + 64) y[i] = max(0f, y[i] * scale + shift + x[i])
            }
            return y
        }
    }

    /**
     * How likely each legal move is, most likely first; the values add up to 1. [fens] is the game so far, oldest
     * first, ending with the position to move in: Maia looks at the last eight positions and at repetitions.
     */
    fun policy(fens: List<String>): List<Pair<String, Float>> {
        val position = Position.fromStrictFen(fens.last())
        val moves = position.legalMoves()
        if (moves.isEmpty()) return emptyList()
        var x = relu(input.run(encode(fens)))
        for (b in blocks) x = b.run(x)
        val logits = policyOut.run(relu(policyHidden.run(x)))
        val black = fens.last().split(' ')[1] == "b"
        val raw = moves.map { logits[policyIndex(lc0Uci(it), black)] }
        val top = raw.max()
        val odds = raw.map { exp(it - top) }
        val total = odds.sum()
        return moves.zip(odds) { m, o -> m.uci to o / total }.sortedWith(compareByDescending<Pair<String, Float>> { it.second }.thenBy { it.first })
    }

    companion object {
        private const val START = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq"
        private const val INPUT_PLANES = 112
        private const val HISTORY = 8
        private const val PLANES = 13

        fun load(gzip: InputStream): MaiaNet = Weights.read(GZIPInputStream(gzip).use { it.readBytes() })

        private fun relu(x: FloatArray): FloatArray { for (i in x.indices) if (x[i] < 0f) x[i] = 0f; return x }

        /** lc0's classical 112 planes, always from the side to move: its pieces first, its first rank at the bottom. */
        internal fun encode(fens: List<String>): FloatArray {
            val x = FloatArray(INPUT_PLANES * 64)
            fun fill(plane: Int, v: Float) = x.fill(v, plane * 64, plane * 64 + 64)
            val fields = fens.map { it.split(' ') }
            val now = fields.last()
            val black = now[1] == "b"
            // Clocks do not matter for a repetition.
            val keys = fields.map { it.take(4) }
            for (h in 0 until HISTORY) {
                val at = fens.lastIndex - h
                // Before the first known position lc0 repeats it, except when that is the start of the game.
                if (at < 0 && fens.first().startsWith(START)) break
                val f = fields[max(at, 0)]
                val base = h * PLANES
                f[0].split('/').forEachIndexed { row, text ->
                    var file = 0
                    for (ch in text) {
                        if (ch.isDigit()) { file += ch - '0'; continue }
                        val plane = "PNBRQK".indexOf(ch.uppercaseChar()) + if (ch.isUpperCase() != black) 0 else 6
                        x[(base + plane) * 64 + (if (black) row else 7 - row) * 8 + file++] = 1f
                    }
                }
                if (at < 0 && f[3] != "-") {
                    // The made-up earlier position is the one before the pawn's double step.
                    val file = f[3][0] - 'a'
                    val mine = f[1] != now[1]
                    val pawns = (base + if (mine) 0 else 6) * 64
                    x[pawns + (if (mine) 3 else 4) * 8 + file] = 0f
                    x[pawns + (if (mine) 1 else 6) * 8 + file] = 1f
                }
                if (at >= 0 && (0 until at).any { keys[it] == keys[at] }) fill(base + 12, 1f)
            }
            val aux = HISTORY * PLANES
            val (ours, theirs) = if (black) "kq" to "KQ" else "KQ" to "kq"
            listOf(ours[1], ours[0], theirs[1], theirs[0]).forEachIndexed { i, right -> if (right in now[2]) fill(aux + i, 1f) }
            if (black) fill(aux + 4, 1f)
            fill(aux + 5, now[4].toFloat())
            fill(aux + 7, 1f)
            return x
        }

        // Rank and file steps in the order of the policy planes: 8 directions × 7 distances, 8 knight jumps, promotions.
        private val DIRECTIONS = listOf(1 to 0, 1 to 1, 0 to 1, -1 to 1, -1 to 0, -1 to -1, 0 to -1, 1 to -1)
        private val KNIGHT = listOf(2 to 1, 1 to 2, -1 to 2, -2 to 1, -2 to -1, -1 to -2, 1 to -2, 2 to -1)

        /** lc0 writes castling as the king taking its rook. */
        internal fun lc0Uci(move: Move): String =
            if (MoveFlag.CASTLE !in move.flags) move.uci else move.from + (if (move.to[0] == 'g') 'h' else 'a') + move.to[1]

        internal fun policyIndex(uci: String, black: Boolean): Int {
            fun rank(c: Char) = if (black) '8' - c else c - '1'
            val from = rank(uci[1]) * 8 + (uci[0] - 'a')
            val dr = rank(uci[3]) - rank(uci[1])
            val df = uci[2] - uci[0]
            val promotion = if (uci.length == 5) "rbq".indexOf(uci[4]) else -1 // a knight is the plain pawn move
            if (promotion >= 0) return (64 + (df + 1) * 3 + promotion) * 64 + from
            val jump = KNIGHT.indexOf(dr to df)
            if (jump >= 0) return (56 + jump) * 64 + from
            val steps = max(abs(dr), abs(df))
            return (DIRECTIONS.indexOf(dr / steps to df / steps) * 7 + steps - 1) * 64 + from
        }
    }

    /** The parts of lc0's `net.proto` that Maia uses. */
    private object Weights {
        private const val EPSILON = 1e-5f

        fun read(bytes: ByteArray): MaiaNet {
            val w = Message(bytes, 0, bytes.size).message(10)
            return MaiaNet(
                input = conv(w.message(1), INPUT_PLANES),
                blocks = w.messages(2).map { r ->
                    val se = r.message(3)
                    Block(conv(r.message(1)), conv(r.message(2)), Dense(se.layer(1), se.layer(2)), Dense(se.layer(3), se.layer(4)))
                },
                policyHidden = conv(w.message(11)),
                policyOut = conv(w.message(3)),
            ).also { net ->
                require(net.policyOut.outputs == 80 && net.blocks.isNotEmpty()) { "Not a Maia-1 network" }
            }
        }

        private fun conv(m: Message, inputs: Int = 64): Conv {
            val weights = m.layer(1)
            val outputs = weights.size / (inputs * 9)
            require(weights.size == outputs * inputs * 9) { "Unexpected layer size" }
            if (!m.has(3)) return Conv(inputs, outputs, weights, m.layer(2))
            val means = m.layer(3)
            val variances = m.layer(4)
            val gammas = m.layer(5)
            val betas = m.layer(6)
            val scale = FloatArray(outputs) { gammas[it] / sqrt(variances[it] + EPSILON) }
            for (i in weights.indices) weights[i] *= scale[i / (inputs * 9)]
            return Conv(inputs, outputs, weights, FloatArray(outputs) { betas[it] - means[it] * scale[it] })
        }

        /** Just enough protobuf: length-delimited fields and the floats next to them. */
        private class Message(private val b: ByteArray, private val from: Int, private val end: Int) {
            private var at = from
            private val floats = HashMap<Int, Float>()
            /** Read on first use: the weights themselves are bytes, not a message. */
            private val parts: Map<Int, List<Message>> by lazy { scan() }

            private fun varint(): Int {
                var v = 0
                var shift = 0
                while (true) {
                    val c = b[at++].toInt()
                    if (shift < 32) v = v or ((c and 127) shl shift)
                    shift += 7
                    if (c >= 0) return v
                }
            }

            private fun scan(): Map<Int, List<Message>> {
                val found = HashMap<Int, MutableList<Message>>()
                while (at < end) {
                    val tag = varint()
                    when (tag and 7) {
                        0 -> varint()
                        1 -> at += 8
                        5 -> { floats[tag ushr 3] = Float.fromBits(u16(at) or (u16(at + 2) shl 16)); at += 4 }
                        2 -> { val n = varint(); require(n in 0..end - at); found.getOrPut(tag ushr 3) { ArrayList() } += Message(b, at, at + n); at += n }
                        else -> error("Bad field")
                    }
                }
                return found
            }

            private fun u16(i: Int) = (b[i].toInt() and 255) or ((b[i + 1].toInt() and 255) shl 8)

            fun has(field: Int) = field in parts
            fun messages(field: Int): List<Message> = parts[field].orEmpty()
            fun message(field: Int): Message = requireNotNull(parts[field]?.first()) { "Network field $field is missing" }

            /** Weights are stored as 16-bit steps between a minimum and a maximum. */
            fun layer(field: Int): FloatArray {
                val m = message(field)
                val data = m.message(3)
                val low = m.floats[1] ?: 0f
                val step = ((m.floats[2] ?: 0f) - low) / 65535f
                return FloatArray((data.end - data.from) / 2) { low + step * u16(data.from + it * 2) }
            }
        }
    }
}
