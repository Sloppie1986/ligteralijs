package nl.isparklebridge.core

import nl.isparklebridge.core.control.DesiredState
import nl.isparklebridge.core.ha.HaAction
import nl.isparklebridge.core.ha.HaMapping
import nl.isparklebridge.core.ha.HaTopics
import nl.isparklebridge.core.protocol.Effect
import nl.isparklebridge.core.protocol.LightColor
import nl.isparklebridge.core.protocol.LightSetting
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HaMappingTest {
    private val topics = HaTopics("isparkle", "homeassistant", "isparkle_bridge_abc123")
    private val off50 = DesiredState(false, LightSetting(50, LightColor.WARM_WIT, Effect.VAST))

    @Test fun brightnessMappingRoundTrips() {
        for (p in 10..100 step 10) assertEquals(p, HaMapping.brightnessFromHa(HaMapping.brightnessToHa(p)))
        assertEquals(255, HaMapping.brightnessToHa(100))
        assertEquals(10, HaMapping.brightnessFromHa(0))
        assertEquals(10, HaMapping.brightnessFromHa(1))
        assertEquals(50, HaMapping.brightnessFromHa(128))
        assertEquals(100, HaMapping.brightnessFromHa(255))
    }

    @Test fun onKeepsPreviousSettings() {
        val r = HaMapping.interpret(topics, topics.lightSet, """{"state":"ON"}""", off50) as HaAction.SetState
        assertEquals(DesiredState(true, off50.setting), r.state)
    }

    @Test fun onWithBrightnessAndEffect() {
        val r = HaMapping.interpret(topics, topics.lightSet, """{"state":"ON","brightness":204,"effect":"Knipperen"}""", off50) as HaAction.SetState
        assertEquals(DesiredState(true, LightSetting(80, LightColor.WARM_WIT, Effect.KNIPPEREN)), r.state)
    }

    @Test fun offKeepsSetting() {
        val on = off50.copy(on = true)
        val r = HaMapping.interpret(topics, topics.lightSet, """{"state":"OFF"}""", on) as HaAction.SetState
        assertEquals(off50, r.state)
    }

    @Test fun colorSelectChangesOnlyColour() {
        val r = HaMapping.interpret(topics, topics.colorSet, "Meerkleurig", off50) as HaAction.SetState
        assertEquals(off50.copy(setting = off50.setting.copy(color = LightColor.MEERKLEURIG)), r.state)
    }

    @Test fun invalidPayloadIsIgnoredNotCrashing() {
        assertTrue(HaMapping.interpret(topics, topics.lightSet, "geen json", off50) is HaAction.Ignored)
        assertTrue(HaMapping.interpret(topics, topics.lightSet, """{"state":"ON","effect":"Disco"}""", off50) is HaAction.Ignored)
        assertTrue(HaMapping.interpret(topics, topics.colorSet, "Paars", off50) is HaAction.Ignored)
    }

    @Test fun buttonsAndHaRestart() {
        assertEquals(HaAction.SyncClock, HaMapping.interpret(topics, topics.clockSet, "PRESS", off50))
        assertEquals(HaAction.Reconnect, HaMapping.interpret(topics, topics.reconnectSet, "PRESS", off50))
        assertEquals(HaAction.HomeAssistantOnline, HaMapping.interpret(topics, "homeassistant/status", "online", off50))
    }

    @Test fun stateJson() {
        val on = JSONObject(HaMapping.lightStateJson(DesiredState(true, LightSetting(30, LightColor.WARM_WIT, Effect.STROBO))))
        assertEquals("ON", on.getString("state"))
        assertEquals(77, on.getInt("brightness"))
        assertEquals("Strobo", on.getString("effect"))
        assertEquals("brightness", on.getString("color_mode"))
        assertEquals("""{"state":"OFF"}""", HaMapping.lightStateJson(off50))
    }

    @Test fun discoveryContainsLightWithEffectsAndAvailability() {
        val all = HaMapping.discovery(topics, "1.0.0").toMap()
        val light = JSONObject(all.getValue("homeassistant/light/isparkle_bridge_abc123/kerstboom/config"))
        assertEquals("json", light.getString("schema"))
        assertEquals("isparkle/kerstboom/set", light.getString("command_topic"))
        assertEquals("isparkle/bridge/availability", light.getString("availability_topic"))
        assertTrue(light.isNull("name"))
        val effects = light.getJSONArray("effect_list").toList()
        assertTrue(effects.containsAll(listOf("Vast", "Knipperen", "Strobo")))
        assertEquals("Kerstboom", light.getJSONObject("device").getString("name"))
        assertEquals(5, all.size)
    }
}
