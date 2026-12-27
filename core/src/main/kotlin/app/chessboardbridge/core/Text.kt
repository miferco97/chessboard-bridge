package app.chessboardbridge.core

/** A text for the user in both languages. The log always holds the English one. */
data class Text(val en: String, val es: String) {
    operator fun get(language: String) = if (language == "es") es else en
    override fun toString() = en
}

private class Noun(val en: String, val es: String, val feminine: Boolean)

private fun noun(piece: Char): Noun {
    val white = piece.isUpperCase()
    val (en, es) = when (piece.lowercaseChar()) {
        'k' -> "king" to "rey"
        'q' -> "queen" to "dama"
        'r' -> "rook" to "torre"
        'b' -> "bishop" to "alfil"
        'n' -> "knight" to "caballo"
        else -> "pawn" to "peón"
    }
    val feminine = es == "dama" || es == "torre"
    val colour = (if (white) "blanc" else "negr") + if (feminine) "a" else "o"
    return Noun((if (white) "white " else "black ") + en, "$es $colour", feminine)
}

/** For example "black bishop" and "alfil negro". */
fun pieceName(piece: Char) = noun(piece).run { Text(en, es) }

/** The texts of [Places]. Spanish needs the gender of the piece. */
internal object PlaceTexts {
    fun missing(piece: Char) = noun(piece).run {
        Text(
            "A $en is not on the board. Put it at the side, off the squares.",
            "Falta ${if (feminine) "una" else "un"} $es en el tablero. Pon${if (feminine) "la" else "lo"} a un lado, fuera de las casillas.",
        )
    }

    fun onTheEdge(piece: Char, beside: String, free: String?) = move(
        piece, beside, free, Text("stands on the edge", "está en el borde"), Text("Move it away from the edge.", "Apárta@ del borde."),
    )

    fun tooClose(piece: Char, beside: String, free: String?, other: Char) = move(
        piece, beside, free,
        noun(other).run { Text("is too close to the $en", "está demasiado cerca ${if (feminine) "de la" else "del"} $es") },
        Text("Move it a little further away.", "Sepára@ un poco más."),
    )

    /** A free place beside the same square is no help as a name, so then the text only says [away]. "@" stands for the Spanish pronoun. */
    private fun move(piece: Char, beside: String, free: String?, reason: Text, away: Text) = noun(piece).run {
        val named = free != null && free != beside
        Text(
            "${en.replaceFirstChar(Char::uppercase)} beside $beside ${reason.en}. " +
                (if (named) "Move it to the free place beside $free." else away.en),
            "${if (feminine) "La" else "El"} $es junto a $beside ${reason.es}. " +
                (if (named) (if (feminine) "Muévela" else "Muévelo") + " al sitio libre junto a $free." else away.es.replace("@", if (feminine) "la" else "lo")),
        )
    }
}
