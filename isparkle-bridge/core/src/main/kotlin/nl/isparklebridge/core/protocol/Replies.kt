package nl.isparklebridge.core.protocol

/** Antwoord van de lampjes op RX. */
sealed interface Reply {
    /** "NNAK": commando met volgnummer NN is uitgevoerd. */
    data class Ack(val sequence: Int) : Reply
    /** Begint met het juiste volgnummer maar is geen AK: afgewezen. */
    data class Rejected(val sequence: Int, val text: String) : Reply
    /** Hoort niet bij het lopende commando (ander volgnummer of onbekende tekst). */
    data class Unrelated(val text: String) : Reply
}

object Replies {
    fun prefix(sequence: Int): String {
        require(sequence in 0..99)
        return sequence.toString().padStart(2, '0')
    }

    /** Eén byte per teken; \0, \r, \n en spaties worden verwijderd. */
    fun clean(data: ByteArray): String = buildString {
        for (b in data) {
            val c = (b.toInt() and 0xFF).toChar()
            if (c != '\u0000' && c != '\r' && c != '\n' && c != ' ') append(c)
        }
    }

    fun classify(text: String, expectedSequence: Int): Reply {
        val p = prefix(expectedSequence)
        return when {
            text == p + "AK" -> Reply.Ack(expectedSequence)
            text.startsWith(p) -> Reply.Rejected(expectedSequence, text)
            else -> Reply.Unrelated(text)
        }
    }
}
