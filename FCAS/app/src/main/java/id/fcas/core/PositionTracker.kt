package id.fcas.core

import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.CastleRight
import com.github.bhlangonijr.chesslib.Piece
import com.github.bhlangonijr.chesslib.Side
import com.github.bhlangonijr.chesslib.move.Move

/** Reconciles the most recent reading against a verified position and its move history. */
class PositionTracker(
    seed: String,
    initialRecord: ChessGame.Record? = null,
    priorRecords: List<ChessGame.Record> = emptyList(),
    knownContinuation: ChessGame.Record? = null
) {
    enum class Status { UNCHANGED, WAITING, UNCERTAIN, UNMATCHED, NEEDS_TURN, HISTORY_WAIT, RESTORED, ACCEPTED, RESYNCED }
    data class Update(
        val status: Status,
        val fen: String? = null,
        val moves: List<String> = emptyList(),
        val beforeLastMove: String? = null,
        val review: Set<Int> = emptySet()
    ) {
        val move get() = moves.lastOrNull()
    }

    private data class Candidate(
        var reading: BoardVision.Reading,
        val firstSeenMs: Long,
        val disputed: Set<Int>,
        var resolved: Update? = null,
        var ambiguousAt: Int? = null,
        var lastHint: PositionContext.LastMove? = null,
        var sharedFen: String? = null
    )
    private data class Continuation(val moves: List<Move>? = null, val ambiguousAt: Int? = null,
        val sharedFen: String? = null, val exhausted: Boolean = false)
    private data class Checkpoint(val line: ChessGame.Record, val ply: Int, val fen: String) {
        val lastMove get() = line.moves.getOrNull(ply - 1)
        fun prefix() = line.copy(moves = line.moves.take(ply))
    }

    private val board = Board().apply { loadFromFen(ChessPosition.validate(seed)) }
    var pieces: String = ChessPosition.decode(board.fen.substringBefore(' '))
        private set
    val fen get() = board.fen
    var record: ChessGame.Record = initialRecord ?: ChessGame.Record(seed, emptyList())
        private set
    var earlierRecords = priorRecords
        private set
    private var recordedContinuation = knownContinuation?.takeIf { record.isPrefixOf(it) && it != record }
    val exportRecord get() = recordedContinuation ?: record
    private var history: List<Checkpoint>? = null
    private var historyStart: String? = null
    val syncingHistory get() = history != null
    private var candidate: Candidate? = null
    private var lastFrame = Long.MIN_VALUE
    private var lastFrameMs = 0L

    val turnCandidate get() = candidate?.takeIf { it.resolved?.status == Status.NEEDS_TURN }?.reading?.pieces
    val nextCheckMs: Long?
        get() = candidate?.let {
            when (it.resolved?.status) {
                null -> lastFrameMs + QUIET_MS
                Status.UNMATCHED -> it.firstSeenMs + RESYNC_MS
                else -> null
            }
        }

    fun observe(
        reading: BoardVision.Reading,
        frame: Long,
        nowMs: Long = System.nanoTime() / 1_000_000,
        backgrounds: (() -> IntArray)? = null
    ): Update {
        if (frame <= lastFrame) return Update(Status.WAITING)
        lastFrame = frame
        lastFrameMs = nowMs
        val observed = if (!syncingHistory && reading.reviewSquares.isNotEmpty() && reading.pieces != pieces) {
            PositionContext.reconcileCastle(pieces, reading) { uci -> board.legalMoves().any { it.toString() == uci } }
                ?: reading
        } else reading
        if (!syncingHistory && (observed.pieces == pieces || unchangedKingColor(observed))) {
            resetCandidate()
            return Update(Status.UNCHANGED)
        }
        val uncertain = observed.reviewSquares.filterTo(mutableSetOf()) { observed.pieces[it] != pieces[it] }
        val supported = uncertain.size in 1..4 && uncertain.all { observed.alternatives[it].orEmpty().size >= 2 } &&
            observed.pieces.indices.any { it !in observed.reviewSquares && observed.pieces[it] != pieces[it] }
        if (uncertain.isNotEmpty() && (!supported || syncingHistory)) {
            resetCandidate()
            return Update(Status.UNCERTAIN, review = uncertain)
        }
        val previous = candidate
        if (previous == null || observed.pieces != previous.reading.pieces || uncertain != previous.disputed ||
            uncertain.any { observed.alternatives[it] != previous.reading.alternatives[it] }) {
            candidate = Candidate(observed, nowMs, uncertain)
            return Update(Status.WAITING)
        }
        previous.reading = observed
        return resolve(previous, nowMs, backgrounds)
    }

    private fun unchangedKingColor(reading: BoardVision.Reading): Boolean {
        val square = reading.reviewSquares.filter { reading.pieces[it] != pieces[it] }.singleOrNull() ?: return false
        val previous = pieces[square]
        val observed = reading.pieces[square]
        return previous in "Kk" && observed in "Kk" && previous in reading.alternatives[square].orEmpty() &&
            reading.pieces.count { it == observed } == 2 &&
            pieces.indices.all { it == square || pieces[it] == reading.pieces[it] }
    }

    /** Confirms the latest captured frame after a quiet interval, even if the source stops drawing. */
    fun settle(frame: Long, nowMs: Long, backgrounds: (() -> IntArray)? = null): Update? {
        if (frame != lastFrame || nowMs < (nextCheckMs ?: return null)) return null
        return resolve(checkNotNull(candidate), nowMs, backgrounds)
    }

    fun selectTurn(expected: String, turn: Char): Update? {
        if (turnCandidate != expected || turn !in "wb") return null
        val snapshot = candidate?.resolved?.fen ?: return null
        val fen = runCatching { ChessPosition.validate(snapshot.replace(" ? ", " $turn ")) }.getOrNull() ?: return null
        return resync(fen)
    }

    fun resetCandidate() {
        candidate = null
    }

    fun restartObservation() {
        resetCandidate()
        lastFrame = Long.MIN_VALUE
    }

    fun toggleHistorySync(waitForSourceMove: Boolean = false) {
        history = if (history != null) null else (earlierRecords + exportRecord).distinct().flatMap { line ->
            line.positions().mapIndexed { index, fen -> Checkpoint(line, index, fen) }
        }
        historyStart = pieces.takeIf { syncingHistory && waitForSourceMove }
        restartObservation()
    }

    private fun resolve(snapshot: Candidate, nowMs: Long, backgrounds: (() -> IntArray)?): Update {
        val reading = snapshot.reading
        val hint by lazy {
            backgrounds?.let { PositionContext.highlightedMove(reading, it()) }
                ?: PositionContext.castleTransition(pieces, reading)
        }
        history?.let { anchors ->
            if (historyStart == reading.pieces) return Update(Status.HISTORY_WAIT).also { snapshot.resolved = it }
            historyStart = null
            val placement = ChessPosition.placement(reading.pieces)
            val candidates = anchors.filter { it.fen.substringBefore(' ') == placement }
                .distinctBy { it.fen to it.prefix() }
            val anchor = candidates.singleOrNull()
                ?: candidates.filter { it.lastMove?.let { move -> hint?.matches(move) } == true }.singleOrNull()
            if (anchor != null) return restore(anchor)
            return Update(Status.HISTORY_WAIT).also { snapshot.resolved = it }
        }
        if (snapshot.resolved == null) {
            if (snapshot.disputed.isNotEmpty()) return matchDisputed(snapshot, hint)
            val path = matchingMoves(reading.pieces)
            path.moves?.let { return accept(it) }
            snapshot.ambiguousAt = path.ambiguousAt
            snapshot.sharedFen = path.sharedFen
            snapshot.resolved = Update(Status.UNMATCHED)
        }
        snapshot.ambiguousAt?.let { depth ->
            val mark = hint
            if (mark != null && mark != snapshot.lastHint) {
                snapshot.lastHint = mark
                val path = matchingMoves(reading.pieces, depth, mark)
                path.moves?.let { return accept(it) }
                if (path.sharedFen != null) snapshot.sharedFen = path.sharedFen
            }
        }
        val ruling = checkNotNull(snapshot.resolved)
        if (ruling.status !in setOf(Status.UNMATCHED, Status.NEEDS_TURN) ||
            backgrounds == null || nowMs < snapshot.firstSeenMs + RESYNC_MS) return ruling
        snapshot.sharedFen?.let { return resync(it) }
        val observation = PositionContext.observe(reading, hint, null, null)
        val position = observation.fen
        if (runCatching { ChessPosition.validate(position) }.isSuccess) return resync(position)
        val validPlacement = listOf('w', 'b').any {
            runCatching { ChessPosition.validate(position.replace(" ? ", " $it ")) }.isSuccess
        }
        val update = if (validPlacement) Update(Status.NEEDS_TURN, position) else Update(Status.UNCERTAIN)
        snapshot.resolved = update
        return update
    }

    private fun matchDisputed(snapshot: Candidate, hint: PositionContext.LastMove?): Update {
        if (snapshot.disputed.size > 1) {
            val reading = snapshot.reading
            val matches = board.legalMoves().filter { move ->
                check(board.doMove(move))
                try {
                    val position = ChessPosition.decode(board.fen.substringBefore(' '))
                    position.indices.all { square ->
                        if (square in snapshot.disputed) position[square] in reading.alternatives.getValue(square)
                        else position[square] == reading.pieces[square]
                    }
                } finally {
                    board.undoMove()
                }
            }
            val move = matches.singleOrNull() ?: matches.filter { hint?.matches(it.toString()) == true }.singleOrNull()
            if (move != null) return accept(listOf(move))
            return Update(Status.UNCERTAIN, review = snapshot.disputed).also { snapshot.resolved = it }
        }
        val square = snapshot.disputed.single()
        val positions = checkNotNull(snapshot.reading.alternatives[square]).map { possible ->
            snapshot.reading.pieces.replaceRange(square, square + 1, possible.toString())
        }
        val matches = positions.map { placement ->
            val result = matchingMoves(placement)
            if (result.ambiguousAt == null || hint == null) result else {
                val narrowed = matchingMoves(placement, result.ambiguousAt, hint)
                if (narrowed.moves != null || narrowed.ambiguousAt != null || narrowed.exhausted) narrowed else result
            }
        }
        if (matches.none { it.exhausted }) {
            val match = matches.filter { it.moves != null || it.ambiguousAt != null }.singleOrNull()
            match?.moves?.let { return accept(it) }
            match?.sharedFen?.let { return resync(it) }
        }
        return Update(Status.UNCERTAIN, review = snapshot.disputed).also { snapshot.resolved = it }
    }

    private fun accept(continuation: List<Move>): Update {
        var beforeLastMove: String? = null
        continuation.forEachIndexed { index, move ->
            if (index == continuation.lastIndex) beforeLastMove = board.fen
            check(board.doMove(move))
        }
        pieces = ChessPosition.decode(board.fen.substringBefore(' '))
        resetCandidate()
        val moves = continuation.map(Move::toString)
        record = record.copy(moves = record.moves + moves)
        recordedContinuation?.let { known ->
            val followsKnown = record.isPrefixOf(known)
            if (!followsKnown) archive(known)
            if (known == record || !followsKnown) recordedContinuation = null
        }
        return Update(Status.ACCEPTED, board.fen, moves, beforeLastMove)
    }

    private fun restore(anchor: Checkpoint): Update {
        val active = exportRecord
        earlierRecords = earlierRecords.filterNot { it == anchor.line }
        if (active != anchor.line) archive(active)
        board.loadFromFen(anchor.fen)
        pieces = ChessPosition.decode(board.fen.substringBefore(' '))
        record = anchor.prefix()
        recordedContinuation = anchor.line.takeIf { it != record }
        history = null
        historyStart = null
        resetCandidate()
        return Update(Status.RESTORED, board.fen)
    }

    private fun resync(position: String): Update {
        archive(exportRecord)
        board.loadFromFen(position)
        pieces = ChessPosition.decode(board.fen.substringBefore(' '))
        record = ChessGame.Record(board.fen, emptyList())
        recordedContinuation = null
        resetCandidate()
        return Update(Status.RESYNCED, board.fen)
    }

    private fun archive(line: ChessGame.Record) {
        if (line.moves.isNotEmpty() && line !in earlierRecords) earlierRecords = earlierRecords + line
    }

    private fun ChessGame.Record.isPrefixOf(other: ChessGame.Record) =
        seed == other.seed && moves.size <= other.moves.size && moves.indices.all { moves[it] == other.moves[it] }

    private fun matchingMoves(placement: String, depth: Int? = null, hint: PositionContext.LastMove? = null): Continuation {
        val target = LongArray(Piece.NONE.ordinal)
        placement.forEachIndexed { index, symbol ->
            if (symbol != '.') {
                val piece = checkNotNull(Piece.fromFenSymbol(symbol.toString()))
                target[piece.ordinal] = target[piece.ordinal] or (1L shl ((7 - index / 8) * 8 + index % 8))
            }
        }
        val goal = Goal(target)
        val path = ArrayList<Move>(MAX_PLIES)
        var remaining = NODE_BUDGET
        var match: List<Move>? = null
        var ambiguous = false
        var sharedFen: String? = null

        fun search(plies: Int) {
            if ((ambiguous && sharedFen == null) || --remaining < 0) return
            if (!canReach(goal, plies)) return
            if (plies == 0) {
                if (board.bitboard == goal.occupied && (hint == null || hint.matches(path.last().toString()))) {
                    if (match == null) {
                        match = path.toList()
                        sharedFen = board.fen
                    } else {
                        ambiguous = true
                        if (board.fen != sharedFen) sharedFen = null
                    }
                }
                return
            }
            for (move in board.legalMoves()) {
                check(board.doMove(move))
                path.add(move)
                try {
                    search(plies - 1)
                } finally {
                    path.removeAt(path.lastIndex)
                    board.undoMove()
                }
                if ((ambiguous && sharedFen == null) || remaining < 0) return
            }
        }

        for (plies in (depth ?: 1)..(depth ?: MAX_PLIES)) {
            search(plies)
            if (ambiguous) return Continuation(ambiguousAt = plies, sharedFen = sharedFen.takeIf { remaining >= 0 })
            if (remaining < 0) return Continuation(exhausted = true)
            if (match != null) return Continuation(match)
        }
        return Continuation()
    }

    private class Goal(val masks: LongArray) {
        val occupied = masks.fold(0L, Long::or)
        val whiteCount = WHITE_PIECES.sumOf { java.lang.Long.bitCount(masks[it.ordinal]) }
        val blackCount = BLACK_PIECES.sumOf { java.lang.Long.bitCount(masks[it.ordinal]) }
        val whiteCastle = castleFits(Piece.WHITE_KING, Piece.WHITE_ROOK, 0)
        val blackCastle = castleFits(Piece.BLACK_KING, Piece.BLACK_ROOK, 56)

        private fun castleFits(king: Piece, rook: Piece, offset: Int): Boolean =
            (has(king, offset + 6) && has(rook, offset + 5)) || (has(king, offset + 2) && has(rook, offset + 3))

        private fun has(piece: Piece, square: Int) = masks[piece.ordinal] and (1L shl square) != 0L
    }

    // A move can add one piece to its target square, or two when castling into
    // both target squares. Each move can also remove at most one opposing piece.
    private fun canReach(goal: Goal, plies: Int): Boolean {
        val white = (plies + if (board.sideToMove == Side.WHITE) 1 else 0) / 2
        val black = plies - white
        val whiteCount = java.lang.Long.bitCount(board.getBitboard(Side.WHITE))
        val blackCount = java.lang.Long.bitCount(board.getBitboard(Side.BLACK))
        if (whiteCount !in goal.whiteCount..(goal.whiteCount + black) ||
            blackCount !in goal.blackCount..(goal.blackCount + white)) return false

        var whiteMissing = 0
        var blackMissing = 0
        for (piece in PIECES) {
            val missing = java.lang.Long.bitCount(goal.masks[piece.ordinal] and board.getBitboard(piece).inv())
            if (piece.pieceSide == Side.WHITE) whiteMissing += missing else blackMissing += missing
        }
        return whiteMissing <= white + castleAllowance(Side.WHITE, white, goal.whiteCastle) &&
            blackMissing <= black + castleAllowance(Side.BLACK, black, goal.blackCastle)
    }

    private fun castleAllowance(side: Side, moves: Int, castleFits: Boolean) =
        if (moves > 0 && castleFits && board.getCastleRight(side) != CastleRight.NONE) 1 else 0

    companion object {
        const val QUIET_MS = 145L
        const val RESYNC_MS = 480L
        private const val MAX_PLIES = 4
        private const val NODE_BUDGET = 5_000
        private val PIECES = Piece.values().filter { it != Piece.NONE }
        private val WHITE_PIECES = PIECES.filter { it.pieceSide == Side.WHITE }
        private val BLACK_PIECES = PIECES.filter { it.pieceSide == Side.BLACK }
    }
}
