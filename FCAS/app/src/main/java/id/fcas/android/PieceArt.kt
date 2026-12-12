package id.fcas.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory

internal object PieceArt {
    private val sets = mutableMapOf<PieceSet, Map<Char, Bitmap>>()

    fun get(context: Context, set: PieceSet): Map<Char, Bitmap> = sets.getOrPut(set) {
        "KQRBNPkqrbnp".mapNotNull { piece ->
            val side = if (piece.isUpperCase()) 'w' else 'b'
            val art = runCatching {
                context.assets.open("pieces/${set.asset}/$side${piece.uppercaseChar()}.png").use(BitmapFactory::decodeStream)
            }.getOrNull()
            art?.let { piece to it }
        }.toMap()
    }
}
