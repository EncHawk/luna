package app.luna.chess.coach.pgn

import java.util.regex.Pattern

/** Regex building blocks with JavaScript semantics (`\s` is the ECMAScript whitespace set). */
internal object JsRe {
    /** Contents of a character class equal to JS `\s`. */
    const val WS = "\\t\\n\\u000B\\f\\r \\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF"
    /** JS `.` (any code unit but a line terminator). */
    const val DOT = "[^\\n\\r\\u2028\\u2029]"

    private val BLANK: Pattern = Pattern.compile("[$WS]*")

    /** `/^\s*$/.test(s)`. */
    fun isBlank(s: String): Boolean = BLANK.matcher(s).matches()
}

/** One move of a parsed PGN, with its side lines as further children (children[0] continues the line). */
internal class PgnNode(val san: String, val startingComments: List<String>?) {
    val children = ArrayList<PgnNode>()
    var comments: MutableList<String>? = null
    var nags: MutableList<Int>? = null
}

internal class PgnGame {
    /** Headers in insertion order, seeded with the seven-tag roster defaults (chessops `defaultHeaders`). */
    val headers: LinkedHashMap<String, String> = linkedMapOf(
        "Event" to "?", "Site" to "?", "Date" to "????.??.??", "Round" to "?", "White" to "?", "Black" to "?", "Result" to "*",
    )
    val root = PgnNode("", null)
    /** Comments before the first move of the game. */
    var comments: MutableList<String>? = null

    fun mainline(): List<PgnNode> {
        val out = ArrayList<PgnNode>()
        var node = root.children.firstOrNull()
        while (node != null) { out.add(node); node = node.children.firstOrNull() }
        return out
    }
}

/**
 * Line-based PGN reader with the behaviour the desktop relies on (chessops 0.15 `parsePgn`): headers until the
 * first movetext line, movetext tokens found by scanning (anything unrecognised is skipped), `{}` comments that may
 * span lines, `;` and `%` escapes, NAGs and `!?` suffixes, nested variations, and a blank line ending a game.
 */
internal class PgnParser private constructor() {
    private enum class State { BOM, PRE, HEADERS, MOVES, COMMENT }

    private class Frame(var parent: PgnNode, var root: Boolean) {
        var node: PgnNode? = null
        var startingComments: MutableList<String>? = null
    }

    private val games = ArrayList<PgnGame>()
    private var found = false
    private var state = State.BOM
    private var game = PgnGame()
    private var stack = ArrayList<Frame>()
    private var commentBuf = ArrayList<String>()

    init {
        resetGame()
        state = State.BOM
    }

    private fun resetGame() {
        found = false
        state = State.PRE
        game = PgnGame()
        stack = arrayListOf(Frame(game.root, true))
        commentBuf = ArrayList()
    }

    private fun feed(data: String) {
        var idx = 0
        while (true) {
            val nl = data.indexOf('\n', idx)
            if (nl == -1) break
            val cr = if (nl > idx && data[nl - 1] == '\r') nl - 1 else nl
            val line = data.substring(idx, cr)
            idx = nl + 1
            handleLine(line)
        }
        handleLine(data.substring(idx))
        emit()
    }

    private fun handleLine(input: String) {
        var freshLine = true
        var line = input
        while (true) {
            when (state) {
                State.BOM -> {
                    if (line.startsWith("﻿")) line = line.substring(1)
                    state = State.PRE
                }
                State.PRE -> {
                    if (JsRe.isBlank(line) || line.startsWith("%")) return
                    found = true
                    state = State.HEADERS
                }
                State.HEADERS -> {
                    if (line.startsWith("%")) return
                    while (true) {
                        val m = HEADER.matcher(line)
                        if (!m.lookingAt()) break
                        handleHeader(m.group(1), m.group(2).replace("\\\"", "\"").replace("\\\\", "\\"))
                        line = line.substring(m.end())
                        freshLine = false
                    }
                    if (JsRe.isBlank(line)) return
                    state = State.MOVES
                }
                State.MOVES -> {
                    if (freshLine) {
                        if (line.startsWith("%")) return
                        if (JsRe.isBlank(line)) { emit(); return }
                    }
                    val m = TOKEN.matcher(line)
                    var enteredComment = false
                    while (m.find()) {
                        val frame = stack.last()
                        var token = m.group()
                        when {
                            token == ";" -> return
                            token.startsWith("$") -> handleNag(token.substring(1).toInt())
                            token == "!" -> handleNag(1)
                            token == "?" -> handleNag(2)
                            token == "!!" -> handleNag(3)
                            token == "??" -> handleNag(4)
                            token == "!?" -> handleNag(5)
                            token == "?!" -> handleNag(6)
                            token in RESULT_TOKENS -> if (stack.size == 1 && token != "*") handleHeader("Result", token)
                            token == "(" -> stack.add(Frame(frame.parent, false))
                            token == ")" -> if (stack.size > 1) stack.removeAt(stack.size - 1)
                            token == "{" -> {
                                val open = m.end()
                                val begin = if (open < line.length && line[open] == ' ') open + 1 else open
                                line = line.substring(begin)
                                state = State.COMMENT
                                enteredComment = true
                                break
                            }
                            else -> {
                                if (token.startsWith("O") || token.startsWith("0") || token.startsWith("o")) {
                                    token = token.replace('0', 'O').replace('o', 'O').replace('–', '-').replace('—', '-')
                                } else if (token == "Z0" || token == "0000" || token == "@@@@") {
                                    token = "--"
                                }
                                frame.node?.let { frame.parent = it }
                                val node = PgnNode(token, frame.startingComments)
                                frame.node = node
                                frame.startingComments = null
                                frame.root = false
                                frame.parent.children.add(node)
                            }
                        }
                    }
                    if (!enteredComment) return
                }
                State.COMMENT -> {
                    val close = line.indexOf('}')
                    if (close == -1) {
                        commentBuf.add(line)
                        return
                    }
                    val end = if (close > 0 && line[close - 1] == ' ') close - 1 else close
                    commentBuf.add(line.substring(0, end))
                    handleComment()
                    line = line.substring(close)
                    state = State.MOVES
                    freshLine = false
                }
            }
        }
    }

    private fun handleHeader(name: String, value: String) {
        game.headers[name] = if (name == "Result") normalizeOutcome(value) else value
    }

    private fun handleNag(nag: Int) {
        val frame = stack.last()
        frame.node?.let { node -> (node.nags ?: ArrayList<Int>().also { node.nags = it }).add(nag) }
    }

    private fun handleComment() {
        val frame = stack.last()
        val comment = commentBuf.joinToString("\n")
        commentBuf = ArrayList()
        val node = frame.node
        when {
            node != null -> (node.comments ?: ArrayList<String>().also { node.comments = it }).add(comment)
            frame.root -> (game.comments ?: ArrayList<String>().also { game.comments = it }).add(comment)
            else -> (frame.startingComments ?: ArrayList<String>().also { frame.startingComments = it }).add(comment)
        }
    }

    private fun emit() {
        if (state == State.COMMENT) handleComment()
        if (found) games.add(game)
        resetGame()
    }

    companion object {
        private val HEADER: Pattern = Pattern.compile(
            "[${JsRe.WS}]*\\[([A-Za-z0-9][A-Za-z0-9_+#=:-]*)[${JsRe.WS}]+\"((?:[^\"\\\\]|\\\\\"|\\\\\\\\)*)\"\\]",
        )
        private const val DASH = "[-\\u2013\\u2014]"
        private val TOKEN: Pattern = Pattern.compile(
            "(?:[NBKRQ]?[a-h]?[1-8]?[-x]?[a-h][1-8](?:=?[nbrqkNBRQK])?|[pnbrqkPNBRQK]?@[a-h][1-8]|[O0o]$DASH[O0o](?:$DASH[O0o])?)[+#]?" +
                "|--|Z0|0000|@@@@|\\{|;|\\$\\d{1,4}|[?!]{1,2}|\\(|\\)|\\*|1${DASH}0|0${DASH}1|1/2${DASH}1/2",
        )
        private val RESULT_TOKENS = setOf(
            "1-0", "1–0", "1—0", "0-1", "0–1", "0—1", "1/2-1/2", "1/2–1/2", "1/2—1/2", "*",
        )

        /** chessops `makeOutcome(parseOutcome(value))`. */
        fun normalizeOutcome(value: String): String = when (value) {
            "1-0", "1–0", "1—0" -> "1-0"
            "0-1", "0–1", "0—1" -> "0-1"
            "1/2-1/2", "1/2–1/2", "1/2—1/2" -> "1/2-1/2"
            else -> "*"
        }

        fun parse(text: String): List<PgnGame> = PgnParser().also { it.feed(text) }.games

        private val CLOCK = Pattern.compile(
            "[${JsRe.WS}]?\\[%(emt|clk)[${JsRe.WS}](\\d{1,5}):(\\d{1,2}):(\\d{1,2}(?:\\.\\d{0,3})?)\\][${JsRe.WS}]?",
        )
        private val SHAPES = Pattern.compile(
            "[${JsRe.WS}]?\\[%(?:csl|cal)[${JsRe.WS}]([RGYB][a-h][1-8](?:[a-h][1-8])?(?:,[RGYB][a-h][1-8](?:[a-h][1-8])?)*)\\][${JsRe.WS}]?",
        )
        private val EVAL = Pattern.compile(
            "[${JsRe.WS}]?\\[%eval[${JsRe.WS}](?:#([+-]?\\d{1,5})|([+-]?(?:\\d{1,5}|\\d{0,5}\\.\\d{1,2})))(?:,(\\d{1,5}))?\\][${JsRe.WS}]?",
        )

        /** The text of a comment with `[%clk]`, `[%emt]`, `[%csl]`/`[%cal]` and `[%eval]` commands removed (chessops `parseComment`). */
        fun commentText(comment: String): String {
            var text = CLOCK.matcher(comment).replaceAll("  ")
            text = SHAPES.matcher(text).replaceAll("  ")
            text = EVAL.matcher(text).replaceAll("  ")
            return app.luna.chess.coach.chess.JsText.trim(text)
        }
    }
}
