package id.fcas.android

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import id.fcas.core.ChessGame
import id.fcas.core.ChessPosition
import id.fcas.core.PositionTracker
import kotlin.math.abs
import kotlin.math.roundToInt

/** A capture-owned window whose main surface is a square board. */
internal class FloatingPanel(context: Context, private val model: FcasSession) {
    private enum class Content { BOARD, ENGINE, SETTINGS }

    private val display = checkNotNull(context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY))
    private val windowContext = context.createDisplayContext(display)
        .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    private val window = windowContext.getSystemService(WindowManager::class.java)
    @Suppress("RtlHardcoded")
    private val params = WindowManager.LayoutParams(
        dp(PanelGeometry.DEFAULT_WIDTH), dp(PanelGeometry.DEFAULT_HEIGHT),
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.LEFT
        fitInsetsTypes = 0
        x = dp(10)
        y = dp(24)
        title = "F.C.A.S."
    }
    private val main = Handler(Looper.getMainLooper())
    private val slop = ViewConfiguration.get(windowContext).scaledTouchSlop
    private var added = false
    private var expanded = true
    private var content = Content.BOARD
    private var frame: PanelGeometry.Frame? = null
    private var draft: AnalysisSettings? = null
    private var current: Pair<FcasSession.State, CaptureService.State>? = null
    private var primaryAction: () -> Unit = {}
    private var replay: ChessGame.Record? = null
    private var replayAnchor: String? = null
    private var timeline = emptyList<String>()
    private var notation = emptyList<String>()
    private var ply = 0
    private var playing = false
    private val playback = object : Runnable {
        override fun run() {
            if (playing && ply < timeline.lastIndex) ply++
            if (ply >= timeline.lastIndex) playing = false
            update()
            if (playing) main.postDelayed(this, 850)
        }
    }

    private val container = column().apply {
        background = GradientDrawable().apply {
            setColor(SURFACE)
            cornerRadius = dp(12).toFloat()
            setStroke(dp(1), 0xff627460.toInt())
        }
        setPadding(dp(3), 0, dp(3), 0)
        elevation = dp(4).toFloat()
    }
    private val header = row()
    private val grip = button("⠿", "Geser panel. Ketuk untuk menempelkan atau melepas panel dari tepi bawah.") {
        change { it.copy(panelDocked = !it.panelDocked) }
    }
    private val engine = button("", "Pilih engine") { show(Content.ENGINE) }.apply { gravity = Gravity.CENTER_VERTICAL }
    private val gear = button("⚙", "Setelan floating panel") { show(Content.SETTINGS) }
    private val fold = button("⌃", "Ringkas panel") {
        expanded = !expanded
        content = Content.BOARD
        if (!expanded) stopPlayback()
        update()
    }
    private val close = button("×", "Sembunyikan panel") { model.configure { it.copy(overlay = false) } }

    private val body = FrameLayout(windowContext)
    private val boardRow = row().apply { gravity = Gravity.CENTER }
    private val board = BoardView(windowContext)
    private val rail = EvaluationBar(windowContext).apply { vertical = true }
    private val textBody = column().apply {
        gravity = Gravity.CENTER
        setPadding(dp(10), dp(4), dp(10), dp(4))
    }
    private val message = label("", 15f, TEXT, bold = true).apply {
        gravity = Gravity.CENTER
        maxLines = 3
    }
    private val meter = EvaluationBar(windowContext)
    private val footer = row()
    private val detail = label("", 11f, SUBTLE)
    private val primary = button("", "") { primaryAction() }
    private val replayButton = button("↦", "Putar variasi") { beginReplay() }
    private val previous = button("‹", "Langkah sebelumnya") { step(-1) }
    private val play = button("▷", "Putar atau jeda variasi") {
        if (playing) stopPlayback() else play()
        update()
    }
    private val next = button("›", "Langkah berikutnya") { step(1) }
    private val live = button("×", "Kembali ke papan sumber") {
        resetReplay()
        update()
    }
    private val white = button("Putih", "Giliran putih") { model.selectTurn("w", current?.second?.turnCandidate) }
    private val black = button("Hitam", "Giliran hitam") { model.selectTurn("b", current?.second?.turnCandidate) }
    private val resize = button("◢", "Seret sudut kanan bawah untuk mengubah ukuran panel") { show(Content.SETTINGS) }

    private val engineList = column()
    private val engineChoices = EngineChoice.entries.associateWith { kind ->
        button(kind.label, "Pilih ${kind.label}") {
            content = Content.BOARD
            change { it.copy(engineChoice = kind) }
        }
    }
    private val settingsList = column()
    private val settingsScroll = ScrollView(windowContext).apply { addView(settingsList) }
    private val boardToggle = toggle("Papan") { it.copy(panelBoard = !it.panelBoard) }
    private val evaluationToggle = toggle("Evaluasi") { it.copy(panelEvaluation = !it.panelEvaluation) }
    private val notationToggle = toggle("Notasi SAN") { it.copy(panelSan = !it.panelSan) }
    private val dockToggle = toggle("Tempel bawah") { it.copy(panelDocked = !it.panelDocked) }
    private val resetSize = button("Ukuran awal", "Pulihkan ukuran panel") {
        change { it.copy(panelWidth = PanelGeometry.DEFAULT_WIDTH, panelHeight = PanelGeometry.DEFAULT_HEIGHT) }
    }
    private val analyze = button("Hitung", "Analisis posisi ini", model::analyze)
    private val refresh = button("Baca ulang", "Baca ulang papan dan lanjutkan riwayat") {
        show(Content.BOARD)
        model.refreshCapture()
    }
    private val newGame = button("Partai baru", "Mulai riwayat dan engine baru untuk papan yang sedang dibuka") {
        show(Content.BOARD)
        model.newCaptureGame()
    }
    private val history = button("Cocokkan riwayat", "Sinkronkan dari posisi terdahulu pada papan sumber") {
        show(Content.BOARD)
        model.syncHistory()
    }
    private val flip = button("Balik papan", "Balik tampilan papan", model::flipDisplay)
    private val sourceOrientation = button("Balik sumber", "Balik orientasi sumber") { model.orient(!model.state.value.whiteAtBottom) }
    private val app = button("Buka aplikasi", "Buka F.C.A.S.", ::openApp)
    private val finish = button("Akhiri sesi", "Akhiri tangkapan layar", CaptureService::stop)
    private val errorDetail = label("", 11f, SUBTLE).apply { maxLines = 6 }

    init {
        header.addView(grip, LinearLayout.LayoutParams(dp(33), -1))
        header.addView(engine, LinearLayout.LayoutParams(0, -1, 1f))
        listOf(gear, fold, close).forEach { header.addView(it, LinearLayout.LayoutParams(dp(29), -1)) }
        container.addView(header, LinearLayout.LayoutParams(-1, dp(32)))

        boardRow.addView(board, LinearLayout.LayoutParams(dp(124), dp(124)))
        boardRow.addView(rail, LinearLayout.LayoutParams(dp(8), dp(124)).apply { marginStart = dp(4) })
        body.addView(boardRow, FrameLayout.LayoutParams(-1, -1))
        textBody.addView(message, LinearLayout.LayoutParams(-1, -2))
        textBody.addView(meter, LinearLayout.LayoutParams(-1, dp(8)).apply { topMargin = dp(5) })
        body.addView(textBody, FrameLayout.LayoutParams(-1, -1))
        body.addView(engineList, FrameLayout.LayoutParams(-1, -1))
        engineChoices.values.forEach { engineList.addView(it, LinearLayout.LayoutParams(-1, dp(35))) }
        body.addView(settingsScroll, FrameLayout.LayoutParams(-1, -1))
        settingsList.addView(optionRow(boardToggle, evaluationToggle))
        settingsList.addView(optionRow(notationToggle, dockToggle))
        settingsList.addView(optionRow(resetSize, flip))
        settingsList.addView(optionRow(analyze, refresh))
        settingsList.addView(optionRow(app, newGame))
        settingsList.addView(optionRow(history))
        settingsList.addView(optionRow(finish))
        settingsList.addView(sourceOrientation, LinearLayout.LayoutParams(-1, dp(36)))
        settingsList.addView(errorDetail, LinearLayout.LayoutParams(-1, -2))
        container.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))

        footer.addView(detail, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(5) })
        listOf(primary, replayButton, previous, play, next, live).forEach { footer.addView(it, LinearLayout.LayoutParams(dp(27), -1)) }
        listOf(white, black).forEach { footer.addView(it, LinearLayout.LayoutParams(dp(43), -1)) }
        footer.addView(resize, LinearLayout.LayoutParams(dp(30), -1))
        container.addView(footer, LinearLayout.LayoutParams(-1, dp(29)))

        grip.setOnTouchListener(gesture(resizing = false))
        resize.setOnTouchListener(gesture(resizing = true))
    }

    fun show(analysis: FcasSession.State, capture: CaptureService.State) {
        if (!Settings.canDrawOverlays(windowContext)) {
            hide()
            return
        }
        if (replay != null && (replayAnchor != analysis.fen || current?.second?.gameId != capture.gameId || !analysis.settings.panelBoard ||
                analysis.settings.hint != AnalysisSettings.Hint.FULL)) resetReplay()
        current = analysis to capture
        render()
    }

    private fun render() {
        val (analysis, capture) = current ?: return
        val settings = draft ?: analysis.settings
        val hasPosition = analysis.pieces != null && analysis.input?.captureGeometry != null &&
            analysis.input.captureGeometry == capture.preview?.geometry
        val ready = hasPosition && analysis.ready(capture)
        val search = analysis.search.takeIf { ready }
        val score = search?.positionScore
        val whiteToMove = ChessGame.whiteToMove(analysis.fen)
        val book = analysis.book.takeIf { ready && !settings.learning && analysis.demandSquare == null }
        val bookNote = book?.moves?.firstOrNull()?.let {
            moveHint(it.uci, it.san, analysis, settings.panelSan)?.let { move -> "Buku · $move" }
        }
        val scoreNote = score?.let {
            val side = if (analysis.whiteAtBottom) "Putih" else "Hitam"
            val label = it.perspectiveLabel(whiteToMove, analysis.whiteAtBottom)
            if (it.mate && it.amount == 0) label else "$side $label"
        }
        val area = safeArea()
        val sourceBottom = if (hasPosition && content == Content.BOARD) boardBottom(analysis, area)?.plus(dp(4)) else null
        val shape = PanelGeometry.place(area, dp(settings.panelWidth), dp(settings.panelHeight), dp(35), dp(235),
            settings.panelDocked, expanded, params.x, params.y, sourceBottom)
        val open = expanded && shape.height >= dp(96)
        val boardSize = minOf(shape.height - dp(63), shape.width - dp(if (score != null && settings.panelEvaluation) 20 else 8))
        val boardVisible = open && content == Content.BOARD && hasPosition && settings.panelBoard && boardSize >= dp(44)

        val summary = when {
            capture.darkCapture -> "Tangkapan gelap"
            capture.paused -> "Dijeda"
            capture.readingPreview -> "Mencari papan…"
            !hasPosition -> "Mencari papan"
            capture.syncingHistory -> "Mundur di sumber"
            capture.turnCandidate != null || !analysis.turnKnown -> "Pilih giliran"
            !ready && capture.review.isNotEmpty() -> "Cek ${capture.review.size} petak"
            !ready && capture.tracking == PositionTracker.Status.UNMATCHED -> "Sinkron ulang…"
            !ready && capture.tracking == PositionTracker.Status.UNCERTAIN -> "Bacaan kurang jelas"
            !ready -> "Memeriksa posisi"
            bookNote != null -> bookNote
            analysis.error != null -> "Engine gagal"
            analysis.searching -> "Menghitung…"
            search?.policyTimedOut == true -> "Maia belum selesai"
            settings.learning -> analysis.latestReview?.let { "${it.san} · ${it.quality.label}" } ?: "Mode belajar"
            search != null && search.bestMove == null -> "Posisi selesai"
            search?.bestMove != null -> moveHint(search.bestMove, search.bestLine?.san?.firstOrNull() ?: search.bestMove,
                analysis, settings.panelSan) ?: "Petunjuk disaring"
            whiteToMove -> "Putih jalan"
            else -> "Hitam jalan"
        }
        engine.text = if (open) settings.engineChoice.label else summary
        engine.contentDescription = "${settings.engineChoice.label}. Pilih engine."
        fold.text = if (open) "⌃" else "⌄"
        fold.contentDescription = if (open) "Ringkas panel" else "Tampilkan papan"
        body.visible(open)
        footer.visible(open)
        boardRow.visible(boardVisible)
        textBody.visible(open && content == Content.BOARD && !boardVisible)
        settingsScroll.visible(open && content == Content.SETTINGS)
        engineList.visible(open && content == Content.ENGINE)

        if (content == Content.SETTINGS) {
            mark(boardToggle, "Papan", settings.panelBoard)
            mark(evaluationToggle, "Evaluasi", settings.panelEvaluation)
            mark(notationToggle, "Notasi SAN", settings.panelSan)
            mark(dockToggle, "Tempel bawah", settings.panelDocked)
            analyze.isEnabled = ready && analysis.turnKnown
            history.isEnabled = capture.following && !capture.paused
            history.text = if (capture.syncingHistory) "Batal cocokkan" else "Cocokkan riwayat"
            flip.isEnabled = hasPosition
            sourceOrientation.visible(hasPosition && !capture.following)
            val diagnostic = analysis.error ?: capture.message.takeIf { capture.following && !ready }
            errorDetail.text = diagnostic
            errorDetail.visible(diagnostic != null)
        } else if (content == Content.ENGINE) {
            engineChoices.forEach { (kind, item) ->
                mark(item, kind.label, kind == settings.engineChoice)
            }
        }

        val replayFen = timeline.getOrNull(ply)
        val reviewing = replayFen != null
        if (boardVisible) {
            size(board, boardSize, boardSize)
            size(rail, dp(8), boardSize)
            rail.visible(score != null && settings.panelEvaluation && !reviewing)
            rail.whiteAtBottom = analysis.whiteAtBottom xor analysis.boardFlipped
            rail.show(score, whiteToMove, withLabel = false)
            board.onSquare = if (ready && !settings.learning && !reviewing && settings.movesOnDemand) model::analyzePiece else null
            if (replayFen == null) {
                board.show(analysis.boardPreview(capture).copy(openingBook = book),
                    search.takeIf { !settings.learning && bookNote == null })
            } else {
                board.show(analysis.copy(fen = replayFen, pieces = ChessPosition.decode(replayFen.substringBefore(' ')),
                    review = emptySet(), lastMove = replay?.moves?.getOrNull(ply - 1), openingBook = null, demandSquare = null), null)
            }
        }
        message.text = summary
        meter.visible(score != null && settings.panelEvaluation && !boardVisible)
        meter.show(score, whiteToMove, withLabel = false)

        detail.text = when {
            content == Content.SETTINGS -> "Setelan panel"
            content == Content.ENGINE -> "Pilih engine"
            reviewing -> listOfNotNull("$ply/${timeline.lastIndex}", notation.getOrNull(ply - 1)).joinToString(" · ")
            capture.darkCapture -> summary
            boardVisible && bookNote != null -> bookNote
            boardVisible && (analysis.error != null || !ready || analysis.searching || search?.policyTimedOut == true || capture.paused || !analysis.turnKnown) -> summary
            boardVisible && analysis.review.isNotEmpty() -> "Periksa ${analysis.review.size} petak"
            scoreNote != null && settings.panelEvaluation -> scoreNote
            capture.tracking == PositionTracker.Status.RESTORED -> "Riwayat cocok"
            capture.tracking == PositionTracker.Status.RESYNCED -> "Posisi sinkron"
            else -> ""
        }
        detail.setOnClickListener {
            if (ready && search?.policyTimedOut == true) model.analyze()
            else if (capture.following && capture.review.isNotEmpty()) model.refreshCapture()
            else if (analysis.error != null) show(Content.SETTINGS)
        }
        val normal = content == Content.BOARD
        val choosingTurn = normal && hasPosition && (capture.turnCandidate != null || !analysis.turnKnown) && !analysis.busy && !reviewing
        white.visible(choosingTurn)
        black.visible(choosingTurn)
        val canFollow = hasPosition && analysis.turnKnown && !analysis.busy
        primary.visible(normal && !reviewing && !choosingTurn && (capture.following || canFollow))
        primary.text = if (capture.paused || !capture.following) "▷" else "Ⅱ"
        primary.contentDescription = when {
            capture.paused -> "Lanjut membaca papan"
            capture.following -> "Jeda membaca papan"
            else -> "Ikuti papan"
        }
        primaryAction = if (capture.following) CaptureService::togglePaused else { { model.follow(); Unit } }
        val pv = if (settings.learning) analysis.latestReview?.reference?.moves else search?.bestLine?.pv
        replayButton.visible(boardVisible && !reviewing && pv.orEmpty().size > 1 && settings.hint == AnalysisSettings.Hint.FULL)
        listOf(previous, play, next, live).forEach { it.visible(normal && reviewing) }
        previous.isEnabled = ply > 0
        next.isEnabled = ply < timeline.lastIndex
        play.text = if (playing) "Ⅱ" else "▷"

        if (!added || frame != shape) {
            frame = shape
            params.x = shape.x
            params.y = shape.y
            params.width = shape.width
            params.height = shape.height
            runCatching {
                if (added) window.updateViewLayout(container, params)
                else {
                    window.addView(container, params)
                    added = true
                }
            }.onFailure {
                hide()
                model.refreshOverlayPermission()
                model.configure { it.copy(overlay = false) }
                model.report("Panel gagal tampil. Aktifkan lagi dari bagian Sumber papan.")
            }
        }
    }

    private fun safeArea(): PanelGeometry.Area {
        val metrics = window.currentWindowMetrics
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val m = dp(4)
        return PanelGeometry.Area(insets.left + m, insets.top + m,
            metrics.bounds.width() - insets.right - m, metrics.bounds.height() - insets.bottom - m)
    }

    private fun boardBottom(analysis: FcasSession.State, area: PanelGeometry.Area): Int? {
        val bitmap = analysis.input?.bitmap ?: return null
        val region = analysis.region ?: return null
        if (!region.fits(bitmap.width, bitmap.height) || region.size < bitmap.width * .5) return null
        val bounds = window.currentWindowMetrics.bounds
        return PanelGeometry.boardBottom(region.top + region.size, bitmap.width, bitmap.height,
            PanelGeometry.Area(0, 0, bounds.width(), bounds.height()), area)
    }

    private fun gesture(resizing: Boolean) = object : View.OnTouchListener {
        private var original: PanelGeometry.Frame? = null
        private var settings: AnalysisSettings? = null
        private var x = 0f
        private var y = 0f
        private var moved = false

        override fun onTouch(view: View, event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    original = frame
                    settings = model.state.value.settings
                    x = event.rawX
                    y = event.rawY
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val origin = original ?: return true
                    val start = settings ?: return true
                    val dx = event.rawX - x
                    val dy = event.rawY - y
                    if (!moved && abs(dx) <= slop && abs(dy) <= slop) return true
                    moved = true
                    if (resizing) {
                        // A docked window grows inward from the system edge.
                        val heightDelta = if (start.panelDocked) -dy else dy
                        draft = start.copy(
                            panelWidth = ((origin.width + dx * (if (start.panelDocked) 2 else 1)) / density).roundToInt()
                                .coerceIn(PanelGeometry.WIDTH_RANGE),
                            panelHeight = ((origin.height + heightDelta) / density).roundToInt().coerceIn(PanelGeometry.HEIGHT_RANGE)
                        )
                    } else {
                        draft = start.copy(panelDocked = false)
                        params.x = origin.x + dx.roundToInt()
                        params.y = origin.y + dy.roundToInt()
                    }
                    update()
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        view.performClick()
                    } else {
                        val live = draft
                        val docked = if (resizing) live?.panelDocked == true
                            else safeArea().bottom - params.y - params.height <= dp(18)
                        draft = null
                        change { it.copy(panelDocked = docked, panelWidth = live?.panelWidth ?: it.panelWidth,
                            panelHeight = live?.panelHeight ?: it.panelHeight) }
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    original?.let {
                        params.x = it.x
                        params.y = it.y
                    }
                    draft = null
                    update()
                }
            }
            return true
        }
    }

    private fun show(page: Content) {
        expanded = true
        content = if (content == page) Content.BOARD else page
        if (content != Content.BOARD) resetReplay()
        update()
    }

    private fun change(transform: (AnalysisSettings) -> AnalysisSettings) {
        model.configure(transform)
        current = current?.let { (_, capture) -> model.state.value to capture }
        update()
    }

    fun reposition() = update()

    fun hide() {
        stopPlayback()
        draft = null
        frame = null
        if (!added) return
        added = false
        runCatching { window.removeViewImmediate(container) }
    }

    private fun beginReplay() {
        val (analysis, capture) = current ?: return
        if (!analysis.ready(capture) || analysis.settings.hint != AnalysisSettings.Hint.FULL) return
        val line = analysis.search?.bestLine
        val record = if (analysis.settings.learning) analysis.latestReview?.reference
            else line?.let { ChessGame.Record(analysis.fen, it.pv) }
        record ?: return
        val positions = record.positions()
        if (positions.size < 2) return
        replay = record
        replayAnchor = analysis.fen
        timeline = positions
        notation = if (analysis.settings.panelSan) ChessGame.san(record.seed, record.moves) else record.moves
        play()
        update()
    }

    private fun play() {
        main.removeCallbacks(playback)
        if (ply >= timeline.lastIndex) ply = 0
        playing = true
        main.postDelayed(playback, 350)
    }

    private fun step(direction: Int) {
        if (timeline.isEmpty()) return
        stopPlayback()
        ply = (ply + direction).coerceIn(0, timeline.lastIndex)
        update()
    }

    private fun stopPlayback() {
        playing = false
        main.removeCallbacks(playback)
    }

    private fun resetReplay() {
        stopPlayback()
        replay = null
        replayAnchor = null
        timeline = emptyList()
        notation = emptyList()
        ply = 0
    }

    private fun update() {
        if (added && current != null) render()
    }

    private fun openApp() {
        val intent = Intent(windowContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        runCatching { windowContext.startActivity(intent) }
    }

    private val density get() = windowContext.resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).roundToInt()
    private fun row() = LinearLayout(windowContext).apply {
        gravity = Gravity.CENTER_VERTICAL
        isBaselineAligned = false
    }
    private fun column() = LinearLayout(windowContext).apply { orientation = LinearLayout.VERTICAL }
    private fun View.visible(value: Boolean) { visibility = if (value) View.VISIBLE else View.GONE }

    private fun size(view: View, width: Int, height: Int) {
        val layout = view.layoutParams
        if (layout.width == width && layout.height == height) return
        layout.width = width
        layout.height = height
        view.layoutParams = layout
    }

    private fun optionRow(vararg views: View) = row().apply {
        layoutParams = LinearLayout.LayoutParams(-1, dp(36))
        views.forEach { addView(it, LinearLayout.LayoutParams(0, -1, 1f)) }
    }

    private fun mark(view: TextView, text: String, active: Boolean) {
        view.text = if (active) "✓ $text" else text
        view.isSelected = active
        view.setTextColor(if (active) ACCENT else SUBTLE)
    }

    private fun toggle(name: String, transform: (AnalysisSettings) -> AnalysisSettings) =
        button(name, name) { change(transform) }

    private fun label(value: String, sp: Float, color: Int, bold: Boolean = false) =
        TextView(windowContext).apply {
            text = value
            textSize = sp
            setTextColor(color)
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    private fun button(text: String, description: String, click: () -> Unit) =
        label(text, 12f, ACCENT, true).apply {
            gravity = Gravity.CENTER
            contentDescription = description
            isFocusable = true
            setOnClickListener { click() }
            val style = android.util.TypedValue()
            if (windowContext.theme.resolveAttribute(android.R.attr.selectableItemBackground, style, true) && style.resourceId != 0) {
                setBackgroundResource(style.resourceId)
            }
        }

    private companion object {
        val SURFACE = 0xff202b23.toInt()
        val ACCENT = 0xffd0e69b.toInt()
        val TEXT = 0xffedf4e7.toInt()
        val SUBTLE = 0xffbccbbb.toInt()
    }
}
