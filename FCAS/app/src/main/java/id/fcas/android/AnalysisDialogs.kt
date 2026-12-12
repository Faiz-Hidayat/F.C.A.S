package id.fcas.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import id.fcas.core.ChessGame
import id.fcas.core.ChessPosition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun FenDialog(onClose: () -> Unit, load: (String) -> Unit) {
    var fen by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Buka FEN") },
        text = {
            OutlinedTextField(fen, {
                if (it.length <= 160) {
                    fen = it
                    error = null
                }
            }, Modifier.fillMaxWidth(), label = { Text("FEN") }, isError = error != null,
                supportingText = { error?.let { Text(it) } }, minLines = 2, maxLines = 4)
        },
        confirmButton = {
            TextButton({
                runCatching { load(fen.trim()) }.onSuccess { onClose() }.onFailure { error = it.message }
            }, enabled = fen.isNotBlank()) { Text("Buka") }
        },
        dismissButton = { TextButton(onClose) { Text("Batal") } }
    )
}

@Composable
internal fun ReplayDialog(
    title: String,
    record: ChessGame.Record,
    appearance: FcasSession.State,
    close: () -> Unit
) {
    var positions by remember(record) { mutableStateOf(listOf(record.seed)) }
    var san by remember(record) { mutableStateOf(emptyList<String>()) }
    var ply by remember(record) { mutableIntStateOf(0) }
    LaunchedEffect(record) {
        val (timeline, notation) = withContext(Dispatchers.Default) {
            val timeline = record.positions()
            timeline to ChessGame.san(record.seed, record.moves.take(timeline.size - 1))
        }
        positions = timeline
        san = notation
    }
    val fen = positions[ply]
    val pieces = remember(fen) { ChessPosition.decode(fen.substringBefore(' ')) }
    val turn = if (ChessGame.whiteToMove(fen)) "Putih jalan" else "Hitam jalan"
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AndroidView(factory = { BoardView(it) }, modifier = Modifier.fillMaxWidth(), update = { board ->
                    board.show(appearance.copy(fen = fen, pieces = pieces, review = emptySet(),
                        lastMove = record.moves.getOrNull(ply - 1)), null)
                })
                val move = if (ply == 0) "Posisi awal" else san.getOrNull(ply - 1) ?: record.moves[ply - 1]
                Text("$move · $turn", style = MaterialTheme.typography.bodyMedium)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ ply-- }, enabled = ply > 0) { Text("Mundur") }
                    Text("$ply/${positions.lastIndex}", style = MaterialTheme.typography.labelMedium)
                    TextButton({ ply++ }, enabled = ply < positions.lastIndex) { Text("Maju") }
                }
            }
        },
        confirmButton = { TextButton(close) { Text("Tutup") } }
    )
}
