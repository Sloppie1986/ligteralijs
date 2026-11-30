package nl.sloppie.assistent

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Praat rechtstreeks met de REST-API van je eigen Home Assistant in huis. */
class HomeAssistant(private val basisUrl: String, private val token: String) {

    private val http = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private var ruimtes: Map<String, String> = emptyMap()
    private var ruimtesOpgehaald = 0L

    private fun verzoek(pad: String) = Request.Builder()
        .url(basisUrl + pad)
        .header("Authorization", "Bearer $token")

    private fun get(pad: String): String {
        http.newCall(verzoek(pad).get().build()).execute().use { r ->
            val body = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw HaFout("Home Assistant gaf ${r.code}: ${body.take(200)}")
            return body
        }
    }

    private fun post(pad: String, json: String, type: String = "application/json"): String {
        val body = json.toRequestBody(type.toMediaType())
        http.newCall(verzoek(pad).post(body).build()).execute().use { r ->
            val tekst = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw HaFout("Home Assistant gaf ${r.code}: ${tekst.take(300)}")
            return tekst
        }
    }

    /** entity_id -> ruimte (Keuken, Woonkamer, ...), 10 minuten bewaard. */
    private fun ruimtes(): Map<String, String> {
        if (System.currentTimeMillis() - ruimtesOpgehaald < 10 * 60_000 && ruimtes.isNotEmpty()) return ruimtes
        ruimtes = try {
            val sjabloon = "{% for s in states %}{% set a = area_name(s.entity_id) %}" +
                "{% if a %}{{ s.entity_id }}\t{{ a }}\n{% endif %}{% endfor %}"
            post("/api/template", JSONObject().put("template", sjabloon).toString())
                .lines().mapNotNull { regel ->
                    val delen = regel.split('\t')
                    if (delen.size == 2) delen[0] to delen[1] else null
                }.toMap()
        } catch (e: Exception) {
            emptyMap()
        }
        ruimtesOpgehaald = System.currentTimeMillis()
        return ruimtes
    }

    /** Zoekt apparaten/entiteiten op naam, ruimte of domein en geeft een compact lijstje terug. */
    fun zoek(zoekterm: String?, domein: String?): String {
        val alles = JSONArray(get("/api/states"))
        val ruimte = ruimtes()
        val woorden = zoekterm?.lowercase()?.split(Regex("\\s+"))?.filter { it.length > 1 }.orEmpty()
        val regels = mutableListOf<String>()
        for (i in 0 until alles.length()) {
            val s = alles.getJSONObject(i)
            val id = s.getString("entity_id")
            val dom = id.substringBefore('.')
            if (dom in OVERSLAAN) continue
            if (!domein.isNullOrBlank() && dom != domein.trim()) continue
            val attr = s.optJSONObject("attributes") ?: JSONObject()
            val naam = attr.optString("friendly_name", id)
            val waar = ruimte[id].orEmpty()
            val hooi = "$id $naam $waar".lowercase()
            if (woorden.isNotEmpty() && woorden.none { hooi.contains(it) }) continue
            val extra = buildList {
                attr.optString("unit_of_measurement").takeIf { it.isNotEmpty() }?.let { add(it) }
                if (attr.has("brightness")) add("helderheid ${attr.optInt("brightness") * 100 / 255}%")
                if (attr.has("volume_level")) add("volume ${(attr.optDouble("volume_level") * 100).toInt()}%")
                attr.optString("media_title").takeIf { it.isNotEmpty() }?.let { add("speelt: $it") }
                if (attr.has("current_temperature")) add("nu ${attr.opt("current_temperature")}°")
            }
            regels += listOf(id, naam, waar, s.optString("state"), extra.joinToString(", "))
                .filter { it.isNotEmpty() }.joinToString(" | ")
        }
        if (regels.isEmpty()) return "Niets gevonden. Probeer een ander woord of laat de zoekterm weg."
        val max = 80
        return regels.take(max).joinToString("\n") +
            if (regels.size > max) "\n(… nog ${regels.size - max} meer, zoek specifieker)" else ""
    }

    fun status(entityId: String): String {
        val s = JSONObject(get("/api/states/$entityId"))
        return "${s.getString("entity_id")}: ${s.optString("state")}\n" +
            s.optJSONObject("attributes")?.toString()?.take(1500).orEmpty()
    }

    /** Voert een Home Assistant-actie uit, bv. light.turn_on of media_player.volume_set. */
    fun bedien(domein: String, actie: String, entityId: String?, gegevens: JSONObject?, antwoordNodig: Boolean = false): String {
        val body = gegevens ?: JSONObject()
        if (!entityId.isNullOrBlank()) {
            val ids = entityId.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            body.put("entity_id", if (ids.size == 1) ids[0] else JSONArray(ids))
        }
        // Acties zoals todo.get_items, calendar.get_events en weather.get_forecasts geven gegevens terug.
        val pad = "/api/services/$domein/$actie" + if (antwoordNodig) "?return_response" else ""
        val antwoord = post(pad, body.toString())
        if (antwoordNodig) {
            val gegevensTerug = runCatching { JSONObject(antwoord).opt("service_response")?.toString() }.getOrNull() ?: antwoord
            return gegevensTerug.take(6000)
        }
        return "Gelukt: $domein.$actie uitgevoerd" + (entityId?.let { " op $it" } ?: "")
    }

    /** Een bericht op de berichtenlijst (een to-do-lijst in Home Assistant). */
    data class Bericht(val uid: String, val tekst: String)

    /** Openstaande berichten op de lijst, oudste eerst. Gooit HaFout als de lijst niet bestaat. */
    fun berichten(lijst: String): List<Bericht> {
        val body = JSONObject().put("entity_id", lijst).put("status", "needs_action").toString()
        val antwoord = JSONObject(post("/api/services/todo/get_items?return_response", body))
        val items = antwoord.optJSONObject("service_response")?.optJSONObject(lijst)?.optJSONArray("items") ?: return emptyList()
        return (0 until items.length()).map { items.getJSONObject(it) }
            .map { Bericht(it.optString("uid", it.optString("summary")), listOf(it.optString("summary"), it.optString("description")).filter { t -> t.isNotBlank() && t != "null" }.joinToString(". ")) }
            .filter { it.tekst.isNotBlank() }
    }

    fun verwijderBericht(lijst: String, uid: String) {
        post("/api/services/todo/remove_item", JSONObject().put("entity_id", lijst).put("item", uid).toString())
    }

    /** Snelle controle vanuit het instellingenscherm. */
    fun test(): String = JSONObject(get("/api/")).optString("message", "OK")

    class HaFout(bericht: String) : Exception(bericht)

    companion object {
        private val OVERSLAAN = setOf("update", "zone", "persistent_notification", "device_tracker", "event", "conversation", "tts", "stt", "wake_word")
    }
}
