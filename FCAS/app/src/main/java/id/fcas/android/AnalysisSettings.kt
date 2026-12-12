package id.fcas.android

import android.content.SharedPreferences
import id.fcas.core.StockfishEngine

internal data class AnalysisSettings(
    val engineChoice: EngineChoice = EngineChoice.STOCKFISH,
    val preset: Preset = Preset.QUICK,
    val candidates: Int = 3,
    val engineThreads: Int? = null,
    val engineHash: Int? = null,
    val depth: Int? = null,
    val strength: Int? = null,
    val skill: Int = 20,
    val maiaElo: Int = 1500,
    val fusionElo: Int = 2600,
    val opponentElo: Int = 1500,
    val fusionStyle: FusionStyle = FusionStyle.BALANCED,
    val fusionWeight: Int = 60,
    val autoSearch: Boolean = true,
    val autoFollow: Boolean = true,
    val autoSide: AutoSide = AutoSide.BOTH,
    val overlay: Boolean = false,
    val panelBoard: Boolean = true,
    val panelEvaluation: Boolean = true,
    val panelSan: Boolean = true,
    val panelDocked: Boolean = true,
    val panelWidth: Int = PanelGeometry.DEFAULT_WIDTH,
    val panelHeight: Int = PanelGeometry.DEFAULT_HEIGHT,
    val suggestions: Boolean = true,
    val reply: Boolean = true,
    val future: Boolean = false,
    val coordinates: Boolean = true,
    val controlDots: Boolean = false,
    val threats: Boolean = true,
    val hint: Hint = Hint.FULL,
    val movesOnDemand: Boolean = false,
    val feedback: Boolean = true,
    val learning: Boolean = false,
    val control: Boolean = false,
    val palette: BoardPalette = BoardPalette.MOSS,
    val pieceSet: PieceSet = PieceSet.CBURNETT,
    val speech: Boolean = false,
    val speechRate: SpeechRate = SpeechRate.NORMAL
) {
    enum class Preset(val label: String, val timeMs: Int, val threads: Int, val hash: Int) {
        QUICK("Cepat", 250, 1, 16),
        BALANCED("Seimbang", 650, 2, 32),
        DEEP("Mendalam", 1800, 2, 64)
    }

    enum class AutoSide(val label: String) {
        BOTH("Semua"), WHITE("Putih"), BLACK("Hitam");

        fun includes(white: Boolean) = this == BOTH || (this == WHITE && white) || (this == BLACK && !white)
    }

    enum class SpeechRate(val label: String, val value: Float) {
        SLOW("Pelan", 0.8f), NORMAL("Normal", 1f), FAST("Cepat", 1.25f)
    }

    enum class Hint(val label: String) {
        FULL("Langkah"), PIECE("Bidak"), TARGET("Tujuan"), NONE("Sembunyikan")
    }

    enum class FusionStyle(val label: String) {
        BALANCED("Balanced"), HUMAN("Human"), SOLID("Solid"), AGGRESSIVE("Aggressive"),
        POSITIONAL("Positional"), TACTICAL("Tactical"), BUNKER("Bunker Goblin"),
        PORCUPINE("Porcupine Accountant"), TURTLE("Paranoid Turtle"), SQUIRREL("Caffeinated Squirrel"),
        QUEEN_RETIREMENT("Queen Retirement Club")
    }

    fun engine() = StockfishEngine.Options(
        preset.timeMs, candidates, engineThreads ?: preset.threads, engineHash ?: preset.hash,
        elo = strength, skill = skill, depthLimit = depth
    )

    fun neural() = AcasEngine.Options(
        engine(), if (engineChoice == EngineChoice.MAIA) maiaElo else fusionElo,
        opponentElo.coerceAtMost(if (engineChoice == EngineChoice.MAIA) 2600 else 3200),
        fusionStyle.label, fusionWeight, learning
    )

    fun searchConfiguration(): Any = if (engineChoice == EngineChoice.STOCKFISH) engine() else neural()

    fun write(prefs: SharedPreferences) {
        prefs.edit().putString("engine-choice", engineChoice.name)
            .putString("preset", preset.name).putInt("candidates", candidates)
            .putInt("threads", engineThreads ?: 0).putInt("hash", engineHash ?: 0).putInt("depth", depth ?: 0)
            .putInt("strength", strength ?: 0).putInt("skill", skill)
            .putInt("maia-elo", maiaElo).putInt("fusion-elo", fusionElo).putInt("opponent-elo", opponentElo)
            .putString("fusion-style", fusionStyle.name).putInt("fusion-weight", fusionWeight)
            .putBoolean("auto-search", autoSearch).putBoolean("auto-follow", autoFollow)
            .putString("auto-side", autoSide.name).putBoolean("overlay", overlay).putBoolean("suggestions", suggestions)
            .putBoolean("panel-board", panelBoard).putBoolean("panel-evaluation", panelEvaluation)
            .putBoolean("panel-san", panelSan).putBoolean("panel-docked", panelDocked)
            .putInt("panel-window-width", panelWidth).putInt("panel-window-height", panelHeight)
            .putBoolean("future", future).putBoolean("coordinates", coordinates).putBoolean("control-dots", controlDots)
            .putBoolean("threats", threats).putString("hint", hint.name).putBoolean("on-demand", movesOnDemand)
            .putBoolean("feedback", feedback).putBoolean("learning", learning)
            .putBoolean("reply", reply).putBoolean("control", control).putString("palette", palette.name)
            .putString("piece-set", pieceSet.name)
            .putBoolean("speech", speech).putString("speech-rate", speechRate.name).apply()
    }

    companion object {
        fun read(prefs: SharedPreferences) = AnalysisSettings(
            engineChoice = prefs.choice("engine-choice", EngineChoice.STOCKFISH),
            preset = Preset.entries.firstOrNull { it.name == prefs.getString("preset", null) } ?: Preset.QUICK,
            candidates = prefs.getInt("candidates", 3).coerceIn(1, 5),
            engineThreads = prefs.getInt("threads", 0).takeIf { it in 1..4 },
            engineHash = prefs.getInt("hash", 0).takeIf { it in 16..128 },
            depth = prefs.getInt("depth", 0).takeIf { it in 1..30 },
            strength = prefs.getInt("strength", 0).takeIf { it in 1320..3190 },
            skill = prefs.getInt("skill", 20).coerceIn(0, 20),
            maiaElo = prefs.getInt("maia-elo", 1500).coerceIn(600, 2600),
            fusionElo = prefs.getInt("fusion-elo", 2600).coerceIn(600, 3200),
            opponentElo = prefs.getInt("opponent-elo", 1500).coerceIn(600, 3200),
            fusionStyle = prefs.choice("fusion-style", FusionStyle.BALANCED),
            fusionWeight = prefs.getInt("fusion-weight", 60).coerceIn(0, 95),
            autoSearch = prefs.getBoolean("auto-search", true),
            autoFollow = prefs.getBoolean("auto-follow", true),
            autoSide = AutoSide.entries.firstOrNull { it.name == prefs.getString("auto-side", null) } ?: AutoSide.BOTH,
            overlay = prefs.getBoolean("overlay", false),
            panelBoard = prefs.getBoolean("panel-board", true),
            panelEvaluation = prefs.getBoolean("panel-evaluation", true),
            panelSan = prefs.getBoolean("panel-san", true),
            panelDocked = prefs.getBoolean("panel-docked", true),
            panelWidth = prefs.getInt("panel-window-width", PanelGeometry.DEFAULT_WIDTH).coerceIn(PanelGeometry.WIDTH_RANGE),
            panelHeight = prefs.getInt("panel-window-height", PanelGeometry.DEFAULT_HEIGHT).coerceIn(PanelGeometry.HEIGHT_RANGE),
            suggestions = prefs.getBoolean("suggestions", true),
            reply = prefs.getBoolean("reply", true),
            future = prefs.getBoolean("future", false),
            coordinates = prefs.getBoolean("coordinates", true),
            controlDots = prefs.getBoolean("control-dots", false),
            threats = prefs.getBoolean("threats", true),
            hint = prefs.choice("hint", Hint.FULL),
            movesOnDemand = prefs.getBoolean("on-demand", false),
            feedback = prefs.getBoolean("feedback", true),
            learning = prefs.getBoolean("learning", false),
            control = prefs.getBoolean("control", false),
            palette = BoardPalette.entries.firstOrNull { it.name == prefs.getString("palette", null) } ?: BoardPalette.MOSS,
            pieceSet = prefs.choice("piece-set", PieceSet.CBURNETT),
            speech = prefs.getBoolean("speech", false),
            speechRate = SpeechRate.entries.firstOrNull { it.name == prefs.getString("speech-rate", null) } ?: SpeechRate.NORMAL
        )

        private inline fun <reified T : Enum<T>> SharedPreferences.choice(key: String, default: T) =
            enumValues<T>().firstOrNull { it.name == getString(key, null) } ?: default
    }
}

internal enum class PieceSet(val label: String, val asset: String) {
    CBURNETT("Cburnett", "cburnett"), MERIDA("Merida", "merida"), STAUNTY("Staunty", "staunty")
}

internal enum class BoardPalette(val label: String, val light: Int, val dark: Int) {
    MOSS("Hijau", 0xffdcdcbf.toInt(), 0xff719475.toInt()),
    SAND("Kayu", 0xffeed8ba.toInt(), 0xffad8059.toInt()),
    SLATE("Biru", 0xffdce5ec.toInt(), 0xff7189a2.toInt())
}
