package id.fcas.android

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import id.fcas.core.BookMove
import id.fcas.core.ChessPosition
import id.fcas.core.OpeningBook
import id.fcas.core.PolyglotKeys
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal class OpeningBooks(private val context: Context) {
    data class Position(val fen: String, val engine: EngineChoice, val fileName: String?,
        val moves: List<BookMove>, val opening: String?)

    private data class Loaded(val file: File, val reader: OpeningBook)
    private val prefs = context.getSharedPreferences("books", Context.MODE_PRIVATE)
    private val directory = File(context.filesDir, "opening-books")
    private val keys by lazy {
        PolyglotKeys(context.assets.open("polyglot-keys.txt").bufferedReader().use { it.readLines() })
    }
    private val openings by lazy {
        context.assets.open("openings.tsv").bufferedReader().useLines { lines ->
            lines.associate { line ->
                val (fen, eco, title) = line.split('\t', limit = 3)
                keys.hash(fen) to "$eco · $title"
            }
        }
    }
    private val cache = mutableMapOf<EngineChoice, Loaded>()
    private val builtin by lazy { OpeningBook.Epd(context.assets.open("builtin-openings.epd").bufferedReader()) }

    @Synchronized
    fun selectBuiltin(kind: EngineChoice) {
        check(prefs.edit().putBoolean(builtinKey(kind), true).commit()) { "Pilihan buku gagal disimpan." }
    }

    @Synchronized
    fun import(uri: Uri, kind: EngineChoice) {
        val name = fileName(uri)
        val extension = name.substringAfterLast('.', "").lowercase()
        require(extension in setOf("bin", "epd")) { "Pilih buku Polyglot .bin atau .epd beranotasi." }
        val limit = if (extension == "bin") 64L * 1024 * 1024 else 12L * 1024 * 1024
        check(directory.isDirectory || directory.mkdirs())
        val stage = File.createTempFile("import-", ".$extension", directory)
        try {
            val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Buku tidak dapat dibuka.")
            input.use { source ->
                stage.outputStream().buffered().use { sink ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val count = source.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= limit) { "Ukuran maksimum buku .${extension} adalah ${limit / 1024 / 1024} MiB." }
                        sink.write(buffer, 0, count)
                    }
                }
            }
            val parsed = reader(stage)
            if (parsed is OpeningBook.Polyglot) parsed.validateOrder()
            val target = File(directory, "book-${kind.name.lowercase()}-${stage.name}")
            Files.move(stage.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            val previous = savedPath(kind)
            if (!prefs.edit().putString(pathKey(kind), target.name).putString(nameKey(kind), name)
                    .remove(builtinKey(kind)).commit()) {
                target.delete()
                throw IOException("Buku gagal disimpan.")
            }
            cache[kind] = Loaded(target, if (parsed is OpeningBook.Polyglot) OpeningBook.Polyglot(target, keys) else parsed)
            previous?.delete()
        } finally {
            stage.delete()
        }
    }

    @Synchronized
    fun remove(kind: EngineChoice) {
        if (prefs.getBoolean(builtinKey(kind), false)) {
            check(prefs.edit().remove(builtinKey(kind)).commit()) { "Pilihan buku gagal disimpan." }
            return
        }
        val previous = savedPath(kind)
        if (!prefs.edit().remove(pathKey(kind)).remove(nameKey(kind)).commit()) {
            throw IOException("Buku gagal dihapus.")
        }
        cache.remove(kind)
        previous?.delete()
    }

    @Synchronized
    fun lookup(fen: String, kind: EngineChoice, limit: Int): Position {
        val file = savedPath(kind)?.takeIf(File::isFile)
        val useBuiltin = prefs.getBoolean(builtinKey(kind), false)
        val name = if (useBuiltin) "Buku ECO bawaan" else file?.let { prefs.getString(nameKey(kind), null) }
        val position = runCatching { ChessPosition.validate(fen) }.getOrNull()
        if (position == null) return Position(fen, kind, name, emptyList(), null)
        val opening = openings[keys.hash(position)]
        val book = if (useBuiltin) builtin else file?.let {
            cache[kind]?.takeIf { cached -> cached.file == file }?.reader
                ?: reader(file).also { current -> cache[kind] = Loaded(file, current) }
        }
        return Position(fen, kind, name, book?.lookup(position, limit).orEmpty(), opening)
    }

    private fun reader(file: File): OpeningBook = when (file.extension) {
        "bin" -> OpeningBook.Polyglot(file, keys)
        "epd" -> OpeningBook.Epd(file)
        else -> error("Format buku tidak didukung.")
    }

    private fun pathKey(kind: EngineChoice) = "${kind.name}-path"
    private fun nameKey(kind: EngineChoice) = "${kind.name}-name"
    private fun builtinKey(kind: EngineChoice) = "${kind.name}-builtin"
    private fun savedPath(kind: EngineChoice) =
        prefs.getString(pathKey(kind), null)?.takeIf { File(it).name == it }?.let { File(directory, it) }

    private fun fileName(uri: Uri): String {
        val result = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment?.substringAfterLast('/')
        return result?.takeIf(String::isNotBlank)?.take(160) ?: throw IOException("Nama buku tidak tersedia.")
    }
}
