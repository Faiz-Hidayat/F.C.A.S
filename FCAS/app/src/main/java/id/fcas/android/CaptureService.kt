package id.fcas.android

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.res.Configuration
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.view.WindowManager
import id.fcas.core.BoardLocator
import id.fcas.core.BoardVision
import id.fcas.core.ChessGame
import id.fcas.core.PositionTracker
import id.fcas.core.isBlackFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

class CaptureService : Service() {
    private enum class PreviewMode { DETECT, CONTINUE }

    data class Preview(val geometry: Long, val bitmap: Bitmap)
    data class Accepted(
        val revision: Long,
        val fen: String,
        val moves: List<String>,
        val beforeLastMove: String?,
        val processingMs: Long
    )
    data class State(
        val active: Boolean = false,
        val gameId: Long = 0L,
        val following: Boolean = false,
        val paused: Boolean = false,
        val visible: Boolean = true,
        val stable: Boolean = false,
        val trackedFen: String? = null,
        val record: ChessGame.Record? = null,
        val exportRecord: ChessGame.Record? = null,
        val earlierRecords: List<ChessGame.Record> = emptyList(),
        val preview: Preview? = null,
        val readingPreview: Boolean = false,
        val darkCapture: Boolean = false,
        val liveRegion: BoardRegion? = null,
        val liveWhiteAtBottom: Boolean? = null,
        val syncingHistory: Boolean = false,
        val accepted: Accepted? = null,
        val tracking: PositionTracker.Status? = null,
        val review: Set<Int> = emptySet(),
        val turnCandidate: String? = null,
        val message: String? = null
    )
    data class Setup(
        val preview: Preview, val region: BoardRegion, val vision: BoardVision, val whiteAtBottom: Boolean,
        val seed: String, val record: ChessGame.Record?, val earlierRecords: List<ChessGame.Record>,
        val fallback: (() -> BoardVision)?, val knownContinuation: ChessGame.Record? = null,
        val verifiedPreview: Boolean = false
    )

    private class Follow(val setup: Setup, val tracker: PositionTracker) {
        var region = setup.region
        val whiteAtBottom = setup.whiteAtBottom
        val reader = setup.vision.streaming(setup.whiteAtBottom)
        val fallbackReader by lazy { setup.fallback?.invoke()?.streaming(setup.whiteAtBottom) }
        val pixels = IntArray(BoardVision.SIDE * BoardVision.SIDE)
        var lastScanMs = -MIN_FRAME_INTERVAL_MS
        var lastFrame = Long.MIN_VALUE
        var lastReading: BoardVision.Reading? = null
        var processingMs = 0L
        var retryAtMs: Long? = null
        var retried = false

        fun restartObservation() {
            lastFrame = Long.MIN_VALUE
            lastReading = null
            tracker.restartObservation()
            retryAtMs = null
            retried = false
        }
    }

    private lateinit var thread: HandlerThread
    private lateinit var worker: Handler
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var latest: Image? = null
    private var following: Follow? = null
    private var geometry = 0L
    private var previewMode: PreviewMode? = PreviewMode.DETECT
    private var lastPreviewTimestamp: Long? = null
    private var previewAfterTimestamp: Long? = null
    private var contentVisible = true
    private var darkFrame = false
    private var starting = false
    private var finished = false
    private val scanTask = Runnable { scanLatest() }
    private val darkCaptureTask = Runnable {
        if (darkFrame) mutableState.value = mutableState.value.copy(darkCapture = true)
    }
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var overlay: FloatingPanel? = null

    private val callback = object : MediaProjection.Callback() {
        override fun onStop() = finish("Sesi tangkapan layar berakhir.")

        override fun onCapturedContentResize(width: Int, height: Int) {
            val activeDisplay = display ?: return
            val size = downscale(width, height)
            if (reader?.width == size.x && reader?.height == size.y) return
            val previous = reader
            try {
                latest?.close()
                latest = null
                resetDarkFrame()
                val next = newReader(size)
                reader = next
                activeDisplay.resize(size.x, size.y, resources.displayMetrics.densityDpi)
                activeDisplay.surface = next.surface
                geometry = generations.incrementAndGet()
                val mode = if (mutableState.value.following || previewMode == PreviewMode.CONTINUE) {
                    PreviewMode.CONTINUE
                } else PreviewMode.DETECT
                requestPreview(mode, "Ukuran layar berubah. Mencari papan kembali…")
            } catch (_: RuntimeException) {
                finish("Ukuran layar berubah. Mulai sesi tangkapan baru.")
            } finally {
                if (previous !== reader) previous?.close()
            }
        }

        override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
            contentVisible = isVisible
            resetDarkFrame()
            following?.tracker?.resetCandidate()
            worker.removeCallbacks(scanTask)
            val state = mutableState.value
            mutableState.value = state.copy(visible = isVisible, stable = false, tracking = PositionTracker.Status.WAITING,
                review = emptySet(), turnCandidate = null, message = when {
                !isVisible -> "Tampilkan papan sumber untuk melanjutkan pembacaan."
                state.paused -> "Pembacaan dijeda."
                state.following -> "Mengikuti papan sumber…"
                state.preview == null -> "Mencari papan sumber…"
                else -> state.message
            })
            if (isVisible) {
                following?.restartObservation()
                consumeLatest()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Tangkapan layar", NotificationManager.IMPORTANCE_LOW)
        )
        thread = HandlerThread("fcas-capture").apply { start() }
        worker = Handler(thread.looper)
        val session = (application as FcasApplication).session
        uiScope.launch {
            combine(session.state, state, ::Pair).collect { (analysis, capture) ->
                if (capture.active && capture.visible && !analysis.activityVisible && analysis.settings.overlay && analysis.overlayAllowed) {
                    runCatching {
                        val panel = overlay ?: FloatingPanel(this@CaptureService, session).also { overlay = it }
                        panel.show(analysis, capture)
                    }.onFailure {
                        session.configure { settings -> settings.copy(overlay = false) }
                        session.report("Android tidak dapat membuka panel melayang. Periksa izin tampil di atas aplikasi.")
                    }
                } else {
                    overlay?.hide()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            worker.post { finish("Sesi tangkapan layar dihentikan.") }
            return START_NOT_STICKY
        }
        if (starting) return START_NOT_STICKY
        val token = intent?.getParcelableExtra(TOKEN, Intent::class.java)
        if (token == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        starting = true
        try {
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } catch (_: RuntimeException) {
            worker.post { finish("Android menolak akses tangkapan layar. Pilih aplikasi sumber lagi.") }
            return START_NOT_STICKY
        }
        service = this
        worker.post { begin(token) }
        return START_NOT_STICKY
    }

    private fun begin(token: Intent) {
        try {
            val manager = getSystemService(MediaProjectionManager::class.java)
            val session = checkNotNull(manager.getMediaProjection(Activity.RESULT_OK, token))
            projection = session
            session.registerCallback(callback, worker)
            val bounds = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            val size = downscale(bounds.width(), bounds.height())
            val source = newReader(size)
            reader = source
            display = checkNotNull(session.createVirtualDisplay(
                "F.C.A.S", size.x, size.y, resources.displayMetrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, source.surface, null, worker
            ))
            geometry = generations.incrementAndGet()
            mutableState.value = State(active = true, gameId = generations.incrementAndGet(),
                visible = contentVisible, readingPreview = true,
                message = "Tampilkan papan di aplikasi sumber untuk mengambil pratinjau.")
        } catch (_: RuntimeException) {
            finish("Tangkapan layar gagal dimulai. Coba pilih aplikasi sumber lagi.")
        }
    }

    private fun downscale(width: Int, height: Int): Point {
        val scale = minOf(1.0, 1440.0 / maxOf(width, height))
        return Point((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1))
    }

    private fun newReader(size: Point): ImageReader =
        ImageReader.newInstance(size.x, size.y, PixelFormat.RGBA_8888, 3).apply {
            setOnImageAvailableListener({ source ->
                if (source === reader && !finished) {
                    try {
                        val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
                        latest?.close()
                        latest = image
                        consumeLatest()
                    } catch (_: RuntimeException) {
                        pauseFollow("Frame gagal dibaca. Ambil pratinjau baru untuk memeriksa batas papan.")
                    }
                }
            }, worker)
        }

    private fun consumeLatest() {
        if (!contentVisible) return
        val pixels = latest?.let(::RgbaImage) ?: return
        val board = following?.region
        if (pixels.isBlack() || board != null && pixels.isBlack(board) && pixels.locate(board) == null) {
            if (!darkFrame) {
                darkFrame = true
                worker.removeCallbacks(scanTask)
                following?.restartObservation()
                mutableState.value = mutableState.value.copy(stable = false, tracking = PositionTracker.Status.WAITING,
                    review = emptySet(), turnCandidate = null)
                worker.postDelayed(darkCaptureTask, DARK_CAPTURE_DELAY_MS)
            }
            return
        }
        if (darkFrame) resetDarkFrame()
        if (previewMode != null) makePreview(pixels)
        scanLatest()
    }

    private fun resetDarkFrame() {
        darkFrame = false
        worker.removeCallbacks(darkCaptureTask)
        val state = mutableState.value
        if (state.darkCapture) mutableState.value = state.copy(darkCapture = false)
    }

    private fun makePreview(pixels: RgbaImage) {
        val timestamp = latest?.timestamp ?: return
        if (previewAfterTimestamp?.let { timestamp <= it } == true) return
        if (!pixels.hasContent()) return
        val bitmap = pixels.bitmap()
        val preview = Preview(geometry, bitmap)
        val mode = previewMode
        previewMode = null
        lastPreviewTimestamp = timestamp
        val previous = following
        val region = if (mode == PreviewMode.CONTINUE && previous != null) {
            val minimumSide = if (previous.setup.preview.geometry == geometry) {
                maxOf(BoardLocator.MIN_BOARD_SIDE, previous.region.size * 3 / 4)
            } else BoardLocator.MIN_BOARD_SIDE
            BoardRegion.detect(bitmap, minimumSide) ?: previous.region.takeIf {
                previous.setup.preview.geometry == geometry && it.fits(bitmap.width, bitmap.height)
            }
        } else null
        if (previous != null && region != null) {
            val follow = Follow(previous.setup.copy(preview = preview, region = region), previous.tracker)
            follow.restartObservation()
            following = follow
            mutableState.value = mutableState.value.copy(
                preview = preview, readingPreview = false, following = true, liveRegion = region,
                liveWhiteAtBottom = follow.whiteAtBottom, trackedFen = follow.tracker.fen,
                record = follow.tracker.record, exportRecord = follow.tracker.exportRecord,
                earlierRecords = follow.tracker.earlierRecords, syncingHistory = follow.tracker.syncingHistory,
                message = "Memeriksa papan dari posisi terakhir…"
            )
        } else {
            mutableState.value = mutableState.value.copy(
                preview = preview, readingPreview = false, message = "Pratinjau tersedia. Lihat hasil deteksi di F.C.A.S."
            )
        }
    }

    private fun requestPreview(mode: PreviewMode, message: String, freshFrame: Boolean = false) {
        if (!mutableState.value.active || finished) return
        worker.removeCallbacks(scanTask)
        previewMode = mode
        previewAfterTimestamp = lastPreviewTimestamp.takeIf { freshFrame }
        mutableState.value = mutableState.value.copy(
            following = false, paused = false, stable = false, preview = null, readingPreview = true,
            liveRegion = null, liveWhiteAtBottom = null, syncingHistory = false, tracking = PositionTracker.Status.WAITING,
            review = emptySet(), turnCandidate = null, message = message
        )
        consumeLatest()
    }

    private fun beginNewGame() {
        if (!mutableState.value.active || finished) return
        worker.removeCallbacks(scanTask)
        following = null
        geometry = generations.incrementAndGet()
        mutableState.value = State(active = true, gameId = generations.incrementAndGet(), visible = contentVisible,
            readingPreview = true, darkCapture = mutableState.value.darkCapture, message = "Mencari papan partai baru…")
        requestPreview(PreviewMode.DETECT, "Mencari papan partai baru…")
    }

    private fun applySetup(setup: Setup) {
        if (!mutableState.value.active || finished) return
        if (setup.preview !== mutableState.value.preview || setup.preview.geometry != geometry) return
        try {
            val tracker = PositionTracker(setup.seed, setup.record, setup.earlierRecords, setup.knownContinuation)
            val follow = Follow(setup, tracker)
            if (setup.verifiedPreview) {
                follow.reader.seedVerified(setup.region.read(setup.preview.bitmap), tracker.pieces)
            }
            following = follow
            mutableState.value = mutableState.value.copy(
                following = true, paused = false, stable = false, accepted = null, trackedFen = tracker.fen,
                liveRegion = setup.region, liveWhiteAtBottom = setup.whiteAtBottom,
                record = follow.tracker.record, exportRecord = follow.tracker.exportRecord,
                earlierRecords = follow.tracker.earlierRecords, syncingHistory = false,
                tracking = PositionTracker.Status.WAITING, review = emptySet(), turnCandidate = null,
                message = "Memeriksa posisi awal…"
            )
            scanLatest()
        } catch (_: IllegalArgumentException) {
            pauseFollow("FEN awal tidak dapat dipakai untuk mengikuti papan.")
        }
    }

    private fun scanLatest(force: Boolean = false) {
        worker.removeCallbacks(scanTask)
        val follow = following ?: return
        val image = latest ?: return
        val state = mutableState.value
        if (!contentVisible || darkFrame || !state.following || state.paused || state.readingPreview) return
        val now = SystemClock.elapsedRealtime()
        val backgrounds = { BoardVision.backgroundColors(follow.pixels, follow.whiteAtBottom) }
        try {
            if (follow.retryAtMs?.let { now >= it } == true) {
                val pixels = RgbaImage(image)
                val aligned = pixels.locate(follow.region)
                if (aligned != null && aligned != follow.region) {
                    follow.region = aligned
                    mutableState.value = mutableState.value.copy(liveRegion = aligned)
                }
                follow.reader.invalidate()
                follow.restartObservation()
                follow.retried = true
            }
            if (image.timestamp > follow.lastFrame) {
                val delay = follow.lastScanMs + MIN_FRAME_INTERVAL_MS - now
                if (delay > 0 && !force) {
                    worker.postDelayed(scanTask, delay)
                    return
                }
                followFrame(image, follow, now, backgrounds)
            } else {
                follow.tracker.settle(image.timestamp, now, backgrounds)?.let { publish(follow, it) }
            }
            if (following === follow && mutableState.value.following) {
                val next = listOfNotNull(follow.tracker.nextCheckMs, follow.retryAtMs).minOrNull()
                next?.let {
                    worker.postDelayed(scanTask, (it - SystemClock.elapsedRealtime()).coerceAtLeast(1))
                }
            }
        } catch (_: RuntimeException) {
            pauseFollow("Frame gagal dibaca. Ambil pratinjau baru untuk memeriksa batas papan.")
        }
    }

    private fun followFrame(image: Image, follow: Follow, now: Long, backgrounds: () -> IntArray) {
        follow.lastScanMs = now
        follow.lastFrame = image.timestamp
        val pixels = RgbaImage(image)
        if (!follow.region.fits(pixels.width, pixels.height)) {
            pauseFollow("Area papan berubah. Ambil pratinjau untuk mendeteksi ulang papan.")
            return
        }
        pixels.crop(follow.region, follow.pixels)
        val reading = follow.reader.read(follow.pixels).reading
        val retry = reading.disputedSquares(follow.tracker.pieces)
        val resolved = if (retry.size !in 1..6) reading else {
            val verifier = follow.fallbackReader ?: follow.reader.takeIf { follow.retried }
            verifier?.verify(follow.pixels, reading, retry, resample = follow.retried) ?: reading
        }
        follow.lastReading = resolved
        val update = follow.tracker.observe(resolved, image.timestamp, now, backgrounds)
        follow.processingMs = SystemClock.elapsedRealtime() - now
        publish(follow, update)
    }

    private fun publish(follow: Follow, update: PositionTracker.Update) {
        if (update.status == PositionTracker.Status.UNCERTAIN || update.status == PositionTracker.Status.UNMATCHED ||
            update.status == PositionTracker.Status.HISTORY_WAIT) {
            if (!follow.retried && follow.retryAtMs == null) {
                follow.retryAtMs = SystemClock.elapsedRealtime() + RETRY_QUIET_MS
            }
        } else {
            follow.retryAtMs = null
        }
        when (update.status) {
            PositionTracker.Status.ACCEPTED, PositionTracker.Status.RESYNCED, PositionTracker.Status.RESTORED -> {
                follow.retried = false
                follow.lastReading?.let { follow.reader.rememberVerified(follow.tracker.pieces, it) }
                val accepted = Accepted(generations.incrementAndGet(), checkNotNull(update.fen), update.moves,
                    update.beforeLastMove, follow.processingMs)
                val summary = when {
                    update.status == PositionTracker.Status.RESTORED -> "Riwayat cocok. Majukan langkah di papan sumber."
                    accepted.moves.isEmpty() -> "Posisi disinkronkan. Riwayat baru dimulai dari posisi ini."
                    accepted.moves.size == 1 -> "Langkah diterima · ${accepted.moves.single()}"
                    else -> "${accepted.moves.size} ply dipulihkan · ${accepted.moves.joinToString(" ")}"
                }
                mutableState.value = mutableState.value.copy(accepted = accepted, stable = true, trackedFen = accepted.fen,
                    record = follow.tracker.record, exportRecord = follow.tracker.exportRecord,
                    earlierRecords = follow.tracker.earlierRecords, syncingHistory = false, tracking = update.status,
                    review = emptySet(), turnCandidate = null, message = summary)
            }
            PositionTracker.Status.WAITING -> status(update, "Menunggu posisi stabil…")
            PositionTracker.Status.UNCERTAIN -> status(update, "Bacaan papan kurang jelas. Periksa bagian papan yang tertutup.")
            PositionTracker.Status.UNMATCHED -> status(update, "Posisi melompat. Mencoba sinkron ulang…")
            PositionTracker.Status.NEEDS_TURN -> status(update, "Pilih giliran pada posisi terbaru untuk melanjutkan.", follow.tracker.turnCandidate)
            PositionTracker.Status.HISTORY_WAIT -> status(update, "Mundur atau maju satu langkah di papan sumber sampai riwayat cocok.")
            PositionTracker.Status.UNCHANGED -> {
                follow.retried = false
                follow.lastReading?.let { follow.reader.rememberVerified(follow.tracker.pieces, it) }
                if (!mutableState.value.stable) status(update, "Mengikuti papan sumber…", stable = true)
            }
        }
    }

    private fun status(update: PositionTracker.Update, value: String, turnCandidate: String? = null, stable: Boolean = false) {
        val state = mutableState.value
        mutableState.value = state.copy(message = value, stable = stable, tracking = update.status,
            review = update.review, turnCandidate = turnCandidate)
    }

    private fun pauseFollow(value: String) {
        worker.removeCallbacks(scanTask)
        previewMode = null
        mutableState.value = mutableState.value.copy(following = false, paused = false, readingPreview = false,
            stable = false, syncingHistory = false, tracking = null, review = emptySet(), turnCandidate = null, message = value)
    }

    private fun finish(value: String) {
        if (finished) return
        finished = true
        mutableState.value = State(message = value)
        release()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun release() {
        worker.removeCallbacks(scanTask)
        resetDarkFrame()
        latest?.close()
        latest = null
        display?.release()
        display = null
        reader?.close()
        reader = null
        projection?.unregisterCallback(callback)
        projection?.stop()
        projection = null
        following = null
    }

    override fun onDestroy() {
        uiScope.cancel()
        overlay?.hide()
        if (service === this) service = null
        worker.post {
            if (!finished) {
                finished = true
                mutableState.value = State(message = "Sesi tangkapan layar berakhir.")
                release()
            }
        }
        thread.quitSafely()
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        overlay?.reposition()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun notification(): Notification {
        val open = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val show = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val cancel = PendingIntent.getService(this, 1, Intent(this, CaptureService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_fcas)
            .setContentTitle("F.C.A.S · Tangkapan papan aktif")
            .setContentText("Ketuk untuk kembali ke pemeriksaan papan.")
            .setContentIntent(show)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Hentikan", cancel).build())
            .build()
    }

    private class RgbaImage(image: Image) {
        private val bounds = image.cropRect
        private val plane = image.planes[0]
        private val bytes = plane.buffer.order(ByteOrder.LITTLE_ENDIAN)
        val width = bounds.width()
        val height = bounds.height()

        fun bitmap(): Bitmap = Bitmap.createBitmap(colors(), width, height, Bitmap.Config.ARGB_8888)

        fun isBlack(): Boolean = isBlackFrame(width, height, ::color)

        fun isBlack(region: BoardRegion): Boolean =
            region.fits(width, height) && isBlackFrame(region.size, region.size) { x, y ->
                color(region.left + x, region.top + y)
            }

        fun locate(previous: BoardRegion): BoardRegion? {
            val bounds = BoardLocator.near(BoardLocator.Bounds(previous.left, previous.top, previous.size), width, height, ::color)
                ?: BoardLocator.find(colors(), width, height, maxOf(BoardLocator.MIN_BOARD_SIDE, previous.size * 3 / 4))
            return bounds?.let { BoardRegion(it.left, it.top, it.size) }
        }

        private fun colors(): IntArray {
            val pixels = IntArray(width * height)
            var i = 0
            for (y in 0 until height) for (x in 0 until width) pixels[i++] = color(x, y)
            return pixels
        }

        fun hasContent(): Boolean {
            val first = color(width / 10, height / 10)
            for (row in 1..9) {
                for (col in 1..9) {
                    if (color(width * col / 10, height * row / 10) != first) return true
                }
            }
            return false
        }

        fun crop(region: BoardRegion, crop: IntArray) {
            val side = BoardVision.SIDE
            var i = 0
            for (row in 0 until side) {
                val y = region.top + sampleCoordinate(row, region.size)
                for (col in 0 until side) crop[i++] = color(region.left + sampleCoordinate(col, region.size), y)
            }
        }

        private fun color(x: Int, y: Int): Int {
            val offset = (bounds.top + y) * plane.rowStride + (bounds.left + x) * plane.pixelStride
            val rgba = bytes.getInt(offset)
            return 0xff000000.toInt() or ((rgba and 0xff) shl 16) or (rgba and 0xff00) or ((rgba ushr 16) and 0xff)
        }
    }

    companion object {
        private const val STOP = "id.fcas.android.STOP_CAPTURE"
        private const val TOKEN = "projection"
        private const val CHANNEL = "capture"
        private const val NOTIFICATION_ID = 1
        private const val MIN_FRAME_INTERVAL_MS = 60L
        private const val DARK_CAPTURE_DELAY_MS = 700L
        private const val RETRY_QUIET_MS = 150L
        private val generations = AtomicLong()
        private val mutableState = MutableStateFlow(State())
        val state = mutableState.asStateFlow()
        @Volatile private var service: CaptureService? = null

        fun intent(context: Context, data: Intent) = Intent(context, CaptureService::class.java).putExtra(TOKEN, data)

        fun preview() {
            val running = service ?: return
            running.worker.post {
                running.requestPreview(PreviewMode.DETECT, "Mengambil pratinjau papan…")
            }
        }

        fun retryPreview() {
            val running = service ?: return
            running.worker.post {
                running.requestPreview(PreviewMode.DETECT, "Menunggu frame papan berikutnya…", freshFrame = true)
            }
        }

        fun reread() {
            val running = service ?: return
            running.worker.post {
                running.requestPreview(PreviewMode.CONTINUE, "Membaca ulang papan…")
            }
        }

        fun newGame() {
            val running = service ?: return
            running.worker.post { running.beginNewGame() }
        }

        fun syncHistory() {
            val running = service ?: return
            running.worker.post {
                val state = mutableState.value
                val follow = running.following ?: return@post
                if (!state.following || state.paused) return@post
                follow.tracker.toggleHistorySync(waitForSourceMove = state.stable)
                follow.restartObservation()
                val syncing = follow.tracker.syncingHistory
                mutableState.value = state.copy(syncingHistory = syncing, stable = false,
                    tracking = PositionTracker.Status.WAITING, review = emptySet(), turnCandidate = null,
                    message = if (syncing) "Mundur di papan sumber ke posisi yang sudah tercatat." else "Memeriksa posisi…")
                running.scanLatest(force = true)
            }
        }

        fun follow(setup: Setup) {
            val running = service ?: return
            running.worker.post { running.applySetup(setup) }
        }

        fun togglePaused() {
            val running = service ?: return
            running.worker.post {
                val state = mutableState.value
                val tracking = running.following ?: return@post
                val paused = !state.paused
                tracking.restartObservation()
                mutableState.value = state.copy(paused = paused, stable = false,
                    tracking = PositionTracker.Status.WAITING, review = emptySet(), turnCandidate = null,
                    message = if (paused) "Pembacaan dijeda." else "Menunggu posisi stabil…")
                running.scanLatest()
            }
        }

        fun selectTurn(expected: String, turn: Char) {
            val running = service ?: return
            running.worker.post {
                if (!running.contentVisible || !mutableState.value.following || mutableState.value.paused) return@post
                running.scanLatest(force = true)
                val follow = running.following ?: return@post
                follow.tracker.selectTurn(expected, turn)?.let { running.publish(follow, it) }
                running.scanLatest()
            }
        }

        fun stop() {
            val running = service ?: return
            running.worker.post { running.finish("Sesi tangkapan layar dihentikan.") }
        }
    }
}
