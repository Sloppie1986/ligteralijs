package nl.sloppie.assistent

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Opdrachten die meteen op de tablet zelf worden afgehandeld, zonder internet of wachttijd.
 * Alles wat hier niet tussen zit gaat naar Claude.
 */
object Lokaal {

    sealed class Actie {
        /** Stop met praten / stop het alarm / laat maar. */
        object Stop : Actie()
        data class Zeg(val tekst: String) : Actie()
        object MicrofoonUit : Actie()
        object Vergeet : Actie()
    }

    private val STOP = Regex("^(stop|stoppen|stil|ophouden|hou op|houd op|laat maar|laat maar zitten|annuleer|annuleren|niks|niets|nee laat maar|klaar|ok(e|ay)? (stop|bedankt)|bedankt|dank je( wel)?|dankjewel)$")
    private val TIJD = Regex("^(hoe laat is het|hoe laat|wat is de tijd|tijd)( nu)?$")
    private val DATUM = Regex("^(welke dag is het( vandaag)?|wat is de datum( vandaag)?|de hoeveelste is het( vandaag)?|welke datum is het( vandaag)?)$")
    private val MIC_UIT = Regex("^(microfoon uit|niet meer luisteren|stop met luisteren|ga slapen)$")
    private val VERGEET = Regex("^(vergeet (dat|het|het gesprek|alles)|nieuw gesprek|begin opnieuw)$")

    private val NL = Locale("nl", "NL")

    fun herken(opdracht: String, nu: LocalDateTime = LocalDateTime.now()): Actie? {
        val t = opdracht.lowercase(NL).replace(Regex("[^\\p{L}0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()
        return when {
            STOP.matches(t) -> Actie.Stop
            TIJD.matches(t) -> Actie.Zeg("Het is ${tijdUitgesproken(nu.hour, nu.minute)}.")
            DATUM.matches(t) -> Actie.Zeg("Het is vandaag ${nu.format(DateTimeFormatter.ofPattern("EEEE d MMMM", NL))}.")
            MIC_UIT.matches(t) -> Actie.MicrofoonUit
            VERGEET.matches(t) -> Actie.Vergeet
            else -> null
        }
    }

    /** "14:05" -> "vijf over twee", zoals je het hardop zegt. */
    fun tijdUitgesproken(uur: Int, minuut: Int): String {
        val namen = listOf("twaalf", "een", "twee", "drie", "vier", "vijf", "zes", "zeven", "acht", "negen", "tien", "elf")
        fun u(h: Int) = namen[h % 12]
        val m = minuut
        return when {
            m == 0 -> "${u(uur)} uur"
            m == 15 -> "kwart over ${u(uur)}"
            m == 30 -> "half ${u(uur + 1)}"
            m == 45 -> "kwart voor ${u(uur + 1)}"
            m < 15 -> "$m over ${u(uur)}"
            m < 30 -> "${30 - m} voor half ${u(uur + 1)}"
            m < 45 -> "${m - 30} over half ${u(uur + 1)}"
            else -> "${60 - m} voor ${u(uur + 1)}"
        }
    }
}
