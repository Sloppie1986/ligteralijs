package nl.sloppie.assistent

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class BerichtenTest {
    private val ha = MockWebServer()
    private val verzoeken = CopyOnWriteArrayList<Pair<String, JSONObject>>()

    @Before fun start() {
        ha.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = JSONObject(request.body.readUtf8())
                verzoeken += request.path!! to body
                return when (request.path) {
                    "/api/services/todo/get_items?return_response" ->
                        if (body.getString("entity_id") == "todo.sloppie") MockResponse().setBody(
                            """{"changed_states":[],"service_response":{"todo.sloppie":{"items":[
                               {"uid":"u1","summary":"Het eten is klaar","status":"needs_action"},
                               {"uid":"u2","summary":"Bel oma","description":"ze is jarig","status":"needs_action"}]}}}"""
                        ) else MockResponse().setResponseCode(400).setBody("""{"message":"Referenced entities todo.x are missing"}""")
                    "/api/services/todo/remove_item" -> MockResponse().setBody("[]")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        ha.start()
    }

    @After fun stop() = ha.shutdown()

    @Test fun haaltBerichtenOpEnStreeptWeg() {
        val client = HomeAssistant(ha.url("").toString().trimEnd('/'), "t")
        val b = client.berichten("todo.sloppie")
        assertEquals(listOf("Het eten is klaar", "Bel oma. ze is jarig"), b.map { it.tekst })
        assertEquals("needs_action", verzoeken[0].second.getString("status"))
        client.verwijderBericht("todo.sloppie", "u1")
        assertEquals("/api/services/todo/remove_item", verzoeken.last().first)
        assertEquals("u1", verzoeken.last().second.getString("item"))
    }

    @Test fun ontbrekendeLijstGeeftFout() {
        val client = HomeAssistant(ha.url("").toString().trimEnd('/'), "t")
        val fout = runCatching { client.berichten("todo.x") }.exceptionOrNull()
        assertTrue(fout is HomeAssistant.HaFout)
    }
}
