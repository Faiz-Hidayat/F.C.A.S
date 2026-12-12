package id.fcas.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

private enum class SettingPage(val label: String) {
    ENGINE("Engine"), PANEL("Panel"), BOARD("Papan"), TRAINING("Latihan")
}

@Composable
internal fun SettingsDialog(
    state: FcasSession.State,
    model: FcasSession,
    openBook: () -> Unit,
    close: () -> Unit
) {
    var page by remember { mutableStateOf(SettingPage.ENGINE) }
    val settings = state.settings
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Setelan F.C.A.S.") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Choices(null, page, SettingPage.entries, { it.label }) { page = it }
                key(page) { Column(Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    when (page) {
                        SettingPage.ENGINE -> EngineSettings(state, model, openBook)
                        SettingPage.PANEL -> PanelSettings(settings, model)
                        SettingPage.BOARD -> BoardSettings(settings, model)
                        SettingPage.TRAINING -> TrainingSettings(settings, model)
                    }
                } }
            }
        },
        confirmButton = { TextButton(close) { Text("Selesai") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EngineSettings(state: FcasSession.State, model: FcasSession, openBook: () -> Unit) {
    val settings = state.settings
    val kind = settings.engineChoice
    Choices("Engine analisis", kind, EngineChoice.entries, { it.label }) { value ->
        model.configure { it.copy(engineChoice = value) }
    }
    Choices("Kandidat", settings.candidates, (1..5).toList(), Int::toString) { value ->
        model.configure { it.copy(candidates = value) }
    }
    if (kind != EngineChoice.MAIA) {
        Choices("Profil pencarian", settings.preset, AnalysisSettings.Preset.entries, { it.label }) { value ->
            model.configure { it.copy(preset = value) }
        }
        val engine = settings.engine()
        Text("${engine.timeMs} ms · hash ${engine.hashMb} MiB", style = MaterialTheme.typography.bodySmall)
        Choices("Hash (MiB)", settings.engineHash, listOf(null, 16, 32, 64, 128), { it?.toString() ?: "Profil" }) { value ->
            model.configure { it.copy(engineHash = value) }
        }
        Choices("Batas depth", settings.depth, listOf(null, 8, 12, 18, 24), { it?.toString() ?: "Otomatis" }) { value ->
            model.configure { it.copy(depth = value) }
        }
    }
    if (kind == EngineChoice.STOCKFISH) {
        Choices("Thread", settings.engineThreads, listOf(null, 1, 2, 4), { it?.toString() ?: "Profil" }) { value ->
            model.configure { it.copy(engineThreads = value) }
        }
        Choices("Batas kekuatan (Elo)", settings.strength, listOf(null, 1500, 1800, 2200, 2600),
            { it?.toString() ?: "Maks" }) { value ->
            model.configure { it.copy(strength = value) }
        }
        if (settings.strength == null) {
            Choices("Skill Stockfish", settings.skill, listOf(0, 5, 10, 15, 20), Int::toString) { value ->
                model.configure { it.copy(skill = value) }
            }
        }
    } else {
        val fusion = kind == EngineChoice.FUSION
        val rating = if (fusion) settings.fusionElo else settings.maiaElo
        NumberSlider("Elo engine", rating, 600..if (fusion) 3200 else 2600, 50) { value ->
            model.configure { if (fusion) it.copy(fusionElo = value) else it.copy(maiaElo = value) }
        }
        val maxOpponent = if (fusion) 3200 else 2600
        NumberSlider("Elo lawan", settings.opponentElo.coerceAtMost(maxOpponent), 600..maxOpponent, 50) { value ->
            model.configure { it.copy(opponentElo = value) }
        }
        if (fusion) {
            Choices("Kepribadian Fusion", settings.fusionStyle, AnalysisSettings.FusionStyle.entries, { it.label }) { value ->
                model.configure { it.copy(fusionStyle = value) }
            }
            NumberSlider("Bobot Stockfish (%)", settings.fusionWeight, 0..95, 5) { value ->
                model.configure { it.copy(fusionWeight = value) }
            }
        }
    }

    Text("Opening Book", style = MaterialTheme.typography.titleSmall)
    Text(state.book?.fileName ?: "Pilih Polyglot .bin atau .epd dengan anotasi langkah.",
        style = MaterialTheme.typography.bodySmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(openBook, enabled = !state.bookBusy) { Text(if (state.bookBusy) "Membuka…" else "Impor buku") }
        TextButton(model::useBuiltinBook, enabled = !state.bookBusy) { Text("Buku bawaan") }
        if (state.book?.fileName != null) {
            TextButton(model::removeBook, enabled = !state.bookBusy) { Text("Lepaskan") }
        }
    }
    state.bookMessage?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
}

@Composable
private fun PanelSettings(settings: AnalysisSettings, model: FcasSession) {
    ToggleRow("Tampilkan papan visual", settings.panelBoard) { value -> model.configure { it.copy(panelBoard = value) } }
    ToggleRow("Tampilkan evaluasi", settings.panelEvaluation) { value -> model.configure { it.copy(panelEvaluation = value) } }
    ToggleRow("Notasi SAN", settings.panelSan) { value -> model.configure { it.copy(panelSan = value) } }
    ToggleRow("Tempel di tepi bawah", settings.panelDocked) { value -> model.configure { it.copy(panelDocked = value) } }
    NumberSlider("Lebar panel (dp)", settings.panelWidth, PanelGeometry.WIDTH_RANGE, 4) { value ->
        model.configure { it.copy(panelWidth = value) }
    }
    NumberSlider("Tinggi panel (dp)", settings.panelHeight, PanelGeometry.HEIGHT_RANGE, 4) { value ->
        model.configure { it.copy(panelHeight = value) }
    }
}

@Composable
private fun BoardSettings(settings: AnalysisSettings, model: FcasSession) {
    Choices("Tema papan", settings.palette, BoardPalette.entries, { it.label }) { value ->
        model.configure { it.copy(palette = value) }
    }
    Choices("Set bidak", settings.pieceSet, PieceSet.entries, { it.label }) { value ->
        model.configure { it.copy(pieceSet = value) }
    }
    ToggleRow("Koordinat papan", settings.coordinates) { value -> model.configure { it.copy(coordinates = value) } }
    ToggleRow("Panah saran", settings.suggestions) { value -> model.configure { it.copy(suggestions = value) } }
    if (settings.suggestions) {
        ToggleRow("Panah balasan lawan", settings.reply) { value -> model.configure { it.copy(reply = value) } }
        ToggleRow("Panah lanjutan variasi", settings.future) { value -> model.configure { it.copy(future = value) } }
    }
    ToggleRow("Titik merah pada bidak terancam", settings.threats) { value -> model.configure { it.copy(threats = value) } }
    ToggleRow("Kontrol petak", settings.control) { value -> model.configure { it.copy(control = value) } }
    if (settings.control) {
        ToggleRow("Kontrol petak berupa titik", settings.controlDots) { value -> model.configure { it.copy(controlDots = value) } }
    }
}

@Composable
private fun TrainingSettings(settings: AnalysisSettings, model: FcasSession) {
    ToggleRow("Mode belajar setelah langkah", settings.learning) { value ->
        model.configure { it.copy(learning = value) }
    }
    ToggleRow("Umpan balik langkah", settings.feedback) { value -> model.configure { it.copy(feedback = value) } }
    ToggleRow("Ikuti papan yang terbaca otomatis", settings.autoFollow) { value ->
        model.configure { it.copy(autoFollow = value) }
    }
    ToggleRow("Analisis otomatis", settings.autoSearch) { value ->
        model.configure { it.copy(autoSearch = value) }
    }
    if (settings.autoSearch) {
        Choices("Analisis otomatis saat giliran", settings.autoSide, AnalysisSettings.AutoSide.entries, { it.label }) { value ->
            model.configure { it.copy(autoSide = value) }
        }
    }
    ToggleRow("Analisis bidak yang diketuk", settings.movesOnDemand) { value ->
        model.configure { it.copy(movesOnDemand = value) }
    }
    Choices("Detail petunjuk", settings.hint, AnalysisSettings.Hint.entries, { it.label }) { value ->
        model.configure { it.copy(hint = value) }
    }
    ToggleRow("Bacakan langkah terbaik", settings.speech) { value ->
        model.configure { it.copy(speech = value) }
    }
    if (settings.speech) {
        Choices("Kecepatan suara", settings.speechRate, AnalysisSettings.SpeechRate.entries, { it.label }) { value ->
            model.configure { it.copy(speechRate = value) }
        }
    }
}

@Composable
private fun NumberSlider(label: String, value: Int, range: IntRange, increment: Int, change: (Int) -> Unit) {
    var draft by remember(value) { mutableFloatStateOf(value.toFloat()) }
    val rounded = (draft / increment).roundToInt() * increment
    Column {
        Text("$label · $rounded", style = MaterialTheme.typography.bodySmall)
        Slider(draft, { draft = it }, valueRange = range.first.toFloat()..range.last.toFloat(),
            onValueChangeFinished = { change(rounded.coerceIn(range)) })
    }
}

@Composable
internal fun ToggleRow(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked, onCheckedChange = null)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> Choices(title: String?, chosen: T, options: List<T>, label: (T) -> String, choose: (T) -> Unit) {
    Column {
        title?.let { Text(it, style = MaterialTheme.typography.labelLarge) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { value -> FilterChip(chosen == value, { choose(value) }, label = { Text(label(value)) }) }
        }
    }
}
