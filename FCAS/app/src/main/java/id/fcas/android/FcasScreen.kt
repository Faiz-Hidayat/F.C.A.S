package id.fcas.android

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import id.fcas.core.ChessGame
import id.fcas.core.PositionContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FcasScreen(
    state: FcasSession.State,
    session: CaptureService.State,
    model: FcasSession,
    openImage: () -> Unit,
    openBook: () -> Unit,
    openPgn: () -> Unit,
    openProjection: () -> Unit,
    setOverlay: (Boolean) -> Unit
) {
    val input = state.input
    var adjust by remember(input) { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var importFen by remember { mutableStateOf(false) }
    val region = state.region
    Scaffold { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()
                .verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("F.C.A.S", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
                    Text("Fast Chess Analysis System", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                OutlinedButton({ showSettings = true }) { Text("Setelan") }
            }

            Panel("Engine") {
                Choices(null, state.settings.engineChoice, EngineChoice.entries, { it.label }) { value ->
                    model.configure { it.copy(engineChoice = value) }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(state.book?.fileName ?: "Opening Book", Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(openBook, enabled = !state.bookBusy) {
                        Text(if (state.bookBusy) "Membuka…" else "Impor buku")
                    }
                }
                state.bookMessage?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }

            Panel("Sumber papan") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(openImage, Modifier.weight(1f), enabled = !state.busy) { Text("Buka gambar") }
                    if (session.active) {
                        OutlinedButton(CaptureService::stop, Modifier.weight(1f)) { Text("Akhiri sesi") }
                    } else {
                        Button(openProjection, Modifier.weight(1f), enabled = !state.busy) { Text("Bagikan layar") }
                    }
                }
                ToggleRow("Panel melayang", state.settings.overlay && state.overlayAllowed, setOverlay)
                if (session.active) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(model::refreshCapture, enabled = !state.busy) { Text("Baca ulang") }
                        TextButton(model::newCaptureGame, enabled = !session.readingPreview) { Text("Partai baru") }
                        if (session.following) {
                            TextButton(model::syncHistory, enabled = !session.paused) {
                                Text(if (session.syncingHistory) "Batal cocokkan" else "Cocokkan riwayat")
                            }
                            OutlinedButton(CaptureService::togglePaused) { Text(if (session.paused) "Lanjut" else "Jeda") }
                            TextButton(model::reviewCapture) { Text("Tinjau papan") }
                        }
                    }
                } else {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(model::demo, enabled = !state.busy) { Text("Coba demo") }
                        TextButton({ importFen = true }, enabled = !state.busy) { Text("Buka FEN") }
                        TextButton(openPgn, enabled = !state.busy) { Text("Buka PGN") }
                    }
                    Text("Pilih satu aplikasi saat berbagi layar untuk memakai panel di atas papan sumber.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val captureMessage = if (session.darkCapture) {
                    "Tangkapan layar gelap. Periksa apakah aplikasi sumber mengizinkan tangkapan layar."
                } else session.message
                captureMessage?.takeIf { session.active || state.status == null && input == null }?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                state.status?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            }

            if (input != null && !session.following && !state.busy) {
                val crop = region ?: BoardRegion.center(input.bitmap.width, input.bitmap.height)
                if (adjust || region == null || state.pieces == null) {
                    Panel("Area papan") {
                        if (adjust || region == null) {
                            Text("Tarik dari satu sudut papan ke sudut seberangnya, lalu baca ulang posisi.",
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            AndroidView(factory = { CropView(it) }, modifier = Modifier.fillMaxWidth().height(285.dp), update = { view ->
                                view.onRegion = model::setRegion
                                view.show(input.bitmap, crop)
                            })
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(state.whiteAtBottom, { model.orient(true) }, label = { Text("Putih di bawah") })
                            FilterChip(!state.whiteAtBottom, { model.orient(false) }, label = { Text("Hitam di bawah") })
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button({ model.scan(crop); adjust = false }) { Text("Baca papan") }
                            TextButton({
                                if (adjust || region == null) {
                                    model.detectAgain()
                                    adjust = false
                                } else adjust = true
                            }) { Text(if (adjust || region == null) "Deteksi ulang" else "Sesuaikan batas") }
                        }
                    }
                } else {
                    TextButton({ adjust = true }) { Text("Sesuaikan batas papan") }
                }
            }

            if (state.pieces != null) {
                PositionPanel(state, session, model) {
                    if (region != null) model.follow(region)
                }
            }
        }
    }
    if (showSettings) SettingsDialog(state, model, openBook) { showSettings = false }
    if (importFen) {
        FenDialog(onClose = { importFen = false }, load = model::loadFen)
    }
    if (state.pgnChoices.isNotEmpty()) {
        AlertDialog(onDismissRequest = model::dismissGames, title = { Text("Pilih partai") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                state.pgnChoices.forEachIndexed { index, game ->
                    TextButton({ model.openGame(game) }, Modifier.fillMaxWidth()) { Text("${index + 1}. ${game.title}") }
                }
            }
        }, confirmButton = { TextButton(model::dismissGames) { Text("Tutup") } })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PositionPanel(
    state: FcasSession.State,
    session: CaptureService.State,
    model: FcasSession,
    follow: () -> Unit
) {
    val context = LocalContext.current
    val coroutine = rememberCoroutineScope()
    val pieces = state.pieces ?: return
    var editing by remember { mutableStateOf<Int?>(null) }
    var replay by remember { mutableStateOf<ChessGame.Record?>(null) }
    var replayTitle by remember { mutableStateOf("Riwayat") }
    val manual = !session.following && !state.busy && state.study == null
    val turn = state.turn
    val turnKnown = state.turnKnown
    val ready = state.ready(session)
    val search = state.search.takeIf { ready }
    val showSuggestions = !state.settings.learning
    val whiteToMove = ChessGame.whiteToMove(state.fen)
    var showFen by remember { mutableStateOf(false) }
    Panel("Posisi") {
        state.study?.let { study ->
            Text(study.game.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                TextButton({ model.studyPly(study.ply - 1) }, enabled = study.ply > 0) { Text("Mundur") }
                Text("${study.ply}/${study.positions.lastIndex}", style = MaterialTheme.typography.labelMedium)
                TextButton({ model.studyPly(study.ply + 1) }, enabled = study.ply < study.positions.lastIndex) { Text("Maju") }
            }
        }
        if (manual || session.turnCandidate != null) {
            val hint = when (state.turnSource) {
                PositionContext.Source.LABEL -> "Giliran dibaca dari teks di layar."
                PositionContext.Source.LAST_MOVE -> "Giliran didapat dari sorotan langkah terakhir."
                PositionContext.Source.CHECK -> "Giliran didapat dari posisi skak."
                PositionContext.Source.PREVIOUS -> "Giliran memakai hasil pembacaan sebelumnya."
                PositionContext.Source.OPENING -> "Giliran didapat dari langkah pembuka."
                null -> if (turnKnown) "Giliran" else "Pilih giliran untuk mulai analisis."
            }
            Text(if (session.turnCandidate != null) "Pilih giliran pada papan terbaru." else hint,
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(manual && turn == "w", { model.selectTurn("w", session.turnCandidate) }, label = { Text("Putih jalan") })
                FilterChip(manual && turn == "b", { model.selectTurn("b", session.turnCandidate) }, label = { Text("Hitam jalan") })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(model::analyze, enabled = turnKnown && !state.searching && ready) { Text("Analisis") }
            if (session.active && state.input?.captureGeometry != null && !session.following) {
                OutlinedButton(follow, enabled = turnKnown && !state.busy) { Text("Ikuti posisi") }
            }
        }
        state.book?.opening?.takeIf { ready }?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
        search?.positionScore?.let { score ->
            AndroidView(factory = { EvaluationBar(it) }, modifier = Modifier.fillMaxWidth().height(22.dp),
                update = { it.show(score, whiteToMove) })
        }
        search?.takeIf { it.restricted }?.moveScore?.let { score ->
            Text("Evaluasi langkah terpilih ${score.whiteLabel(whiteToMove)}", style = MaterialTheme.typography.bodySmall)
        }
        val liveBoard = state.boardPreview(session)
        AndroidView(factory = { BoardView(it) }, modifier = Modifier.fillMaxWidth(), update = { view ->
            view.onSquare = when {
                ready && turnKnown && state.settings.movesOnDemand && showSuggestions -> ({ square ->
                    if (manual && square in state.review) editing = square else model.analyzePiece(square)
                })
                manual -> ({ editing = it })
                else -> null
            }
            view.show(liveBoard.copy(openingBook = state.openingBook.takeIf { ready && showSuggestions }),
                search.takeIf { showSuggestions })
        })
        if (ready && state.settings.movesOnDemand && showSuggestions) {
            Text("Ketuk bidak untuk mencari langkahnya.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (state.settings.control) {
            Text("Kontrol petak · Biru putih · Merah hitam · Ungu keduanya", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (liveBoard.review.isNotEmpty()) {
            Text(if (manual) "Belah ketupat kuning menandai petak yang perlu diperiksa. Ketuk petak untuk mengoreksi bidak."
                else "Belah ketupat kuning menandai petak yang kurang jelas.", style = MaterialTheme.typography.bodySmall)
        }
        val displayPieces = liveBoard.pieces ?: pieces
        val material = remember(displayPieces) { ChessGame.material(displayPieces) }
        val materialText = when {
            material > 0 -> "Putih +$material"
            material < 0 -> "Hitam +${-material}"
            else -> "imbang"
        }
        Text("Material $materialText", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        state.latestSan?.let {
            val rating = state.latestReview?.quality?.label ?: state.feedback
            val text = listOfNotNull("Langkah $it", rating).joinToString(" · ")
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
        if (state.settings.feedback && state.reviews.isNotEmpty()) {
            val stats = state.reviews.mapNotNull { it.accuracy }
            if (stats.isNotEmpty()) Text("Perkiraan akurasi ${kotlin.math.round(stats.average()).toInt()}% · ${stats.size} langkah",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            state.latestReview?.reference?.let { reference ->
                if (state.settings.learning) TextButton({
                    replayTitle = "Variasi pembanding"
                    replay = reference
                }) { Text("Tinjau variasi pembanding") }
            }
        }
        if (state.searching && ready) Text("${state.settings.engineChoice.label} sedang menghitung…", style = MaterialTheme.typography.bodyMedium)
        val bookLabel = state.book?.moves.orEmpty().mapNotNull { bookMoveCaption(it.uci, it.san, it.share, state) }
        if (bookLabel.isNotEmpty() && ready && showSuggestions) {
            Text("Buku · ${bookLabel.joinToString("   ")}", color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium)
        }
        search?.takeIf { showSuggestions }?.let { result ->
            if (result.policyTimedOut) Text("Maia belum selesai. Hitung ulang untuk mencoba lagi.", style = MaterialTheme.typography.bodyMedium)
            else if (result.bestMove == null) Text("Posisi selesai. Tidak ada langkah legal.", style = MaterialTheme.typography.titleMedium)
            else if (result.lines.isEmpty()) {
                moveHint(result.bestMove, result.bestMove, state)?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
            }
            result.lines.filter { it.pv.isNotEmpty() }.forEach { line ->
                val caption = lineCaption(line, state, 6) ?: return@forEach
                val click = if (state.settings.hint == AnalysisSettings.Hint.FULL)
                    Modifier.clickable(onClickLabel = "Tinjau variasi") {
                        replayTitle = "Variasi ${line.rank}"
                        replay = ChessGame.Record(state.fen, line.pv)
                    } else Modifier
                Row(Modifier.fillMaxWidth().then(click).padding(vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(caption, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (line.rank == 1) FontWeight.SemiBold else FontWeight.Normal)
                    Text(line.probability?.let { "${kotlin.math.round(it).toInt()}%" }
                        ?: line.evaluation.whiteLabel(whiteToMove), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        val times = listOfNotNull(state.visionMs?.let { "Vision $it ms" }, search?.searchMs?.let { "${state.settings.engineChoice.label} $it ms" },
            search?.depth?.let { "Depth $it" }, search?.startupMs?.let { "Muat engine $it ms" })
        if (times.isNotEmpty()) Text(times.joinToString(" · "), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        state.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(model::flipDisplay) { Text("Balik tampilan") }
            TextButton({ showFen = !showFen }) { Text(if (showFen) "Tutup FEN" else "Rincian FEN") }
            OutlinedButton({
                val fen = model.validatedFen()
                if (fen != null) context.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("FEN", fen))
            }, enabled = turnKnown) { Text("Salin FEN") }
            val records = (state.earlierRecords + listOfNotNull((state.exportRecord ?: state.record)
                ?.takeIf { it.moves.isNotEmpty() })).distinct()
            records.lastOrNull()?.let { record ->
                TextButton({
                    replayTitle = if (records.size > 1) "Segmen terakhir" else "Riwayat"
                    replay = record
                }) { Text("Riwayat") }
                OutlinedButton({
                    coroutine.launch {
                        val pgn = withContext(Dispatchers.Default) { records.joinToString("\n") { it.pgn() } }
                        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("PGN", pgn))
                    }
                }) { Text("Salin PGN") }
            }
        }
        if (showFen) {
            OutlinedTextField(state.fen, { if (it.length <= 120) model.editFen(it) }, Modifier.fillMaxWidth(),
                label = { Text("FEN") }, readOnly = !manual, maxLines = 3, isError = state.error != null,
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
            if (manual) Text("Sesuaikan hak rokade dan en passant bila kamu punya riwayat posisinya.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    replay?.let { ReplayDialog(replayTitle, it, state, close = { replay = null }) }
    val square = editing
    if (square != null && manual) {
        PieceDialog(square, onClose = { editing = null }) { piece ->
            model.replacePiece(square, piece)
            editing = null
        }
    }
}

@Composable
private fun Panel(title: String, body: @Composable ColumnScope.() -> Unit) {
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            body()
        }
    }
}

@Composable
private fun PieceDialog(square: Int, onClose: () -> Unit, choose: (Char) -> Unit) {
    val names = listOf("Raja", "Ratu", "Benteng", "Gajah", "Kuda", "Pion")
    val symbols = "kqrbnp"
    val name = "${'a' + square % 8}${8 - square / 8}"
    AlertDialog(onDismissRequest = onClose, title = { Text("Petak $name") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            for (i in names.indices) {
                Row(Modifier.fillMaxWidth()) {
                    TextButton({ choose(symbols[i].uppercaseChar()) }, Modifier.weight(1f)) { Text("${names[i]} putih") }
                    TextButton({ choose(symbols[i]) }, Modifier.weight(1f)) { Text("${names[i]} hitam") }
                }
            }
        }
    }, confirmButton = { TextButton({ choose('.') }) { Text("Kosongkan") } }, dismissButton = {
        TextButton(onClose) { Text("Batal") }
    })
}
