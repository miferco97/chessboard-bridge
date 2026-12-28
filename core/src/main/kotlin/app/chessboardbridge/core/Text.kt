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

/** Without the colour and with an article, for example "a rook" and "una torre". */
private fun aPiece(piece: Char) = noun(piece).run { Text("a ${en.substringAfter(' ')}", "${if (feminine) "una" else "un"} ${es.substringBefore(' ')}") }

private fun either(names: List<String>, or: String) = if (names.size < 2) names.joinToString() else names.dropLast(1).joinToString() + " $or " + names.last()

/** A pawn on [square] stands for [piece], because the set has no further one. */
internal fun standsFor(square: Int, piece: Char) = aPiece(piece).let {
    Text("The pawn on ${squareName(square)} is ${it.en}.", "El peón de ${squareName(square)} es ${it.es}.")
}

/** The pawn stands on the last rank. [pieces]: the new pieces that the set still has. */
internal fun choosePiece(square: String, pieces: String): Text {
    val names = pieces.map(::aPiece)
    val replace = Text(
        "Replace the pawn on $square with ${either(names.map { it.en }, "or")}.",
        "Cambia el peón de $square por ${either(names.map { it.es }, "o")}.",
    )
    return when (pieces.length) {
        0 -> Text(
            "Play this move on the screen and choose the piece there. The pawn stays on $square and counts as that piece.",
            "Haz esta jugada en la pantalla y elige allí la pieza. El peón se queda en $square y cuenta como esa pieza.",
        )
        4 -> Text("${replace.en} If you do not have the piece, play this move on the screen.", "${replace.es} Si no tienes la pieza, haz esta jugada en la pantalla.")
        else -> Text(
            "${replace.en} For another piece, play this move on the screen: the pawn stays and counts as that piece.",
            "${replace.es} Para otra pieza, haz esta jugada en la pantalla: el peón se queda y cuenta como esa pieza.",
        )
    }
}

/** The user must play [move] on the screen, because the app may not send it. */
internal fun playOnScreen(move: Move): Text {
    val from = squareName(move.from)
    val to = squareName(move.to)
    val choice = move.promotion?.let(::noun)?.run {
        Text(" and choose the ${en.substringAfter(' ')}", " y elige ${if (feminine) "la" else "el"} ${es.substringBefore(' ')}")
    }
    return Text("Now play $from to $to on the screen${choice?.en.orEmpty()}.", "Ahora juega de $from a $to en la pantalla${choice?.es.orEmpty()}.")
}

/** The texts of [Places]. Spanish needs the gender of the piece. */
internal object PlaceTexts {
    fun missing(piece: Char) = noun(piece).run {
        Text(
            "A $en is missing. Put it on the strip beside the squares.",
            "Falta ${if (feminine) "una" else "un"} $es. Pon${if (feminine) "la" else "lo"} en la franja lateral, junto a las casillas.",
        )
    }

    /** Short, for the line at the top. */
    fun away(piece: Char) = noun(piece).run {
        Text("A $en is missing. Put it beside the squares.", "Falta ${if (feminine) "una" else "un"} $es. Pon${if (feminine) "la" else "lo"} junto a las casillas.")
    }

    /** Short, for the line at the top. */
    fun offTheEdge(piece: Char, beside: String) = noun(piece).run {
        Text("Move the $en beside $beside away from the edge.", "Aparta del borde ${if (feminine) "la" else "el"} $es junto a $beside.")
    }

    /** A [free] place beside the same square is no help as a name. */
    fun onTheEdge(piece: Char, beside: String, free: String?) = noun(piece).run {
        val named = free != null && free != beside
        val it = if (feminine) "la" else "lo"
        Text(
            "The $en beside $beside stands on the edge. " + if (named) "Move it to the free place beside $free." else "Move it away from the edge.",
            "${if (feminine) "La" else "El"} $es junto a $beside está en el borde. " + if (named) "Muéve$it al sitio libre junto a $free." else "Apárta$it del borde.",
        )
    }

    fun tooClose(piece: Char, beside: String, free: String?) = noun(piece).run {
        val named = free != null && free != beside
        val it = if (feminine) "la" else "lo"
        Text(
            "The $en beside $beside is too close to another piece. " + if (named) "Move it to the free place beside $free." else "Move it away a little.",
            "${if (feminine) "La" else "El"} $es junto a $beside está demasiado cerca de otra pieza. " + if (named) "Muéve$it al sitio libre junto a $free." else "Sepára$it un poco.",
        )
    }

    fun offCentre(piece: Char, square: String) = noun(piece).run {
        Text(
            "The $en on $square is too close to another piece. Put it in the middle of its square.",
            "${if (feminine) "La" else "El"} $es de $square está demasiado cerca de otra pieza. Pon${if (feminine) "la" else "lo"} en el centro de su casilla.",
        )
    }
}
