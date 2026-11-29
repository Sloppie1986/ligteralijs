package nl.sloppie.assistent

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Timers, wekkers en herinneringen, net als bij andere spraakassistenten.
 * Thread-safe: Claude zet ze vanaf een achtergronddraad, de service controleert elke seconde.
 */
class Wekker(private val opslaan: (String) -> Unit, opgeslagen: String) {

    enum class Soort { TIMER, WEKKER, HERINNERING }

    data class Klok(val id: Long, val soort: Soort, val naam: String, val eind: Long, val duurSec: Long = 0)

    private val klokken = mutableListOf<Klok>()
    private var volgendId = 1L

    init {
        runCatching {
            val a = JSONArray(opgeslagen)
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                klokken += Klok(o.getLong("id"), Soort.valueOf(o.getString("soort")), o.getString("naam"), o.getLong("eind"), o.optLong("duur"))
            }
            volgendId = (klokken.maxOfOrNull { it.id } ?: 0) + 1
        }
    }

    @Synchronized private fun bewaar() {
        val a = JSONArray()
        klokken.forEach {
            a.put(JSONObject().put("id", it.id).put("soort", it.soort.name).put("naam", it.naam).put("eind", it.eind).put("duur", it.duurSec))
        }
        opslaan(a.toString())
    }

    @Synchronized fun zet(soort: Soort, naam: String, eind: Long, duurSec: Long = 0): Klok {
        val k = Klok(volgendId++, soort, naam.trim(), eind, duurSec)
        klokken += k
        bewaar()
        return k
    }

    /** Geeft de klokken die nu afgaan en haalt ze uit de lijst. */
    @Synchronized fun verlopen(nu: Long = System.currentTimeMillis()): List<Klok> {
        val af = klokken.filter { it.eind <= nu }
        if (af.isNotEmpty()) { klokken -= af.toSet(); bewaar() }
        return af
    }

    /** Stopt klokken met deze naam (of van deze soort), of alles als naam leeg is. */
    @Synchronized fun schrap(naam: String?, soort: Soort?): Int {
        val weg = klokken.filter { k ->
            (soort == null || k.soort == soort) &&
                (naam.isNullOrBlank() || k.naam.contains(naam.trim(), ignoreCase = true))
        }
        klokken -= weg.toSet()
        bewaar()
        return weg.size
    }

    @Synchronized fun overzicht(nu: Long = System.currentTimeMillis()): String {
        if (klokken.isEmpty()) return "Er lopen geen timers, wekkers of herinneringen."
        return klokken.sortedBy { it.eind }.joinToString("\n") { k ->
            val wanneer = TIJD.format(Instant.ofEpochMilli(k.eind).atZone(ZoneId.systemDefault()))
            val nog = (k.eind - nu) / 1000
            "${k.soort.name.lowercase()} '${k.naam}': om $wanneer, nog ${duurTekst(nog)}"
        }
    }

    companion object {
        private val TIJD = DateTimeFormatter.ofPattern("EEEE HH:mm:ss", Locale("nl", "NL"))

        fun duurTekst(sec: Long): String {
            val s = sec.coerceAtLeast(0)
            val u = s / 3600; val m = (s % 3600) / 60; val r = s % 60
            return buildList {
                if (u > 0) add("$u uur")
                if (m > 0) add("$m ${if (m == 1L) "minuut" else "minuten"}")
                if (r > 0 && u == 0L) add("$r ${if (r == 1L) "seconde" else "seconden"}")
            }.ifEmpty { listOf("0 seconden") }.joinToString(" en ")
        }
    }
}
