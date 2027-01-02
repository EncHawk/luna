package app.luna.chess.core.fake

import app.luna.chess.core.OpenedChapter
import app.luna.chess.core.OpeningLine
import app.luna.chess.core.OpeningPrep
import app.luna.chess.core.OpeningStarter
import app.luna.chess.core.PrepChapter
import app.luna.chess.core.PrepChapterInfo
import app.luna.chess.core.PrepConflictException
import app.luna.chess.core.PrepExploreEvent
import app.luna.chess.core.PrepExploreOptions
import app.luna.chess.core.PrepFlag
import app.luna.chess.core.PrepMemory
import app.luna.chess.core.PrepObservation
import app.luna.chess.core.PrepScan
import app.luna.chess.core.PrepSource
import app.luna.chess.core.PrepStudy
import app.luna.chess.core.PrepTrend
import app.luna.chess.core.PrepVariation
import app.luna.chess.core.SharedPosition
import app.luna.chess.core.TheoryMove
import app.luna.chess.core.TheoryView
import app.luna.chess.core.VariationGroup
import app.luna.chess.core.model.Classification
import app.luna.chess.core.model.Side
import app.luna.chess.core.tree.MoveTree
import app.luna.chess.core.tree.PgnImport
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow

/**
 * A working opening studio in memory, over a small excerpt of the bundled CC0 book. With [sample] it starts with two
 * prepared chapters and three weak spots; without, as on a fresh install.
 */
class FakeOpeningPrep(private val stepMillis: Long = 1, sample: Boolean = true) : OpeningPrep {
    private val chess = FakeChessGame()
    private val brain = FakeBrain(chess)
    private val titles = LinkedHashMap<String, String>()
    private val chapters = LinkedHashMap<String, PrepChapter>()
    private var nextId = 1

    private val _studies = MutableStateFlow<List<PrepStudy>>(emptyList())
    override val studies: StateFlow<List<PrepStudy>> = _studies.asStateFlow()
    private val _weakSpots = MutableStateFlow<List<PrepMemory>>(emptyList())
    override val weakSpots: StateFlow<List<PrepMemory>> = _weakSpots.asStateFlow()

    private val book: List<OpeningLine> by lazy {
        BOOK.lines().mapIndexed { i, row ->
            val (eco, name, moves) = row.split('|')
            val played = replay(moves.split(' '))
            OpeningLine("$eco-$i", eco, name, played.map { it.uci }, played.map { it.san })
        }
    }

    private class Known(val names: MutableSet<String> = linkedSetOf(), val moves: LinkedHashMap<String, Pair<String, MutableSet<String>>> = LinkedHashMap())

    private val positions: Map<String, Known> by lazy {
        val out = HashMap<String, Known>()
        for (line in book) {
            var fen = MoveTree.START_FEN
            line.uci.forEachIndexed { i, uci ->
                out.getOrPut(key(fen)) { Known() }.moves.getOrPut(uci) { line.sans[i] to linkedSetOf() }.second += line.name
                fen = chess.play(fen, uci)!!.fen
            }
            out.getOrPut(key(fen)) { Known() }.names += "${line.eco} ${line.name}"
        }
        out
    }

    init { if (sample) seed() }

    // ---- Openings and the book -----------------------------------------------------------

    override suspend fun starters(): List<OpeningStarter> = STARTERS.map { (label, side, moves) ->
        val played = replay(moves.split(' '))
        OpeningStarter(label, side, played.map { it.uci }, played.map { it.san }, played.last().fen)
    }

    override suspend fun openStarter(label: String): OpenedChapter {
        delay(stepMillis)
        return starterChapter(label)
    }

    private fun starterChapter(label: String): OpenedChapter {
        val (_, side, moves) = STARTERS.first { it.first == label }
        val path = replay(moves.split(' ')).map { it.uci }
        val id = "starter-$label"
        val known = chapters[id]
        if (known == null) {
            val study = "seed-${side.fenChar}"
            titles.getOrPut(study) { "${side.label} openings" }
            val lines = listOf(path) + book.filter { it.uci.size > path.size && it.uci.take(path.size) == path }.map { it.uci }.take(8)
            chapters[id] = PrepChapter(id, study, label, 1, side, lines.fold(MoveTree.start(), ::withLine))
        } else {
            val tree = withLine(known.tree, path)
            if (tree != known.tree) chapters[id] = known.copy(tree = tree, revision = known.revision + 1)
        }
        publish()
        return OpenedChapter(id, path)
    }

    override suspend fun search(query: String, limit: Int): List<OpeningLine> {
        val words = query.lowercase().split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return emptyList()
        return book.filter { line -> words.all { it in "${line.eco} ${line.name}".lowercase() } }.take(limit)
    }

    override suspend fun addOpening(openingId: String, side: Side?, studyId: String?): OpenedChapter {
        val line = book.first { it.id == openingId }
        val study = studyId ?: "seed-${side?.fenChar ?: 's'}".also { titles.getOrPut(it) { side?.let { s -> "${s.label} openings" } ?: "Studies" } }
        val id = add(study, line.name, side, withLine(MoveTree.start(), line.uci))
        return OpenedChapter(id, line.uci)
    }

    override suspend fun theory(fen: String): TheoryView {
        val known = positions[key(fen)] ?: return TheoryView(false, emptyList(), emptyList())
        return TheoryView(true, known.names.toList(), known.moves.map { (uci, m) -> TheoryMove(uci, m.first, m.second.toList()) })
    }

    // ---- Studies and chapters ------------------------------------------------------------

    override suspend fun createStudy(title: String): String {
        val id = "study-${nextId++}"
        titles[id] = title
        publish()
        return id
    }

    override suspend fun renameStudy(studyId: String, title: String) { titles[studyId] = title; publish() }

    override suspend fun deleteStudy(studyId: String) {
        titles -= studyId
        chapters.values.removeAll { it.studyId == studyId }
        publish()
    }

    override suspend fun createChapter(studyId: String, title: String, side: Side?, initialFen: String): String = add(studyId, title, side, MoveTree.start(initialFen))

    override suspend fun importPgn(studyId: String, pgn: String, side: Side?): List<String> {
        val games = pgn.trim().split(Regex("""\n\s*\n(?=\[)""")).map {
            when (val r = chess.importPgnTree(it)) {
                is PgnImport.Error -> throw IllegalArgumentException(r.message)
                is PgnImport.Ok -> r
            }
        }
        return games.map { g -> add(studyId, g.headers["Event"]?.takeIf { it.isNotBlank() && it != "?" } ?: "Imported chapter", side, g.tree) }
    }

    override suspend fun exportPgn(chapterId: String): String = chapters.getValue(chapterId).let { it.tree.toPgn(mapOf("Event" to it.title)) }

    override suspend fun chapter(chapterId: String): PrepChapter? { delay(stepMillis); return chapters[chapterId] }

    override suspend fun save(chapter: PrepChapter): PrepChapter {
        delay(stepMillis)
        val stored = chapters[chapter.id] ?: throw IllegalStateException("This chapter was deleted.")
        if (stored.revision != chapter.revision) throw PrepConflictException()
        return store(chapter)
    }

    override suspend fun deleteChapter(chapterId: String) { chapters -= chapterId; publish() }

    // ---- Judging and remembering ---------------------------------------------------------

    override suspend fun record(chapterId: String, path: List<String>, uci: String): PrepObservation {
        val chapter = chapters.getValue(chapterId)
        val fen = path.fold(chapter.tree.rootFen) { f, u -> chess.play(f, u)!!.fen }
        val view = chess.view(fen)
        val move = view.legalMoves.first { it.uci == uci }
        delay(stepMillis * 20)
        val ranked = brain.rank(view.fen)
        val best = ranked.first()
        val theory = theory(fen)
        val inBook = theory.moves.any { it.uci == uci }
        val loss = if (inBook) 0.0 else brain.winFor(best.score, view.turn) - brain.winFor(ranked.first { it.move.uci == uci }.score, view.turn)
        val verdict = when {
            loss < 5 -> Classification.GOOD
            loss < 10 -> Classification.INACCURACY
            loss < 20 -> Classification.MISTAKE
            else -> Classification.BLUNDER
        }
        // The move just saved as a new side line is not something the player had prepared.
        val node = find(chapter.tree, path)
        val prepared = node?.let { chapter.tree.node(it).children }.orEmpty().map(chapter.tree::node)
            .filterIndexed { i, n -> n.uci != uci || i == 0 || n.children.isNotEmpty() }
        val own = chapter.side == view.turn
        val flags = buildSet {
            if (theory.known && !inBook) add(PrepFlag.LEFT_THEORY)
            if (own && prepared.isNotEmpty() && prepared.none { it.uci == uci }) add(PrepFlag.REPERTOIRE_DEVIATION)
            if (chapter.side == view.turn.opposite && !inBook && prepared.none { it.uci == uci }) add(PrepFlag.UNPREPARED_SURPRISE)
            if (own && loss >= 10) add(PrepFlag.ENGINE_MISTAKE)
        }
        val seen = PrepObservation(fen, uci, move.san, verdict, loss, best.score, flags, theory.moves.map { it.san }, prepared.map { it.san }, if (inBook) move.san else best.move.san)
        remember(seen, OpenedChapter(chapterId, path))
        return seen
    }

    private fun remember(o: PrepObservation, at: OpenedChapter) {
        val old = _weakSpots.value.firstOrNull { key(it.fen) == key(o.fen) }
        val wrong = o.flags.any { it != PrepFlag.LEFT_THEORY }
        if (old == null && !wrong) return
        val next = PrepMemory(o.fen, (old?.seen ?: 0) + 1, (old?.errors ?: 0) + if (wrong) 1 else 0, (old?.lastSeenMillis ?: SEED_TIME) + 1,
            if (old == null) PrepTrend.UNKNOWN else if (wrong) PrepTrend.WORSENING else PrepTrend.IMPROVING, old?.flags.orEmpty() + o.flags, o, at)
        _weakSpots.value = (_weakSpots.value.filter { it != old } + next).sortedByDescending { it.errors }
    }

    override suspend fun scanGames(): PrepScan { delay(stepMillis * 10); return PrepScan(games = 3, remembered = 0, skippedUnknownSide = 1) }

    // ---- Exploring -----------------------------------------------------------------------

    override suspend fun variations(chapterId: String, path: List<String>): List<VariationGroup> {
        val tree = chapters[chapterId]?.tree ?: return emptyList()
        val at = find(tree, path) ?: return emptyList()
        val sans = tree.path(at).map { tree.node(it).san }
        val own = tree.node(at).children.map(tree::node)
        val study = own.map { first ->
            val line = listOf(first.id) + tree.continuation(first.id)
            PrepVariation(PrepSource.STUDY, line.map { tree.node(it).uci }, line.map { tree.node(it).san }, name(tree.fenAt(line.last())), "Your line, ${line.size} moves deep", null)
        }
        val fromBook = book.filter { it.uci.size > path.size && it.uci.take(path.size) == path && own.none { n -> n.uci == it.uci[path.size] } }
            .groupBy { it.uci[path.size] }.values.map { it.maxBy { l -> l.uci.size } }
            .map { PrepVariation(PrepSource.BOOK, it.uci.drop(path.size), it.sans.drop(path.size), it.name, "${it.eco} ${it.name}", null) }
        return listOf(VariationGroup(path, sans.lastOrNull()?.let { "after $it" } ?: "from the start", study + fromBook)).filter { it.variations.isNotEmpty() }
    }

    override suspend fun sharedPositions(chapterId: String, path: List<String>): List<SharedPosition> {
        val tree = chapters[chapterId]?.tree ?: return emptyList()
        val at = find(tree, path) ?: return emptyList()
        val out = ArrayList<SharedPosition>()
        for (id in tree.path(at).reversed()) {
            val here = tree.path(id).map { tree.node(it).uci }
            val fen = tree.fenAt(id)
            fun fresh() = positions[key(fen)]?.moves.orEmpty().filterKeys { tree.child(id, it) == null }.map { (uci, m) -> TheoryMove(uci, m.first, m.second.toList()) }
            for (other in chapters.values) if (other.id != chapterId) {
                val same = other.tree.nodes.values.firstOrNull { it.id != MoveTree.ROOT && key(it.fen) == key(fen) } ?: continue
                val route = other.tree.path(same.id).map(other.tree::node)
                out += SharedPosition(fen, other.title, route.map { it.san }, OpenedChapter(other.id, route.map { it.uci }), fresh())
            }
            for (line in book) {
                if (line.uci.size < here.size || line.uci.take(here.size) == here) continue
                val reached = line.uci.take(here.size).fold(MoveTree.START_FEN) { f, u -> chess.play(f, u)!!.fen }
                if (key(reached) == key(fen) && out.none { it.name == line.name }) out += SharedPosition(fen, line.name, line.sans.take(here.size), null, fresh())
            }
        }
        return out.take(6)
    }

    override fun explore(chapterId: String, path: List<String>, options: PrepExploreOptions): Flow<PrepExploreEvent> = flow {
        var at = path
        for (done in 0 until options.maxPositions) {
            for (depth in 8..options.depth step 4) { emit(PrepExploreEvent.Progress(done, options.maxPositions, depth)); delay(stepMillis * 10) }
            val chapter = chapters.getValue(chapterId)
            val fen = at.fold(chapter.tree.rootFen) { f, u -> chess.play(f, u)!!.fen }
            val best = brain.rank(chess.view(fen).fen).firstOrNull() ?: break
            at = at + best.move.uci
            val saved = store(chapter.copy(tree = withLine(chapter.tree, at)))
            emit(PrepExploreEvent.Found(at, listOf("Engine line: ${best.move.san} (${best.score.label})"), saved))
        }
        emit(PrepExploreEvent.Progress(options.maxPositions, options.maxPositions, options.depth))
    }

    // ---- Helpers -------------------------------------------------------------------------

    private class Played(val uci: String, val san: String, val fen: String)

    private fun replay(sans: List<String>): List<Played> {
        var fen = MoveTree.START_FEN
        return sans.map { san ->
            val move = chess.view(fen).legalMoves.first { it.san.trimEnd('+', '#') == san }
            fen = chess.play(fen, move.uci)!!.fen
            Played(move.uci, move.san, fen)
        }
    }

    private fun withLine(tree: MoveTree, line: List<String>): MoveTree {
        var out = tree
        var at = MoveTree.ROOT
        for (uci in line) {
            val after = chess.play(out.fenAt(at), uci) ?: break
            val (next, id) = out.add(at, after.lastMove!!.uci, after.lastMove.san, after.fen)
            out = next; at = id
        }
        return out
    }

    private fun find(tree: MoveTree, path: List<String>): Int? = path.fold(MoveTree.ROOT as Int?) { at, uci -> at?.let { tree.child(it, uci) } }
    private fun name(fen: String): String? = positions[key(fen)]?.names?.firstOrNull()

    /** Placement, side and castling; without the en passant square, which rules cores write differently. */
    private fun key(fen: String) = fen.split(' ').take(3).joinToString(" ")

    private fun add(studyId: String, title: String, side: Side?, tree: MoveTree): String {
        require(studyId in titles) { "That study was deleted." }
        val id = "chapter-${nextId++}"
        chapters[id] = PrepChapter(id, studyId, title, 1, side, tree)
        publish()
        return id
    }

    private fun store(chapter: PrepChapter): PrepChapter {
        val saved = chapter.copy(revision = chapter.revision + 1)
        chapters[saved.id] = saved
        publish()
        return saved
    }

    private fun publish() {
        _studies.value = titles.map { (id, title) ->
            PrepStudy(id, title, chapters.values.filter { it.studyId == id }.map { PrepChapterInfo(it.id, it.title, it.side, it.tree.nodes.size - 1) })
        }
    }

    private fun seed() {
        val italian = starterChapter("Italian").chapterId
        val french = starterChapter("French").chapterId
        fun extend(id: String, moves: String) = chapters.getValue(id).let { c ->
            val line = replay(moves.split(' '))
            chapters[id] = c.copy(tree = withLine(c.tree, line.map { it.uci }))
        }
        extend(italian, "e4 e5 Nf3 Nc6 Bc4 Nd4 Nxd4")
        extend(french, "e4 e6 d4 d5 e5 c5 c3 Nc6 Nf3 Qb6")
        fun spot(chapter: String, moves: String, played: String, verdict: Classification?, best: String?, flags: Set<PrepFlag>, seen: Int, errors: Int, trend: PrepTrend): PrepMemory {
            val line = replay(moves.split(' '))
            val move = chess.view(line.last().fen).legalMoves.first { it.san == played }
            val prepared = chapters.getValue(chapter).tree.let { t -> find(t, line.map { it.uci })?.let { t.node(it).children.map { c -> t.node(c).san } } }.orEmpty()
            val o = PrepObservation(line.last().fen, move.uci, move.san, verdict, null, null, flags, emptyList(), prepared, best)
            return PrepMemory(o.fen, seen, errors, SEED_TIME, trend, flags, o, OpenedChapter(chapter, line.map { it.uci }))
        }
        _weakSpots.value = listOf(
            spot(italian, "e4 e5 Nf3 Nc6 Bc4 Nd4", "Nxe5", Classification.MISTAKE, "Nxd4", setOf(PrepFlag.ENGINE_MISTAKE, PrepFlag.REPERTOIRE_DEVIATION), 4, 3, PrepTrend.WORSENING),
            spot(french, "e4 e6 d4 d5 e5", "Ne7", null, null, setOf(PrepFlag.REPERTOIRE_DEVIATION), 5, 2, PrepTrend.IMPROVING),
            spot(italian, "e4 e5 Nf3 Nc6 Bc4", "f5", null, null, setOf(PrepFlag.UNPREPARED_SURPRISE), 1, 1, PrepTrend.UNKNOWN),
        )
        publish()
    }

    companion object {
        private const val SEED_TIME = 1_798_000_000_000L

        private val STARTERS = listOf(
            Triple("Italian", Side.WHITE, "e4 e5 Nf3 Nc6 Bc4 Bc5"),
            Triple("Ruy Lopez", Side.WHITE, "e4 e5 Nf3 Nc6 Bb5 a6"),
            Triple("Scotch", Side.WHITE, "e4 e5 Nf3 Nc6 d4 exd4"),
            Triple("London", Side.WHITE, "d4 d5 Nf3 Nf6 Bf4 c5"),
            Triple("Sicilian Najdorf", Side.BLACK, "e4 c5 Nf3 d6 d4 cxd4"),
            Triple("French", Side.BLACK, "e4 e6 d4 d5 Nc3 Nf6"),
            Triple("Caro-Kann", Side.BLACK, "e4 c6 d4 d5 Nc3 dxe4"),
            Triple("Queen's Gambit Declined", Side.BLACK, "d4 d5 c4 e6 Nc3 Nf6"),
            Triple("King's Indian", Side.BLACK, "d4 Nf6 c4 g6 Nc3 Bg7"),
        )

        /** Rows of the bundled lichess-org/chess-openings book (CC0): ECO, name, moves. */
        private val BOOK = """
            C20|King's Pawn Game|e4 e5
            C40|King's Knight Opening|e4 e5 Nf3
            C44|King's Knight Opening: Normal Variation|e4 e5 Nf3 Nc6
            C50|Italian Game|e4 e5 Nf3 Nc6 Bc4
            C50|Italian Game: Giuoco Piano|e4 e5 Nf3 Nc6 Bc4 Bc5
            C50|Italian Game: Hungarian Defense|e4 e5 Nf3 Nc6 Bc4 Be7
            C51|Italian Game: Evans Gambit|e4 e5 Nf3 Nc6 Bc4 Bc5 b4
            C52|Italian Game: Evans Gambit|e4 e5 Nf3 Nc6 Bc4 Bc5 b4 Bxb4 c3 Ba5 O-O d6
            C54|Italian Game: Classical Variation, Giuoco Pianissimo|e4 e5 Nf3 Nc6 Bc4 Bc5 c3 Nf6 d3 d6
            C54|Italian Game: Classical Variation, Giuoco Pianissimo|e4 e5 Nf3 Nc6 Bc4 Bc5 O-O Nf6 d3 d6 c3 a6 a4 Ba7
            C55|Italian Game: Two Knights Defense|e4 e5 Nf3 Nc6 Bc4 Nf6
            C55|Italian Game: Two Knights Defense, Modern Bishop's Opening|e4 e5 Nf3 Nc6 Bc4 Nf6 d3 Be7
            C60|Ruy Lopez|e4 e5 Nf3 Nc6 Bb5
            C65|Ruy Lopez: Berlin Defense|e4 e5 Nf3 Nc6 Bb5 Nf6 O-O
            C68|Ruy Lopez: Exchange Variation|e4 e5 Nf3 Nc6 Bb5 a6 Bxc6
            C70|Ruy Lopez: Morphy Defense|e4 e5 Nf3 Nc6 Bb5 a6
            C80|Ruy Lopez: Open|e4 e5 Nf3 Nc6 Bb5 a6 Ba4 Nf6 O-O Nxe4 d4 b5 Bb3 d5 dxe5
            C84|Ruy Lopez: Closed|e4 e5 Nf3 Nc6 Bb5 a6 Ba4 Nf6 O-O Be7
            C89|Ruy Lopez: Marshall Attack|e4 e5 Nf3 Nc6 Bb5 a6 Ba4 Nf6 O-O Be7 Re1 b5 Bb3 O-O c3 d5
            C92|Ruy Lopez: Closed|e4 e5 Nf3 Nc6 Bb5 a6 Ba4 Nf6 O-O Be7 Re1 b5 Bb3 d6 c3 O-O h3
            C45|Scotch Game|e4 e5 Nf3 Nc6 d4 exd4 Nxd4
            C45|Scotch Game: Classical Variation|e4 e5 Nf3 Nc6 d4 exd4 Nxd4 Bc5
            C45|Scotch Game: Schmidt Variation|e4 e5 Nf3 Nc6 d4 exd4 Nxd4 Nf6
            C45|Scotch Game: Mieses Variation|e4 e5 Nf3 Nc6 d4 exd4 Nxd4 Nf6 Nxc6 bxc6 e5
            A40|Queen's Pawn Game|d4
            D00|Queen's Pawn Game|d4 d5
            D02|Queen's Pawn Game: London System|d4 d5 Nf3 Nf6 Bf4 c5 e3 Nc6 Nbd2 e6 c3
            D02|London System: Poisoned Pawn Variation|d4 Nf6 Nf3 d5 Bf4 c5 e3 Qb6 Nc3
            B20|Sicilian Defense|e4 c5
            B90|Sicilian Defense: Najdorf Variation|e4 c5 Nf3 d6 d4 cxd4 Nxd4 Nf6 Nc3 a6
            B90|Sicilian Defense: Najdorf Variation, English Attack|e4 c5 Nf3 d6 d4 cxd4 Nxd4 Nf6 Nc3 a6 Be3 e5 Nb3 Be6 f3
            B90|Sicilian Defense: Najdorf Variation, Adams Attack|e4 c5 Nf3 d6 d4 cxd4 Nxd4 Nf6 Nc3 a6 h3
            B92|Sicilian Defense: Najdorf Variation, Opocensky Variation|e4 c5 Nf3 d6 d4 cxd4 Nxd4 Nf6 Nc3 a6 Be2
            C00|French Defense|e4 e6 d4 d5
            C01|French Defense: Exchange Variation|e4 e6 d4 d5 exd5
            C02|French Defense: Advance Variation|e4 e6 d4 d5 e5 c5 c3 Nc6
            C03|French Defense: Tarrasch Variation|e4 e6 d4 d5 Nd2
            C11|French Defense: Classical Variation|e4 e6 d4 d5 Nc3 Nf6
            C14|French Defense: Classical Variation|e4 e6 d4 d5 Nc3 Nf6 Bg5 Be7 e5 Nfd7 Bxe7 Qxe7
            C15|French Defense: Winawer Variation|e4 e6 d4 d5 Nc3 Bb4
            B12|Caro-Kann Defense|e4 c6 d4 d5
            B12|Caro-Kann Defense: Advance Variation|e4 c6 d4 d5 e5
            B13|Caro-Kann Defense: Exchange Variation|e4 c6 d4 d5 exd5 cxd5
            B15|Caro-Kann Defense|e4 c6 d4 d5 Nc3 dxe4
            B15|Caro-Kann Defense: Tartakower Variation|e4 c6 d4 d5 Nc3 dxe4 Nxe4 Nf6 Nxf6 exf6
            B18|Caro-Kann Defense: Classical Variation|e4 c6 d4 d5 Nd2 dxe4 Nxe4 Bf5
            D30|Queen's Gambit Declined|d4 d5 c4 e6
            D35|Queen's Gambit Declined: Normal Defense|d4 d5 c4 e6 Nc3 Nf6
            D35|Queen's Gambit Declined: Exchange Variation|d4 d5 c4 e6 Nc3 Nf6 e3 Be7 cxd5 exd5 Bd3 O-O Nf3 c6
            D37|Queen's Gambit Declined: Three Knights Variation|d4 Nf6 c4 e6 Nf3 d5 Nc3
            D53|Queen's Gambit Declined|d4 d5 c4 e6 Nc3 Nf6 Bg5 Be7 Nf3
            E61|King's Indian Defense|d4 Nf6 c4 g6 Nc3
            E70|King's Indian Defense: Normal Variation|d4 Nf6 c4 g6 Nc3 Bg7 e4 d6
            E76|King's Indian Defense: Four Pawns Attack|d4 Nf6 c4 g6 Nc3 Bg7 e4 d6 f4
            E80|King's Indian Defense: Sämisch Variation|d4 Nf6 c4 g6 Nc3 Bg7 e4 d6 f3
            E92|King's Indian Defense: Orthodox Variation|d4 Nf6 c4 g6 Nc3 Bg7 e4 d6 Nf3 O-O Be2 e5
        """.trimIndent()
    }
}
