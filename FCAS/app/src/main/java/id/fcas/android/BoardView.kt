package id.fcas.android

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import id.fcas.core.ChessGame
import id.fcas.core.ChessPosition
import id.fcas.core.StockfishEngine
import kotlin.math.hypot

class BoardView(context: Context) : View(context) {
    var onSquare: ((Int) -> Unit)? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val pieceBounds = RectF()
    private val reviewMarker = Path()
    private var board = ".".repeat(64)
    private var review = emptySet<Int>()
    private var flipped = false
    private var palette = BoardPalette.MOSS
    private var sprites = emptyMap<Char, android.graphics.Bitmap>()
    private var settings = AnalysisSettings()
    private var recent = emptySet<Int>()
    private var metricsFen: String? = null
    private var metrics: ChessGame.Metrics? = null
    private var primary: String? = null
    private var alternatives = emptyList<String>()
    private var reply: String? = null
    private var future = emptyList<String>()
    private var book = emptyList<String>()
    private var selected: Int? = null
    private var pressed = -1

    internal fun show(state: FcasSession.State, search: StockfishEngine.Search?) {
        board = state.pieces ?: ".".repeat(64)
        review = state.review
        flipped = !state.whiteAtBottom xor state.boardFlipped
        settings = state.settings
        palette = state.settings.palette
        sprites = PieceArt.get(context, settings.pieceSet)
        selected = state.demandSquare
        recent = state.lastMove?.let { listOfNotNull(ChessPosition.square(it.take(2)),
            ChessPosition.square(it.drop(2).take(2))).toSet() }.orEmpty()
        if (state.fen != metricsFen) {
            metrics = ChessGame.metrics(state.fen)
            metricsFen = state.fen
        }
        val moves = search.takeIf { state.settings.suggestions }
        primary = moves?.bestMove
        alternatives = moves?.lines.orEmpty().mapNotNull { it.pv.firstOrNull() }.filter { it != primary }
        reply = moves?.pv?.getOrNull(1)?.takeIf { state.settings.reply }
        future = moves?.pv?.drop(2)?.take(4)?.takeIf { state.settings.future }.orEmpty()
        book = state.book?.moves.orEmpty().map { it.uci }
        contentDescription = "Papan hasil analisis · " + if (flipped) "Hitam di bawah" else "Putih di bawah"
        isClickable = onSquare != null
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val side = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(side, side)
    }

    override fun onDraw(canvas: Canvas) {
        val cell = width / 8f
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = Typeface.create("serif", Typeface.NORMAL)
        for (i in 0 until 64) {
            val uiRow = i / 8
            val uiCol = i % 8
            val square = if (flipped) 63 - i else i
            val x = uiCol * cell
            val y = uiRow * cell
            val light = (uiRow + uiCol) % 2 == 0
            paint.color = if (light) palette.light else palette.dark
            canvas.drawRect(x, y, x + cell, y + cell, paint)
            val tint = when (metrics?.control?.getOrNull(square)?.takeIf { settings.control }) {
                ChessGame.Control.WHITE -> 0x6687d6ff
                ChessGame.Control.BLACK -> 0x66ff7e68
                ChessGame.Control.BOTH -> 0x668f65dd
                else -> null
            }
            if (tint != null && !settings.controlDots) {
                paint.color = tint
                canvas.drawRect(x, y, x + cell, y + cell, paint)
            }
            if (square in recent) {
                paint.color = 0x99d7e153.toInt()
                canvas.drawRect(x, y, x + cell, y + cell, paint)
            }
            if (square == metrics?.checkedKing) {
                paint.color = 0x99e83e4e.toInt()
                canvas.drawRect(x, y, x + cell, y + cell, paint)
            }
            if (square == selected) {
                paint.color = 0x886acaef.toInt()
                canvas.drawRect(x, y, x + cell, y + cell, paint)
            }
            if (tint != null && settings.controlDots) {
                paint.color = tint or 0x66000000
                canvas.drawCircle(x + cell / 2, y + cell / 2, cell * .13f, paint)
            }
            val piece = board[square]
            if (piece != '.') drawPiece(canvas, piece, x, y, cell)
            if (settings.threats && square !in review && square != metrics?.checkedKing && metrics?.attackedPieces?.contains(square) == true) {
                paint.color = 0xff7c2430.toInt()
                canvas.drawCircle(x + cell * .83f, y + cell * .19f, cell * .105f, paint)
                paint.color = 0xfff3aa99.toInt()
                canvas.drawCircle(x + cell * .83f, y + cell * .19f, cell * .059f, paint)
            }
            if (square in review) {
                val cx = x + cell * .82f
                val cy = y + cell * .18f
                val size = cell * .12f
                reviewMarker.reset()
                reviewMarker.moveTo(cx, cy - size)
                reviewMarker.lineTo(cx + size, cy)
                reviewMarker.lineTo(cx, cy + size)
                reviewMarker.lineTo(cx - size, cy)
                reviewMarker.close()
                paint.color = 0xff392512.toInt()
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = cell * .045f
                canvas.drawPath(reviewMarker, paint)
                paint.color = 0xffffcd58.toInt()
                paint.style = Paint.Style.FILL
                canvas.drawPath(reviewMarker, paint)
            }
            if (settings.coordinates && (uiRow == 7 || uiCol == 0)) {
                paint.color = if (light) Color.rgb(52, 76, 57) else Color.rgb(245, 245, 214)
                paint.textSize = cell * .16f
                if (uiRow == 7) canvas.drawText(('a' + square % 8).toString(), x + cell * .86f, y + cell * .95f, paint)
                if (uiCol == 0) canvas.drawText((8 - square / 8).toString(), x + cell * .11f, y + cell * .20f, paint)
            }
        }
        if (settings.hint == AnalysisSettings.Hint.FULL) {
            future.asReversed().forEach { drawArrow(canvas, it, cell, 0xb0705992.toInt(), .075f, dashed = true) }
            reply?.let { drawArrow(canvas, it, cell, 0xdd8544a0.toInt(), .106f, dashed = true) }
        }
        alternatives.asReversed().forEach { drawHint(canvas, it, cell, 0xe9246aa5.toInt(), .104f) }
        primary?.let { drawHint(canvas, it, cell, 0xf31b6d3e.toInt(), .14f) }
        book.asReversed().forEach { drawHint(canvas, it, cell, 0xfff6edbd.toInt(), .07f, book = true) }
    }

    private fun drawPiece(canvas: Canvas, piece: Char, x: Float, y: Float, cell: Float) {
        sprites[piece]?.let { sprite ->
            paint.alpha = 255
            val padding = cell * .055f
            pieceBounds.set(x + padding, y + padding, x + cell - padding, y + cell - padding)
            canvas.drawBitmap(sprite, null, pieceBounds, paint)
            return
        }
        val glyph = when (piece.lowercaseChar()) {
            'k' -> "♚"
            'q' -> "♛"
            'r' -> "♜"
            'b' -> "♝"
            'n' -> "♞"
            else -> "♟\uFE0E"
        }
        paint.textSize = cell * .69f
        val baseline = y + cell / 2 - (paint.ascent() + paint.descent()) / 2
        paint.color = Color.rgb(44, 52, 47)
        if (piece.isUpperCase()) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = cell * .045f
            canvas.drawText(glyph, x + cell / 2, baseline, paint)
            paint.style = Paint.Style.FILL
            paint.color = Color.rgb(255, 252, 230)
        }
        canvas.drawText(glyph, x + cell / 2, baseline, paint)
    }

    private fun drawHint(canvas: Canvas, move: String, cell: Float, color: Int, weight: Float, book: Boolean = false) {
        when (settings.hint) {
            AnalysisSettings.Hint.NONE -> return
            AnalysisSettings.Hint.FULL -> {
                if (book) drawArrow(canvas, move, cell, 0xdb29281e.toInt(), weight + .048f, dashed = true)
                drawArrow(canvas, move, cell, color, weight, dashed = book)
            }
            AnalysisSettings.Hint.PIECE, AnalysisSettings.Hint.TARGET -> {
                val name = if (settings.hint == AnalysisSettings.Hint.PIECE) move.take(2) else move.drop(2).take(2)
                val square = ChessPosition.square(name) ?: return
                val shown = if (flipped) 63 - square else square
                paint.color = color
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = cell * .065f
                canvas.drawCircle((shown % 8 + .5f) * cell, (shown / 8 + .5f) * cell, cell * .37f, paint)
                paint.style = Paint.Style.FILL
            }
        }
    }

    private fun drawArrow(canvas: Canvas, uci: String, cell: Float, color: Int, weight: Float, dashed: Boolean = false) {
        val start = ChessPosition.square(uci.take(2)) ?: return
        val end = ChessPosition.square(uci.drop(2).take(2)) ?: return
        fun screen(square: Int) = if (flipped) 63 - square else square
        val x0 = (screen(start) % 8 + .5f) * cell
        val y0 = (screen(start) / 8 + .5f) * cell
        val x1 = (screen(end) % 8 + .5f) * cell
        val y1 = (screen(end) / 8 + .5f) * cell
        val norm = hypot(x1 - x0, y1 - y0)
        if (norm < 1) return
        val dx = (x1 - x0) / norm
        val dy = (y1 - y0) / norm
        val head = cell * weight * 2.25f
        val centerX = x1 - dx * head
        val centerY = y1 - dy * head
        paint.color = color
        paint.strokeWidth = cell * weight
        paint.strokeCap = Paint.Cap.ROUND
        if (dashed) paint.pathEffect = DashPathEffect(floatArrayOf(cell * .13f, cell * .09f), 0f)
        canvas.drawLine(x0, y0, centerX, centerY, paint)
        paint.pathEffect = null
        val arrow = Path().apply {
            moveTo(x1, y1)
            lineTo(centerX + dy * head * .65f, centerY - dx * head * .65f)
            lineTo(centerX - dy * head * .65f, centerY + dx * head * .65f)
            close()
        }
        canvas.drawPath(arrow, paint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val edit = onSquare ?: return false
        val cell = width / 8f
        val col = (event.x / cell).toInt()
        val row = (event.y / cell).toInt()
        val index = if (event.x >= 0 && event.y >= 0 && row in 0..7 && col in 0..7) row * 8 + col else -1
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> pressed = index
            MotionEvent.ACTION_CANCEL -> pressed = -1
            MotionEvent.ACTION_UP -> {
                if (index >= 0 && index == pressed) {
                    performClick()
                    edit(if (flipped) 63 - index else index)
                }
                pressed = -1
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
