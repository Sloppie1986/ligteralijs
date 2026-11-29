package nl.sloppie.assistent

import java.text.Normalizer

/**
 * Herkent het wekwoord in wat de spraakherkenning heeft gehoord.
 * "Hé Sloppie, doe de keukenlamp aan" -> "doe de keukenlamp aan".
 * De Nederlandse herkenning schrijft "Sloppie" op allerlei manieren, dus we zijn ruim.
 */
object Wekwoord {

    private fun normaliseer(tekst: String): String =
        Normalizer.normalize(tekst.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")      // é -> e
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun varianten(woord: String): List<String> {
        val w = normaliseer(woord)
        val basis = mutableSetOf(w)
        if (w == "sloppie") basis += listOf(
            "sloppy", "slopie", "slopy", "sloppi", "slobbie", "slobby", "slappie", "sloopie",
            "slow pie", "slop pie", "slopje", "snoppie",
        )
        return basis.toList()
    }

    /**
     * Geeft null als er geen wekwoord in zit, "" als alleen het wekwoord is gezegd,
     * en anders de opdracht die erna kwam.
     */
    fun opdracht(gehoord: String, woord: String): String? {
        val tekst = normaliseer(gehoord)
        val begroeting = "(?:(?:he|hee|hey|hei|hai|hoi|hallo|ok|oke|okay|e|eh)\\s+)?"
        for (v in varianten(woord)) {
            val m = Regex("(?:^|\\s)$begroeting${Regex.escape(v)}(?:\\s|$)").find(tekst) ?: continue
            return tekst.substring(m.range.last + 1).trim()
        }
        return null
    }
}
