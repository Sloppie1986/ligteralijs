package nl.sloppie.assistent

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.AnthropicIoException
import com.anthropic.models.beta.messages.BetaCacheControlEphemeral
import com.anthropic.models.beta.messages.BetaContentBlockParam
import com.anthropic.models.beta.messages.BetaMessage
import com.anthropic.models.beta.messages.BetaMessageParam
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.BetaTool
import com.anthropic.models.beta.messages.BetaToolResultBlockParam
import com.anthropic.models.beta.messages.BetaWebSearchTool20260209
import com.anthropic.models.beta.messages.MessageCreateParams
import org.json.JSONObject
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Het "brein": stuurt wat je zei naar Claude, laat Claude zelf Home Assistant bedienen
 * via drie gereedschappen, en geeft één kort gesproken antwoord terug.
 */
class ClaudeBrein(sleutel: String, private val ha: HomeAssistant, basisUrl: String? = null) {

    private val client: AnthropicClient = AnthropicOkHttpClient.builder()
        .apiKey(sleutel)
        .apply { if (basisUrl != null) baseUrl(basisUrl) }
        .build()

    /** Kort gesprekgeheugen, zodat "en nu wat zachter" ook werkt. Vervalt na 5 minuten stilte. */
    private val gesprek = mutableListOf<BetaMessageParam>()
    private var laatsteKeer = 0L

    fun vergeet() {
        gesprek.clear()
    }

    /** Blokkeert (netwerk) - altijd vanaf een achtergronddraad aanroepen. */
    fun vraag(opdracht: String): String {
        val nu = System.currentTimeMillis()
        if (nu - laatsteKeer > 5 * 60_000 || gesprek.size > 40) gesprek.clear()
        laatsteKeer = nu

        val tijd = ZonedDateTime.now().format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy, HH:mm", Locale("nl", "NL")))
        gesprek += BetaMessageParam.ofUser("[$tijd] $opdracht")

        repeat(MAX_RONDES) {
            val antwoord = try {
                client.beta().messages().create(verzoek())
            } catch (e: UnauthorizedException) {
                gesprek.clear()
                return "Mijn Claude-sleutel klopt niet. Kijk even in de instellingen."
            } catch (e: RateLimitException) {
                gesprek.clear()
                return "Ik krijg het even te druk. Probeer het zo nog eens."
            } catch (e: AnthropicServiceException) {
                gesprek.clear()
                return "Er ging iets mis bij Claude, foutcode ${e.statusCode()}."
            } catch (e: AnthropicIoException) {
                gesprek.clear()
                return "Ik kan Claude niet bereiken. Is er internet?"
            }

            // Het hele antwoord (ook denkblokken) ongewijzigd terug in het gesprek zetten.
            gesprek += antwoord.toParam()

            when (antwoord.stopReason().orElse(null)) {
                BetaStopReason.TOOL_USE -> gesprek += BetaMessageParam.ofUserOfContentBlockParams(voerUit(antwoord))
                BetaStopReason.PAUSE_TURN -> Unit // server-zoektocht loopt nog: gewoon doorgaan
                BetaStopReason.REFUSAL -> {
                    gesprek.clear()
                    return "Daar kan ik je niet mee helpen."
                }
                else -> return tekstVan(antwoord).ifBlank { "Klaar." }
            }
        }
        gesprek.clear()
        return "Dat lukte niet in één keer. Probeer het iets anders te zeggen."
    }

    private fun verzoek(): MessageCreateParams = MessageCreateParams.builder()
        .model(MODEL)
        .maxTokens(16000L)
        .system(SYSTEEM)
        .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.LOW).build())
        // Weigert het hoofdmodel iets onterecht, dan pakt de server zelf een ander model.
        .addBeta("server-side-fallback-2026-07-01")
        .fallbacksDefault()
        .cacheControl(BetaCacheControlEphemeral.builder().build())
        .addTool(ZOEK)
        .addTool(STATUS)
        .addTool(BEDIEN)
        .addTool(BetaWebSearchTool20260209.builder().maxUses(3L).build())
        .messages(gesprek.toList())
        .build()

    private fun voerUit(antwoord: BetaMessage): List<BetaContentBlockParam> =
        antwoord.content().mapNotNull { it.toolUse().orElse(null) }.map { gebruik ->
            val (tekst, fout) = try {
                @Suppress("UNCHECKED_CAST")
                val invoer = JSONObject(gebruik.input(Map::class.java) as Map<String, Any?>)
                when (gebruik.name()) {
                    "zoek_apparaten" -> ha.zoek(invoer.optString("zoekterm").ifBlank { null }, invoer.optString("domein").ifBlank { null })
                    "lees_status" -> ha.status(invoer.getString("entity_id"))
                    "bedien" -> ha.bedien(
                        invoer.getString("domein"), invoer.getString("actie"),
                        invoer.optString("entity_id").ifBlank { null }, invoer.optJSONObject("gegevens"),
                    )
                    else -> throw IllegalArgumentException("Onbekend gereedschap ${gebruik.name()}")
                } to false
            } catch (e: Exception) {
                "Fout: ${e.message}" to true
            }
            BetaContentBlockParam.ofToolResult(
                BetaToolResultBlockParam.builder()
                    .toolUseId(gebruik.id())
                    .content(tekst)
                    .isError(fout)
                    .build()
            )
        }

    private fun tekstVan(antwoord: BetaMessage) =
        antwoord.content().mapNotNull { it.text().orElse(null)?.text() }.joinToString(" ").trim()

    companion object {
        private const val MODEL = "claude-opus-5-5"
        private const val MAX_RONDES = 8

        private val SYSTEEM = """
            Je bent Sloppie, de spraakassistent op een Pixel Tablet in huis. Mensen roepen je met
            "Hé Sloppie" en praten Nederlands. Je antwoord wordt hardop voorgelezen.

            Zo antwoord je:
            - Kort en natuurlijk gesproken Nederlands, meestal één zin. Geen opsommingstekens,
              geen markdown, geen emoji, geen entity_id's. Schrijf getallen zoals je ze zou zeggen.
            - Na een geslaagde actie een korte bevestiging ("De keukenlamp is aan.").
            - Stel alleen een wedervraag als het echt onduidelijk is; eindig dan met een vraagteken,
              dan luistert de tablet meteen naar het antwoord.
            - De spraakherkenning maakt fouten: lees wat er waarschijnlijk bedoeld is.

            Huis bedienen via Home Assistant:
            - Zoek eerst met zoek_apparaten welk apparaat bedoeld is (op naam, ruimte of domein),
              en voer daarna de actie uit met bedien. Gok nooit een entity_id.
            - Veelgebruikte acties: light.turn_on/turn_off (gegevens: brightness_pct, color_name),
              switch.turn_on/turn_off, media_player.media_pause/media_play/media_next_track/
              volume_set (volume_level 0-1)/volume_mute, climate.set_temperature (temperature),
              cover.open_cover/close_cover, vacuum.start/return_to_base, todo.add_item (item),
              scene.turn_on, script.turn_on, timer.start.
            - Vraag naar een stand (temperatuur, wat speelt er, staat iets aan) beantwoord je met
              zoek_apparaten of lees_status.
            - Algemene vragen (weer, nieuws, feiten) mag je zelf of met de webzoekfunctie beantwoorden.
        """.trimIndent()

        private fun schema(eigenschappen: Map<String, Map<String, Any>>, verplicht: List<String>) =
            BetaTool.InputSchema.builder()
                .properties(
                    BetaTool.InputSchema.Properties.builder().apply {
                        eigenschappen.forEach { (k, v) -> putAdditionalProperty(k, JsonValue.from(v)) }
                    }.build()
                )
                .required(verplicht)
                .build()

        private val ZOEK = BetaTool.builder()
            .name("zoek_apparaten")
            .description(
                "Zoekt apparaten en sensoren in Home Assistant. Geeft per regel: entity_id | naam | ruimte | " +
                    "toestand | details. Laat zoekterm leeg om alles van een domein te zien."
            )
            .inputSchema(
                schema(
                    mapOf(
                        "zoekterm" to mapOf("type" to "string", "description" to "Woorden uit naam of ruimte, bv. 'keuken lamp'"),
                        "domein" to mapOf("type" to "string", "description" to "Optioneel: light, switch, media_player, sensor, climate, cover, vacuum, todo, scene, script ..."),
                    ),
                    emptyList(),
                )
            )
            .build()

        private val STATUS = BetaTool.builder()
            .name("lees_status")
            .description("Geeft de volledige toestand en eigenschappen van één entiteit.")
            .inputSchema(schema(mapOf("entity_id" to mapOf("type" to "string")), listOf("entity_id")))
            .build()

        private val BEDIEN = BetaTool.builder()
            .name("bedien")
            .description(
                "Voert een Home Assistant-actie uit (POST /api/services/<domein>/<actie>). " +
                    "Meerdere entity_id's mogen met komma's."
            )
            .inputSchema(
                schema(
                    mapOf(
                        "domein" to mapOf("type" to "string", "description" to "bv. light"),
                        "actie" to mapOf("type" to "string", "description" to "bv. turn_on"),
                        "entity_id" to mapOf("type" to "string", "description" to "bv. light.keuken"),
                        "gegevens" to mapOf("type" to "object", "description" to "Extra velden, bv. {\"brightness_pct\": 40}"),
                    ),
                    listOf("domein", "actie"),
                )
            )
            .build()
    }
}
