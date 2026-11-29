package nl.isparklebridge.core.ha

import nl.isparklebridge.core.control.ControllerStatus
import nl.isparklebridge.core.control.DesiredState
import nl.isparklebridge.core.control.Exchange
import nl.isparklebridge.core.control.LinkStatus
import nl.isparklebridge.core.protocol.Effect
import nl.isparklebridge.core.protocol.LightColor
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/** Alle MQTT-topics. [prefix] is instelbaar (standaard "isparkle"). */
data class HaTopics(val prefix: String, val discoveryPrefix: String, val nodeId: String) {
    val availability = "$prefix/bridge/availability"
    val lightState = "$prefix/kerstboom/state"
    val lightSet = "$prefix/kerstboom/set"
    val colorState = "$prefix/kerstboom/kleur/state"
    val colorSet = "$prefix/kerstboom/kleur/set"
    val bluetoothState = "$prefix/bluetooth/state"
    val bluetoothAttributes = "$prefix/bluetooth/attributes"
    val clockSet = "$prefix/klok/set"
    val reconnectSet = "$prefix/verbinden/set"
    /** Home Assistant meldt hier "online" na een herstart. */
    val haStatus = "$discoveryPrefix/status"

    val commandTopics get() = listOf(lightSet, colorSet, clockSet, reconnectSet, haStatus)
}

/** Wat een binnenkomend MQTT-bericht betekent. */
sealed interface HaAction {
    data class SetState(val state: DesiredState) : HaAction
    data object SyncClock : HaAction
    data object Reconnect : HaAction
    /** HA is (opnieuw) gestart: discovery en toestand opnieuw publiceren. */
    data object HomeAssistantOnline : HaAction
    data class Ignored(val reason: String) : HaAction
}

object HaMapping {
    const val ONLINE = "online"
    const val OFFLINE = "offline"

    val effectList: List<String> = Effect.entries.map { it.label }
    val colorOptions: List<String> = LightColor.entries.map { it.label }

    /** HA-helderheid 0..255 → 10..100 in stappen van 10. */
    fun brightnessFromHa(value: Int): Int {
        val level = (value.coerceIn(0, 255) * 10 / 255.0).roundToInt().coerceIn(1, 10)
        return level * 10
    }

    /** 10..100 → HA 0..255. */
    fun brightnessToHa(percent: Int): Int = (percent * 255 / 100.0).roundToInt().coerceIn(0, 255)

    /** Vertaalt een bericht naar een actie. [current] is de huidige gewenste toestand. */
    fun interpret(topics: HaTopics, topic: String, payload: String, current: DesiredState): HaAction = try {
        when (topic) {
            topics.lightSet -> HaAction.SetState(applyLightCommand(payload, current))
            topics.colorSet -> {
                val color = LightColor.parse(payload) ?: throw IllegalArgumentException("Onbekende kleur '$payload'")
                HaAction.SetState(current.copy(setting = current.setting.copy(color = color)))
            }
            topics.clockSet -> HaAction.SyncClock
            topics.reconnectSet -> HaAction.Reconnect
            topics.haStatus -> if (payload.trim().equals(ONLINE, ignoreCase = true)) {
                HaAction.HomeAssistantOnline
            } else {
                HaAction.Ignored("HA-status '$payload'")
            }
            else -> HaAction.Ignored("Onbekend topic $topic")
        }
    } catch (e: Exception) {
        HaAction.Ignored("Ongeldig bericht op $topic: ${e.message}")
    }

    /** JSON-schema-commando van HA, bijv. {"state":"ON","brightness":128,"effect":"Knipperen"}. */
    fun applyLightCommand(payload: String, current: DesiredState): DesiredState {
        val o = JSONObject(payload)
        var setting = current.setting
        if (o.has("brightness")) {
            setting = setting.copy(brightness = brightnessFromHa(o.getInt("brightness")))
        }
        if (o.has("effect")) {
            val e = Effect.parse(o.getString("effect")) ?: throw IllegalArgumentException("Onbekend effect '${o.getString("effect")}'")
            setting = setting.copy(effect = e)
        }
        if (o.has("kleur")) {
            val c = LightColor.parse(o.getString("kleur")) ?: throw IllegalArgumentException("Onbekende kleur")
            setting = setting.copy(color = c)
        }
        val state = o.optString("state", "").uppercase()
        val on = when (state) {
            "ON" -> true
            "OFF" -> false
            "" -> true // alleen helderheid/effect gestuurd: betekent aan
            else -> throw IllegalArgumentException("Onbekende state '$state'")
        }
        return if (on) DesiredState(true, setting) else current.copy(on = false, setting = setting)
    }

    fun lightStateJson(state: DesiredState): String {
        val o = JSONObject()
        o.put("state", if (state.on) "ON" else "OFF")
        if (state.on) {
            o.put("brightness", brightnessToHa(state.setting.brightness))
            o.put("effect", state.setting.effect.label)
            o.put("color_mode", "brightness")
        }
        return o.toString()
    }

    fun bluetoothAttributesJson(
        status: ControllerStatus,
        exchange: Exchange?,
        desired: DesiredState?,
        confirmed: DesiredState?,
    ): String {
        val o = JSONObject()
        o.put("status", status.link.label)
        o.put("detail", status.detail)
        o.put("apparaat", status.device ?: "")
        o.put("laatste_commando", exchange?.frame ?: "")
        o.put("laatste_antwoord", exchange?.result ?: "")
        o.put("gewenst", desired?.describe() ?: "onbekend")
        o.put("bevestigd", confirmed?.describe() ?: "onbekend")
        o.put("kleur", (confirmed ?: desired)?.setting?.color?.label ?: "")
        return o.toString()
    }

    /** Alle discovery-berichten: (topic, payload). Retained publiceren. */
    fun discovery(t: HaTopics, appVersion: String): List<Pair<String, String>> {
        val node = t.nodeId
        fun device() = JSONObject()
            .put("identifiers", JSONArray().put(node))
            .put("name", "Kerstboom")
            .put("manufacturer", "Noshado (iSparkle) via iSparkle Bridge")
            .put("model", "NS-BT-LED")
            .put("sw_version", appVersion)
        fun base(uniqueSuffix: String) = JSONObject()
            .put("unique_id", "${node}_$uniqueSuffix")
            .put("availability_topic", t.availability)
            .put("payload_available", ONLINE)
            .put("payload_not_available", OFFLINE)
            .put("device", device())

        val light = base("licht")
            .put("name", JSONObject.NULL) // entiteit heet dan zoals het apparaat: light.kerstboom
            .put("schema", "json")
            .put("command_topic", t.lightSet)
            .put("state_topic", t.lightState)
            .put("supported_color_modes", JSONArray().put("brightness"))
            .put("brightness_scale", 255)
            .put("effect", true)
            .put("effect_list", JSONArray(effectList))
            .put("qos", 1)
            .put("icon", "mdi:pine-tree")

        val color = base("kleur")
            .put("name", "Kleur")
            .put("command_topic", t.colorSet)
            .put("state_topic", t.colorState)
            .put("options", JSONArray(colorOptions))
            .put("qos", 1)
            .put("icon", "mdi:palette")

        val bluetooth = base("bluetooth")
            .put("name", "Bluetooth")
            .put("state_topic", t.bluetoothState)
            .put("json_attributes_topic", t.bluetoothAttributes)
            .put("device_class", "enum")
            .put("options", JSONArray(LinkStatus.entries.map { it.code }))
            .put("entity_category", "diagnostic")
            .put("icon", "mdi:bluetooth")

        val clock = base("klok")
            .put("name", "Klok synchroniseren")
            .put("command_topic", t.clockSet)
            .put("payload_press", "PRESS")
            .put("entity_category", "config")
            .put("icon", "mdi:clock-check-outline")

        val reconnect = base("verbinden")
            .put("name", "Opnieuw verbinden")
            .put("command_topic", t.reconnectSet)
            .put("payload_press", "PRESS")
            .put("entity_category", "diagnostic")
            .put("icon", "mdi:bluetooth-connect")

        val d = t.discoveryPrefix
        return listOf(
            "$d/light/$node/kerstboom/config" to light.toString(),
            "$d/select/$node/kleur/config" to color.toString(),
            "$d/sensor/$node/bluetooth/config" to bluetooth.toString(),
            "$d/button/$node/klok/config" to clock.toString(),
            "$d/button/$node/verbinden/config" to reconnect.toString(),
        )
    }
}
