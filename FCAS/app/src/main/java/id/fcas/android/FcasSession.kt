package id.fcas.android

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import id.fcas.core.BoardVision
import id.fcas.core.ChessGame
import id.fcas.core.ChessPosition
import id.fcas.core.MoveReview
import id.fcas.core.PositionContext
import id.fcas.core.StockfishEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

internal class FcasSession(private val app: Application) {
    data class Input(val bitmap: Bitmap, val captureGeometry: Long? = null)
    data class Study(val game: ChessGame.Imported, val positions: List<String>, val san: List<String>, val ply: Int = 0)
    data class State(
        val input: Input? = null,
        val region: BoardRegion? = null,
        val pieces: String? = null,
        val fen: String = "",
        val review: Set<Int> = emptySet(),
        val whiteAtBottom: Boolean = true,
        val turnSource: PositionContext.Source? = null,
        val busy: Boolean = false,
        val searching: Boolean = false,
        val settings: AnalysisSettings = AnalysisSettings(),
        val overlayAllowed: Boolean = false,
        val activityVisible: Boolean = false,
        val status: String? = null,
        val error: String? = null,
        val visionMs: Long? = null,
        val search: StockfishEngine.Search? = null,
        val lastMove: String? = null,
        val latestSan: String? = null,
        val feedback: String? = null,
        val record: ChessGame.Record? = null,
        val exportRecord: ChessGame.Record? = null,
        val earlierRecords: List<ChessGame.Record> = emptyList(),
        val liveGameId: Long = 0L,
        val liveRevision: Long? = null,
        val openingBook: OpeningBooks.Position? = null,
        val bookBusy: Boolean = false,
        val bookMessage: String? = null,
        val demandSquare: Int? = null,
        val reviews: List<MoveReview.Entry> = emptyList(),
        val latestReview: MoveReview.Entry? = null,
        val pgnChoices: List<ChessGame.Imported> = emptyList(),
        val study: Study? = null,
        val boardFlipped: Boolean = false
    ) {
        val turn get() = fen.substringAfter(' ', "").substringBefore(' ')
        val turnKnown get() = turn == "w" || turn == "b"
        val book get() = openingBook?.takeIf { it.fen == fen && it.engine == settings.engineChoice }

        fun ready(capture: CaptureService.State): Boolean {
            if (busy || capture.readingPreview || capture.darkCapture || (capture.active && liveGameId != capture.gameId)) return false
            if (!capture.active) return true
            if (input?.captureGeometry != null && input.bitmap !== capture.preview?.bitmap) return false
            return !capture.following || capture.stable && capture.visible && !capture.paused &&
                capture.trackedFen == fen && capture.accepted?.revision == liveRevision
        }

        fun boardPreview(capture: CaptureService.State): State {
            if (!capture.following || ready(capture)) return this
            val observed = capture.turnCandidate
            return copy(pieces = observed ?: pieces, fen = observed?.let { "${ChessPosition.placement(it)} ? - - 0 1" } ?: fen,
                review = capture.review, openingBook = null, demandSquare = null,
                lastMove = lastMove.takeIf { observed == null })
        }
    }

    private data class Request(val id: Long, val fen: String, val options: AnalysisSettings,
        val history: ChessGame.Record?, val onlyMoves: List<String>, val gameId: Long, val liveRevision: Long?) {
        fun matches(capture: CaptureService.State) =
            gameId == capture.gameId && liveRevision == capture.accepted?.revision
    }
    private data class Detection(
        val region: BoardRegion,
        val start: BoardVision.StartingPosition?,
        val whiteAtBottom: Boolean,
        val vision: BoardVision,
        val reading: BoardVision.Reading,
        val position: PositionContext.Observation,
        val opening: ChessGame.Record?,
        val elapsed: Long
    )
    private val prefs = app.getSharedPreferences("analysis", Application.MODE_PRIVATE)
    private val mutableState = MutableStateFlow(State(settings = AnalysisSettings.read(prefs),
        overlayAllowed = Settings.canDrawOverlays(app)))
    val state = mutableState.asStateFlow()
    val capture = CaptureService.state
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var calibratedVision: BoardVision? = null
    private var activeVision: BoardVision? = null
    private val genericVision by lazy {
        BoardVision.generic(app.assets.open("acas-model/model.bin").use { it.readBytes() })
    }
    private val turnText = TurnTextReader(app)
    private val speaker = MoveSpeech(app)
    private var announced: Pair<Long, String>? = null
    private var preview: CaptureService.Preview? = null
    private var retryGeometry: Long? = null
    private var previewRetries = 0
    private var reviewingCapture = false
    private var acceptedRevision = 0L
    private var readyForAuto = false
    private var wasCapturing = false
    private var recordFen: String? = null
    @Volatile private var searchId = 0L
    private var imageJob: Job? = null
    private val requests = Channel<Request>(Channel.CONFLATED)
    private var stockfish: StockfishEngine? = null
    private var policyEngine: AcasEngine? = null
    private val books = OpeningBooks(app)
    private val bookVersion = MutableStateFlow(0L)
    private var pendingReview: MoveReview.Pending? = null

    init {
        scope.launch {
            val selection = state.map { Triple(it.fen, it.settings.engineChoice, it.settings.candidates) }.distinctUntilChanged()
            combine(selection, bookVersion) { selection, _ -> selection }.collectLatest { (fen, engine, limit) ->
                val data = withContext(Dispatchers.IO) { runCatching { books.lookup(fen, engine, limit) } }
                mutableState.update { it.copy(openingBook = data.getOrNull(),
                    bookMessage = data.exceptionOrNull()?.message ?: it.bookMessage) }
            }
        }
        scope.launch {
            capture.collect { session ->
                if (session.active && session.gameId != state.value.liveGameId) resetCaptureGame(session.gameId)
                val accepted = session.accepted
                val newPosition = accepted != null && accepted.revision > acceptedRevision
                if (newPosition) {
                    acceptedRevision = accepted.revision
                    val pieces = ChessPosition.decode(accepted.fen.substringBefore(' '))
                    val previous = state.value
                    val record = session.record
                    val move = accepted.moves.lastOrNull()
                    val exactPredecessor = accepted.moves.size == 1 && accepted.beforeLastMove == previous.fen &&
                        previous.record?.seed == record?.seed &&
                        previous.record?.moves?.size == (record?.moves?.size ?: 0) - 1
                    val earlierMove = move.takeIf { exactPredecessor }
                    val rank = earlierMove?.let { played -> previous.search?.lines?.firstOrNull { it.pv.firstOrNull() == played }?.rank }
                    val san = if (accepted.beforeLastMove != null && move != null) {
                        ChessGame.san(accepted.beforeLastMove, listOf(move)).firstOrNull()
                    } else null
                    recordFen = accepted.fen
                    showReading(BoardVision.Reading(pieces, emptySet()), accepted.fen, accepted.processingMs, move = move) {
                        it.copy(record = record, exportRecord = session.exportRecord, earlierRecords = session.earlierRecords,
                            liveRevision = accepted.revision,
                            latestSan = san ?: move, feedback = rank?.let { "Sesuai kandidat $it" },
                            reviews = it.reviews.takeIf { move != null }.orEmpty())
                    }
                    if (record != null && earlierMove != null) prepareReview(previous, record.moves.size, earlierMove, san ?: earlierMove)
                } else if (session.following && session.trackedFen != null) {
                    recordFen = session.trackedFen
                    val view = state.value
                    if (view.fen != session.trackedFen || view.liveRevision != accepted?.revision) {
                        val pieces = ChessPosition.decode(session.trackedFen.substringBefore(' '))
                        showReading(BoardVision.Reading(pieces, emptySet()), session.trackedFen, move = session.record?.moves?.lastOrNull()) {
                            it.copy(record = session.record, exportRecord = session.exportRecord, earlierRecords = session.earlierRecords,
                                liveRevision = accepted?.revision)
                        }
                    } else {
                        mutableState.update { it.copy(record = session.record, exportRecord = session.exportRecord,
                            earlierRecords = session.earlierRecords) }
                    }
                }
                val next = session.preview
                if (next != null && next !== preview) {
                    preview = next
                    val input = Input(next.bitmap, next.geometry)
                    if (session.liveRegion != null && session.following) {
                        imageJob?.cancel()
                        mutableState.update { it.copy(input = input, region = session.liveRegion, busy = false,
                            whiteAtBottom = session.liveWhiteAtBottom ?: it.whiteAtBottom, status = null) }
                    } else {
                        showInput(input)
                    }
                } else if (session.following && session.liveRegion != null && session.liveRegion != state.value.region) {
                    mutableState.update { it.copy(region = session.liveRegion) }
                }
                val ready = session.following && state.value.ready(session)
                if (ready) {
                    if (!readyForAuto || newPosition) analyzeAutomatically()
                    announceResult()
                } else if (readyForAuto) {
                    speaker.stop()
                }
                if (session.paused && state.value.searching) clearPendingSearch()
                readyForAuto = ready
                if (!session.active) {
                    preview = null
                    if (wasCapturing) {
                        reviewingCapture = false
                        speaker.release()
                        if (state.value.searching) clearPendingSearch()
                        if (!state.value.activityVisible) releaseEngine() else analyzeAutomatically()
                    }
                }
                wasCapturing = session.active
            }
        }
        scope.launch {
            for (request in requests) {
                if (request.id != searchId) continue
                val outcome = runCatching { runSearch(request) }
                if (request.id == searchId && request.matches(capture.value)) {
                    mutableState.update {
                        it.copy(searching = false, search = outcome.getOrNull(), error = outcome.exceptionOrNull()?.message)
                    }
                    finishReview(outcome.getOrNull())
                    announceResult()
                }
            }
        }
    }

    private fun resetCaptureGame(gameId: Long) {
        cancelSearch()
        releaseEngine()
        imageJob?.cancel()
        calibratedVision = null
        activeVision = null
        recordFen = null
        pendingReview = null
        announced = null
        preview = null
        retryGeometry = null
        previewRetries = 0
        reviewingCapture = false
        readyForAuto = false
        mutableState.update { State(settings = it.settings, overlayAllowed = it.overlayAllowed,
            activityVisible = it.activityVisible, bookBusy = it.bookBusy, bookMessage = it.bookMessage, liveGameId = gameId) }
    }

    private fun prepareReview(previous: State, ply: Int, played: String, san: String) {
        val root = previous.search ?: return
        if (!previous.settings.feedback || previous.demandSquare != null) return
        pendingReview = MoveReview.Pending(ply, san, played, ChessGame.whiteToMove(previous.fen),
            root, previous.fen, previous.book?.moves.orEmpty().any { it.uci == played })
        finishReview(null)
    }

    private fun finishReview(search: StockfishEngine.Search?) {
        val pending = pendingReview ?: return
        val review = MoveReview.assess(pending, search) ?: return
        pendingReview = null
        mutableState.update { state ->
            state.copy(latestReview = review, reviews = (state.reviews.filterNot { it.ply == review.ply } + review).sortedBy { it.ply })
        }
    }

    fun flipDisplay() = mutableState.update { it.copy(boardFlipped = !it.boardFlipped) }

    fun openPgn(uri: Uri) {
        if (capture.value.active) return
        work("Membaca PGN…", {
            val bytes = app.contentResolver.openInputStream(uri)?.use { it.readNBytes(2 * 1024 * 1024 + 1) }
                ?: error("PGN gagal dibuka.")
            require(bytes.size <= 2 * 1024 * 1024) { "Ukuran maksimum PGN 2 MiB." }
            ChessGame.importPgn(bytes.decodeToString())
        }) { games ->
            if (games.size == 1) openGame(games.first())
            else mutableState.update { it.copy(pgnChoices = games) }
        }
    }

    fun dismissGames() = mutableState.update { it.copy(pgnChoices = emptyList()) }

    fun openGame(game: ChessGame.Imported) {
        dismissGames()
        work("Membuka partai…", {
            val positions = game.record.positions()
            require(positions.size == game.record.moves.size + 1) { "PGN memuat langkah yang tidak legal." }
            Study(game, positions, ChessGame.san(game.record.seed, game.record.moves))
        }) { study ->
            mutableState.update {
                it.copy(input = null, region = null, study = study, reviews = emptyList(), latestReview = null,
                    record = null, exportRecord = null, earlierRecords = emptyList(), boardFlipped = false, whiteAtBottom = true)
            }
            studyPly(0)
        }
    }

    fun studyPly(ply: Int) {
        val previous = state.value
        val study = previous.study ?: return
        val fen = study.positions.getOrNull(ply) ?: return
        val move = study.game.record.moves.getOrNull(ply - 1)
        val san = study.san.getOrNull(ply - 1)
        val displayRecord = study.game.record.copy(moves = study.game.record.moves.take(ply))
        recordFen = fen
        showReading(BoardVision.Reading(ChessPosition.decode(fen.substringBefore(' ')), emptySet()), fen, move = move)
        mutableState.update { it.copy(study = study.copy(ply = ply), record = displayRecord, latestSan = san,
            latestReview = it.reviews.firstOrNull { review -> review.ply == ply }) }
        if (ply == study.ply + 1 && move != null) prepareReview(previous, ply, move, san ?: move)
        analyzeAutomatically()
    }

    private suspend fun runSearch(request: Request): StockfishEngine.Search {
        val outdated = { request.id != searchId || !request.matches(capture.value) }
        val settings = request.options
        if (settings.engineChoice == EngineChoice.STOCKFISH) {
            val engine = stockfish ?: StockfishEngine(File(app.applicationInfo.nativeLibraryDir, "libfcas_stockfish.so"))
                .also { stockfish = it }
            return withContext(Dispatchers.IO) {
                engine.analyze(request.fen, settings.engine(), request.history, request.onlyMoves, outdated)
            }
        }
        val engine = policyEngine?.takeIf { it.kind == settings.engineChoice }
            ?: AcasEngine(app, settings.engineChoice).also { policyEngine = it }
        try {
            return withContext(Dispatchers.IO) {
                engine.analyze(request.fen, settings.neural(), request.history, request.onlyMoves, outdated)
            }
        } catch (failure: Exception) {
            if (failure !is java.util.concurrent.CancellationException && policyEngine === engine) {
                engine.close()
                policyEngine = null
            }
            throw failure
        }
    }

    fun importBook(uri: Uri) {
        val selected = state.value.settings.engineChoice
        editBook { books.import(uri, selected) }
    }

    fun removeBook() {
        val selected = state.value.settings.engineChoice
        editBook { books.remove(selected) }
    }

    fun useBuiltinBook() {
        val selected = state.value.settings.engineChoice
        editBook { books.selectBuiltin(selected) }
    }

    private fun editBook(operation: () -> Unit) {
        if (state.value.bookBusy) return
        mutableState.update { it.copy(bookBusy = true, bookMessage = null) }
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching(operation) }
            mutableState.update { it.copy(bookBusy = false, bookMessage = result.exceptionOrNull()?.message) }
            if (result.isSuccess) bookVersion.value++
        }
    }

    fun report(message: String) = mutableState.update { it.copy(status = message, error = null) }

    fun activityVisibility(visible: Boolean) {
        mutableState.update { it.copy(activityVisible = visible, overlayAllowed = Settings.canDrawOverlays(app)) }
        if (!visible && !capture.value.active) {
            speaker.release()
            releaseEngine()
        }
    }

    fun refreshOverlayPermission() {
        mutableState.update { it.copy(overlayAllowed = Settings.canDrawOverlays(app)) }
    }

    fun configure(transform: (AnalysisSettings) -> AnalysisSettings) {
        val previous = state.value.settings
        val next = transform(previous)
        if (previous == next) return
        next.write(prefs)
        if (previous.speech && !next.speech) speaker.release()
        val switched = previous.engineChoice != next.engineChoice
        val invalidatesSearch = switched || previous.searchConfiguration() != next.searchConfiguration() ||
            previous.movesOnDemand != next.movesOnDemand || previous.learning != next.learning
        if (invalidatesSearch) {
            pendingReview = null
            cancelSearch()
            mutableState.update {
                it.copy(settings = next, searching = false, search = null, demandSquare = null, error = null)
            }
            if (switched) releaseEngine()
            analyzeAutomatically()
            return
        }
        mutableState.update { it.copy(settings = next) }
        if (!previous.autoFollow && next.autoFollow && tryAutoFollow()) return
        if (previous.autoSearch != next.autoSearch || previous.autoSide != next.autoSide) {
            if (next.autoSearch) analyzeAutomatically()
        } else if (!previous.speech && next.speech) {
            announceResult()
        }
    }

    fun refreshCapture() {
        reviewingCapture = false
        previewRetries = 0
        CaptureService.reread()
    }

    fun newCaptureGame() = CaptureService.newGame()

    fun syncHistory() = CaptureService.syncHistory()

    fun reviewCapture() {
        reviewingCapture = true
        CaptureService.preview()
    }

    fun openImage(uri: Uri) {
        CaptureService.stop()
        work("Membuka gambar…", {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(app.contentResolver, uri)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val largest = maxOf(info.size.width, info.size.height)
                if (largest > 1600) {
                    val scale = 1600.0 / largest
                    decoder.setTargetSize((info.size.width * scale).roundToInt().coerceAtLeast(1),
                        (info.size.height * scale).roundToInt().coerceAtLeast(1))
                }
            }
        }) { showInput(Input(it)) }
    }

    fun loadFen(input: String) {
        val fen = ChessPosition.validate(input)
        imageJob?.cancel()
        recordFen = null
        mutableState.update { it.copy(input = null, region = null, record = null, exportRecord = null, earlierRecords = emptyList(), busy = false,
            study = null, reviews = emptyList(), latestReview = null) }
        showReading(BoardVision.Reading(ChessPosition.decode(fen.substringBefore(' ')), emptySet()), fen)
        analyzeAutomatically()
    }

    fun demo() {
        CaptureService.stop()
        work("Membaca gambar demo…", {
            val start = assetPixels("demo-start.png")
            val target = assetPixels("demo-position.png")
            val vision = BoardVision.calibrate(start, true)
            val began = SystemClock.elapsedRealtime()
            vision.read(target, true) to (SystemClock.elapsedRealtime() - began)
        }) { (reading, time) ->
            recordFen = null
            mutableState.update { it.copy(input = null, region = null, whiteAtBottom = true, record = null, exportRecord = null, earlierRecords = emptyList(),
                study = null, reviews = emptyList(), latestReview = null) }
            showReading(reading, "${ChessPosition.placement(reading.pieces)} w KQkq - 2 3", time)
            analyze()
        }
    }

    fun scan(region: BoardRegion) {
        val snapshot = state.value
        val input = snapshot.input ?: return
        readInput(input, region, snapshot.fen, learnOrientation = false)
    }

    fun follow(region: BoardRegion) = follow(region, verifiedPreview = false)

    private fun follow(region: BoardRegion, verifiedPreview: Boolean) {
        val view = state.value
        val input = view.input ?: return
        val session = capture.value
        val snapshot = session.preview?.takeIf { it.bitmap === input.bitmap && it.geometry == input.captureGeometry } ?: return
        val classifier = activeVision ?: return
        if (session.following || session.readingPreview || view.busy) return
        val fen = validatedFen() ?: return
        if (!region.fits(input.bitmap.width, input.bitmap.height)) {
            report("Tandai ulang batas papan sebelum mengikuti posisi.")
            return
        }
        val existing = view.record.takeIf { recordFen == fen }
        val known = view.exportRecord ?: view.record
        val earlier = (view.earlierRecords + listOfNotNull(known?.takeIf { existing == null && it.moves.isNotEmpty() })).distinct()
        if (view.fen != fen) mutableState.update { it.copy(fen = fen) }
        reviewingCapture = false
        val fallback: (() -> BoardVision)? = if (classifier === calibratedVision) ({ genericVision }) else null
        val verified = verifiedPreview && view.pieces == ChessPosition.decode(fen.substringBefore(' '))
        CaptureService.follow(CaptureService.Setup(snapshot, region, classifier, view.whiteAtBottom, fen, existing, earlier, fallback,
            known.takeIf { existing != null }, verified))
    }

    fun follow() = state.value.region?.let(::follow)

    private fun tryAutoFollow(): Boolean {
        val view = state.value
        val session = capture.value
        val geometry = view.input?.captureGeometry ?: return false
        val region = view.region ?: return false
        if (reviewingCapture || !session.active || session.following || session.preview?.geometry != geometry || !view.settings.autoFollow ||
            view.review.isNotEmpty() || view.busy || activeVision == null || !isValid(view.fen)
        ) return false
        follow(region, verifiedPreview = true)
        return true
    }

    fun orient(whiteAtBottom: Boolean) {
        if (state.value.whiteAtBottom == whiteAtBottom) return
        cancelSearch()
        mutableState.update {
            it.copy(whiteAtBottom = whiteAtBottom, fen = "", pieces = null, review = emptySet(), turnSource = null,
                status = "Orientasi papan diubah.", search = null, lastMove = null,
                searching = false, visionMs = null, error = null, latestSan = null, feedback = null)
        }
        state.value.region?.let(::scan)
    }

    fun setRegion(region: BoardRegion) {
        if (state.value.region == region) return
        cancelSearch()
        mutableState.update {
            it.copy(region = region, pieces = null, fen = "", review = emptySet(), turnSource = null,
                status = "Area papan diperbarui.",
                search = null, searching = false, lastMove = null, visionMs = null, error = null,
                latestSan = null, feedback = null)
        }
    }

    fun detectAgain() = state.value.input?.let(::showInput)

    fun editFen(fen: String) {
        cancelSearch()
        mutableState.update { previous ->
            val pieces = runCatching { ChessPosition.decode(fen.trim().substringBefore(' ')) }.getOrNull()
            previous.copy(fen = fen, pieces = pieces ?: previous.pieces, turnSource = null,
                review = if (pieces != null && pieces != previous.pieces) emptySet() else previous.review,
                search = null, searching = false, error = null, lastMove = null, latestSan = null, feedback = null)
        }
    }

    fun selectTurn(turn: String, observed: String? = null) {
        if (capture.value.following) {
            val candidate = observed ?: return
            turn.singleOrNull()?.let { CaptureService.selectTurn(candidate, it) }
            return
        }
        val snapshot = state.value
        val pieces = snapshot.pieces ?: return
        val fields = snapshot.fen.trim().split(Regex("\\s+")).toMutableList()
        val fen = if (fields.size == 6) {
            fields[1] = turn
            fields.joinToString(" ")
        } else "${ChessPosition.placement(pieces)} $turn - - 0 1"
        editFen(fen)
        if (!tryAutoFollow()) analyzeAutomatically()
    }

    fun replacePiece(index: Int, piece: Char) {
        val snapshot = state.value
        val current = snapshot.pieces ?: return
        val edited = current.toCharArray().apply { this[index] = piece }.concatToString()
        val rest = snapshot.fen.trim().substringAfter(' ', "? - - 0 1")
        editFen("${ChessPosition.placement(edited)} $rest")
        mutableState.update { it.copy(review = snapshot.review - index) }
        if (!tryAutoFollow()) analyzeAutomatically()
    }

    fun validatedFen(): String? {
        val fen = state.value.fen
        if (fen.trim().split(Regex("\\s+")).getOrNull(1) == "?") {
            mutableState.update { it.copy(error = "Pilih Putih jalan atau Hitam jalan untuk melanjutkan.") }
            return null
        }
        return runCatching { ChessPosition.validate(fen) }
            .onFailure { error -> mutableState.update { it.copy(error = error.message) } }.getOrNull()
    }

    fun analyze() = requestSearch(null)

    fun analyzePiece(square: Int) = requestSearch(square)

    private fun requestSearch(square: Int?) {
        val session = capture.value
        if (!state.value.ready(session)) return
        val fen = validatedFen() ?: return
        val onlyMoves = square?.let { ChessGame.movesFrom(fen, it) }.orEmpty()
        if (square != null && onlyMoves.isEmpty()) return
        cancelSearch()
        val view = state.value
        val history = view.record.takeIf { recordFen == fen }
        mutableState.update { it.copy(searching = true, search = null, error = null, demandSquare = square) }
        requests.trySend(Request(searchId, fen, view.settings, history, onlyMoves, session.gameId, session.accepted?.revision))
    }

    private fun analyzeAutomatically() {
        val view = state.value
        val session = capture.value
        if ((!view.activityVisible && !session.active) || !view.ready(session) || !view.settings.autoSearch ||
            (view.settings.movesOnDemand && !view.settings.learning) ||
            view.search != null || view.searching || !view.turnKnown || view.review.isNotEmpty() ||
            (!view.settings.learning && !view.settings.autoSide.includes(ChessGame.whiteToMove(view.fen))) || !isValid(view.fen)
        ) return
        analyze()
    }

    private fun isValid(fen: String) = runCatching { ChessPosition.validate(fen) }.isSuccess

    private fun announceResult() {
        val view = state.value
        val session = capture.value
        val move = view.search?.bestMove ?: return
        val id = searchId to move
        if (!view.settings.speech || view.settings.learning || view.settings.hint != AnalysisSettings.Hint.FULL ||
            !view.ready(session) || (!view.activityVisible && (!session.active || !session.visible)) ||
            id == announced
        ) return
        announced = id
        speaker.say(move, view.settings.speechRate.value)
    }

    private fun cancelSearch() {
        searchId++
        if (state.value.settings.speech) speaker.stop()
    }

    private fun clearPendingSearch(clearResult: Boolean = false) {
        cancelSearch()
        mutableState.update {
            it.copy(searching = false, search = if (clearResult) null else it.search,
                demandSquare = if (clearResult) null else it.demandSquare)
        }
    }

    private fun releaseEngine() {
        if (state.value.searching) clearPendingSearch()
        stockfish?.close()
        stockfish = null
        policyEngine?.close()
        policyEngine = null
    }

    private fun showInput(input: Input) {
        val previous = state.value
        val sameSource = previous.input === input || input.captureGeometry != null &&
            input.captureGeometry == previous.input?.captureGeometry
        cancelSearch()
        activeVision = null
        if (input.captureGeometry == null) recordFen = null
        mutableState.update {
            it.copy(input = input, region = null, pieces = null, fen = "", review = emptySet(), turnSource = null,
                search = null, searching = false, status = null, visionMs = null, lastMove = null, error = null,
                latestSan = null, feedback = null, record = it.record.takeIf { input.captureGeometry != null },
                exportRecord = it.exportRecord.takeIf { input.captureGeometry != null }, study = null,
                earlierRecords = it.earlierRecords.takeIf { input.captureGeometry != null }.orEmpty(), liveRevision = null,
                reviews = it.reviews.takeIf { input.captureGeometry != null }.orEmpty(), latestReview = null)
        }
        val previousFen = if (sameSource) previous.fen else recordFen.takeIf { input.captureGeometry != null }
        readInput(input, null, previousFen, learnOrientation = true)
    }

    private fun readInput(input: Input, supplied: BoardRegion?, previousFen: String?, learnOrientation: Boolean) {
        val prior = calibratedVision
        val orientation = state.value.whiteAtBottom
        val sourceFen = previousFen?.takeUnless(String::isBlank) ?: recordFen.takeIf { input.captureGeometry != null }
        work(if (supplied == null) "Mencari papan 8×8…" else "Membaca posisi…", {
            val began = SystemClock.elapsedRealtime()
            val region = supplied ?: BoardRegion.detect(input.bitmap)
            region?.let {
                val pixels = it.read(input.bitmap)
                val start = if (learnOrientation) BoardVision.recognizeStartingPosition(pixels) { genericVision } else null
                val (vision, raw) = if (start != null) start.vision to BoardVision.Reading(BoardVision.START, emptySet())
                    else readPieces(pixels, orientation, prior)
                val source = if (start == null) genericVision.verifySource(pixels, raw, orientation, learnOrientation)
                    else BoardVision.SourceReading(raw, start.whiteAtBottom)
                val (reading, side) = source
                val backgrounds = BoardVision.backgroundColors(pixels, side)
                val opening = if (learnOrientation && input.captureGeometry != null && sourceFen == null && start == null)
                    PositionContext.firstMove(reading, backgrounds) else null
                val elapsed = SystemClock.elapsedRealtime() - began
                val samePlacement = sourceFen?.let { runCatching { ChessPosition.validate(it) }.getOrNull() }
                    ?.substringBefore(' ') == ChessPosition.placement(reading.pieces)
                val isStart = reading.pieces == BoardVision.START
                val verifiedStart = isStart && start != null && sourceFen == null
                val position = if (opening != null) {
                    PositionContext.Observation(opening.positions().last(), PositionContext.Source.OPENING)
                } else {
                    val label = if (verifiedStart || samePlacement) null else turnText.read(input.bitmap, it)
                    PositionContext.observe(reading, backgrounds, label, sourceFen, verifiedStart)
                }
                Detection(it, start, side, vision, reading, position, opening, elapsed)
            }
        }) { found ->
            if (state.value.input !== input) return@work
            if (found == null) {
                report("Papan belum terdeteksi. Perbesar papan sumber atau sesuaikan batas gambar.")
                retryPreview(input)
                return@work
            }
            activeVision = found.vision
            val start = found.start
            if (start != null) calibratedVision = start.vision
            val opening = found.opening
            if (opening != null) recordFen = found.position.fen
            showReading(found.reading, found.position.fen, found.elapsed, move = opening?.moves?.lastOrNull(),
                source = found.position.source) {
                it.copy(region = found.region, whiteAtBottom = found.whiteAtBottom, record = opening ?: it.record,
                    exportRecord = opening ?: it.exportRecord)
            }
            if (start != null || opening != null) {
                val label = if (start != null) "Posisi awal" else "Langkah pembuka"
                val side = if (found.whiteAtBottom) "Putih" else "Hitam"
                report("$label terdeteksi · $side di bawah.")
            }
            if (!tryAutoFollow()) analyzeAutomatically()
        }
    }

    private fun retryPreview(input: Input) {
        val geometry = input.captureGeometry ?: return
        if (retryGeometry != geometry) {
            retryGeometry = geometry
            previewRetries = 0
        }
        if (!state.value.settings.autoFollow || previewRetries >= 4) return
        previewRetries++
        scope.launch {
            delay(850)
            val session = capture.value
            if (state.value.input === input && session.active && !session.following && state.value.region == null) {
                CaptureService.retryPreview()
            }
        }
    }

    private fun readPieces(pixels: IntArray, whiteAtBottom: Boolean, prior: BoardVision?): Pair<BoardVision, BoardVision.Reading> {
        if (prior == null) return genericVision to genericVision.read(pixels, whiteAtBottom)
        val learned = prior.read(pixels, whiteAtBottom)
        if (learned.reviewSquares.size <= 4 && plausible(learned)) return prior to learned
        val generic = genericVision.read(pixels, whiteAtBottom)
        return if (plausible(generic) && (!plausible(learned) || generic.reviewSquares.size < learned.reviewSquares.size)) {
            genericVision to generic
        } else prior to learned
    }

    private fun plausible(reading: BoardVision.Reading): Boolean {
        val placement = ChessPosition.placement(reading.pieces)
        return listOf('w', 'b').any { runCatching { ChessPosition.validate("$placement $it - - 0 1") }.isSuccess }
    }

    private fun showReading(reading: BoardVision.Reading, fen: String, time: Long? = null,
        move: String? = null, source: PositionContext.Source? = null, update: (State) -> State = { it }) {
        cancelSearch()
        pendingReview = null
        mutableState.update {
            update(it.copy(pieces = reading.pieces, fen = fen, review = reading.reviewSquares, searching = false,
                search = null, error = null, visionMs = time, lastMove = move, turnSource = source,
                latestSan = null, feedback = null, demandSquare = null, latestReview = null,
                liveRevision = null, status = if (reading.reviewSquares.isEmpty()) null else "Periksa ${reading.reviewSquares.size} petak bertanda."))
        }
    }

    private fun assetPixels(name: String): IntArray {
        val bitmap = app.assets.open(name).use(BitmapFactory::decodeStream)
        return try { BoardRegion(0, 0, bitmap.width).read(bitmap) } finally { bitmap.recycle() }
    }

    private fun <T> work(status: String, block: () -> T, success: (T) -> Unit) {
        imageJob?.cancel()
        mutableState.update { it.copy(busy = true, status = status, error = null) }
        imageJob = scope.launch {
            val outcome = withContext(Dispatchers.Default) { runCatching(block) }
            mutableState.update { it.copy(busy = false, status = null) }
            outcome.onSuccess(success).onFailure { error -> report(error.message ?: "Pembacaan gagal. Coba lagi.") }
        }
    }

}
