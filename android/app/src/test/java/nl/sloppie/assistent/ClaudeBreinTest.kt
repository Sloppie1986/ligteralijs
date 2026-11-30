package nl.sloppie.assistent

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Speelt Home Assistant én de Claude-API na, en controleert de hele keten:
 * opdracht -> Claude zoekt apparaat -> Claude schakelt -> gesproken antwoord.
 */
class ClaudeBreinTest {
    private val ha = MockWebServer()
    private val claude = MockWebServer()
    private val haVerzoeken = CopyOnWriteArrayList<Pair<String, String>>()
    private val claudeVerzoeken = CopyOnWriteArrayList<JSONObject>()
    private val antwoorden = ArrayDeque<String>()

    @Before fun start() {
        ha.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                haVerzoeken += request.path!! to body
                assertEquals("Bearer ha-token", request.getHeader("Authorization"))
                return when {
                    request.path == "/api/states" -> MockResponse().setBody(
                        JSONArray()
                            .put(JSONObject("""{"entity_id":"light.keuken","state":"off","attributes":{"friendly_name":"Keukenlamp"}}"""))
                            .put(JSONObject("""{"entity_id":"light.woonkamer","state":"on","attributes":{"friendly_name":"Staande lamp","brightness":128}}"""))
                            .put(JSONObject("""{"entity_id":"media_player.keuken","state":"playing","attributes":{"friendly_name":"Keuken","volume_level":0.1,"media_title":"Wackelkontakt"}}"""))
                            .toString()
                    )
                    request.path == "/api/template" -> MockResponse().setBody("light.keuken\tKeuken\nlight.woonkamer\tWoonkamer\n")
                    request.path == "/api/services/todo/get_items?return_response" -> MockResponse().setBody(
                        """{"changed_states":[],"service_response":{"todo.boodschappen":{"items":[{"summary":"melk","status":"needs_action"}]}}}"""
                    )
                    request.path!!.startsWith("/api/services/") -> MockResponse().setBody("[]")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        claude.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                claudeVerzoeken += JSONObject(request.body.readUtf8())
                return MockResponse().setHeader("content-type", "application/json").setBody(antwoorden.removeFirst())
            }
        }
        ha.start(); claude.start()
    }

    @After fun stop() { ha.shutdown(); claude.shutdown() }

    private fun bericht(stop: String, vararg blokken: String) = """
        {"id":"msg_${System.nanoTime()}","type":"message","role":"assistant","model":"claude-opus-5-5",
         "content":[${blokken.joinToString(",")}],"stop_reason":"$stop","stop_sequence":null,
         "usage":{"input_tokens":10,"output_tokens":5}}
    """.trimIndent()

    @Test fun zoektSchakeltEnAntwoordt() {
        antwoorden += bericht("tool_use",
            """{"type":"thinking","thinking":"","signature":"sig1"}""",
            """{"type":"tool_use","id":"tu_1","name":"zoek_apparaten","input":{"zoekterm":"keuken","domein":"light"}}""")
        antwoorden += bericht("tool_use",
            """{"type":"tool_use","id":"tu_2","name":"bedien","input":{"domein":"light","actie":"turn_on","entity_id":"light.keuken","gegevens":{"brightness_pct":40}}}""")
        antwoorden += bericht("end_turn", """{"type":"text","text":"De keukenlamp staat aan op veertig procent."}""")

        val brein = ClaudeBrein("sk-test", HomeAssistant(ha.url("").toString().trimEnd('/'), "ha-token"), claude.url("").toString().trimEnd('/'))
        val antwoord = brein.vraag("doe de keukenlamp aan op veertig procent")

        assertEquals("De keukenlamp staat aan op veertig procent.", antwoord)

        // Home Assistant kreeg de juiste actie
        val dienst = haVerzoeken.single { it.first.startsWith("/api/services/") }
        assertEquals("/api/services/light/turn_on", dienst.first)
        val data = JSONObject(dienst.second)
        assertEquals("light.keuken", data.getString("entity_id"))
        assertEquals(40, data.getInt("brightness_pct"))

        // Verzoeken aan Claude: juiste model, effort, fallbacks, gereedschappen, en zoekresultaat teruggestuurd
        assertEquals(3, claudeVerzoeken.size)
        val eerste = claudeVerzoeken[0]
        assertEquals("claude-opus-5-5", eerste.getString("model"))
        assertEquals("low", eerste.getJSONObject("output_config").getString("effort"))
        assertEquals("default", eerste.getString("fallbacks"))
        val tools = (0 until eerste.getJSONArray("tools").length()).map { eerste.getJSONArray("tools").getJSONObject(it).getString("name") }
        assertEquals(listOf("zoek_apparaten", "lees_status", "bedien", "zet_timer", "zet_wekker", "lijst_klokken", "stop_klokken", "stem", "web_search"), tools)

        val tweede = claudeVerzoeken[1].getJSONArray("messages")
        assertEquals(3, tweede.length())  // user, assistant (met denkblok), user (tool_result)
        val assistent = tweede.getJSONObject(1).getJSONArray("content")
        assertEquals("thinking", assistent.getJSONObject(0).getString("type"))
        assertEquals("sig1", assistent.getJSONObject(0).getString("signature"))
        val resultaat = tweede.getJSONObject(2).getJSONArray("content").getJSONObject(0)
        assertEquals("tool_result", resultaat.getString("type"))
        assertEquals("tu_1", resultaat.getString("tool_use_id"))
        val inhoud = resultaat.get("content").toString()
        assertTrue(inhoud, inhoud.contains("light.keuken | Keukenlamp | Keuken | off"))
        assertTrue(inhoud, !inhoud.contains("media_player"))

        // Vervolgvraag binnen 5 minuten onthoudt het gesprek
        antwoorden += bericht("end_turn", """{"type":"text","text":"Oké, hij staat uit."}""")
        assertEquals("Oké, hij staat uit.", brein.vraag("en nu weer uit"))
        assertEquals(7, claudeVerzoeken.last().getJSONArray("messages").length())
    }

    @Test fun haFoutGaatTerugNaarClaude() {
        antwoorden += bericht("tool_use",
            """{"type":"tool_use","id":"tu_9","name":"lees_status","input":{"entity_id":"sensor.bestaat_niet"}}""")
        antwoorden += bericht("end_turn", """{"type":"text","text":"Die sensor kan ik niet vinden."}""")
        val brein = ClaudeBrein("sk-test", HomeAssistant(ha.url("").toString().trimEnd('/'), "ha-token"), claude.url("").toString().trimEnd('/'))
        assertEquals("Die sensor kan ik niet vinden.", brein.vraag("hoe warm is het op zolder"))
        val res = claudeVerzoeken[1].getJSONArray("messages").getJSONObject(2).getJSONArray("content").getJSONObject(0)
        assertTrue(res.optBoolean("is_error"))
    }

    @Test fun timersWekkersEnLijstjes() {
        val gezet = mutableListOf<String>()
        val apparaat = object : ClaudeBrein.Apparaat {
            override fun timer(seconden: Long, naam: String) = "ok".also { gezet += "timer $seconden $naam" }
            override fun wekker(wanneer: java.time.LocalDateTime, naam: String, herinnering: Boolean) =
                "ok".also { gezet += "wekker $wanneer $naam $herinnering" }
            override fun overzicht() = "geen"
            override fun schrap(naam: String?, soort: String?) = "ok".also { gezet += "schrap $naam $soort" }
            override fun stem(volume: Int?, snelheid: Float?) = "ok".also { gezet += "stem $volume $snelheid" }
        }
        antwoorden += bericht("tool_use",
            """{"type":"tool_use","id":"a","name":"zet_timer","input":{"seconden":600,"naam":"pizza"}}""",
            """{"type":"tool_use","id":"b","name":"zet_wekker","input":{"wanneer":"2030-01-02T07:00","naam":"vuilnis buiten","herinnering":true}}""",
            """{"type":"tool_use","id":"c","name":"stem","input":{"volume":60}}""",
            """{"type":"tool_use","id":"d","name":"bedien","input":{"domein":"todo","actie":"get_items","entity_id":"todo.boodschappen","antwoord_nodig":true}}""")
        antwoorden += bericht("end_turn", """{"type":"text","text":"Geregeld."}""")
        val brein = ClaudeBrein("sk-test", HomeAssistant(ha.url("").toString().trimEnd('/'), "ha-token"),
            claude.url("").toString().trimEnd('/'), apparaat, "Noem me Sam.")
        assertEquals("Geregeld.", brein.vraag("pizzatimer tien minuten"))
        assertEquals(listOf("timer 600 pizza", "wekker 2030-01-02T07:00 vuilnis buiten true", "stem 60 null"), gezet)
        // Eigen afspraken komen in de systeemprompt
        assertTrue(claudeVerzoeken[0].get("system").toString().contains("Noem me Sam."))
        // Alle vier resultaten in één bericht terug, boodschappenlijst inbegrepen
        val res = claudeVerzoeken[1].getJSONArray("messages").getJSONObject(2).getJSONArray("content")
        assertEquals(4, res.length())
        assertTrue(res.getJSONObject(3).get("content").toString().contains("melk"))
    }

    @Test fun foutieveSleutelGeeftNetteZin() {
        claude.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(401)
                .setHeader("content-type", "application/json")
                .setBody("""{"type":"error","error":{"type":"authentication_error","message":"invalid x-api-key"}}""")
        }
        val brein = ClaudeBrein("fout", HomeAssistant(ha.url("").toString().trimEnd('/'), "ha-token"), claude.url("").toString().trimEnd('/'))
        assertTrue(brein.vraag("licht aan").contains("sleutel"))
    }
}
