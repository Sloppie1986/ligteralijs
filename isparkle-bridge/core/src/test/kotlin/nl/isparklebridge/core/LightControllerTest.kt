package nl.isparklebridge.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import nl.isparklebridge.core.control.ControllerConfig
import nl.isparklebridge.core.control.DesiredState
import nl.isparklebridge.core.control.DesiredStore
import nl.isparklebridge.core.control.HeartbeatMode
import nl.isparklebridge.core.control.LightController
import nl.isparklebridge.core.control.LinkStatus
import nl.isparklebridge.core.protocol.LightSetting
import nl.isparklebridge.core.transport.BleException
import nl.isparklebridge.core.transport.BleTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

@OptIn(ExperimentalCoroutinesApi::class)
class LightControllerTest {
    private val fixedNow = LocalDateTime.of(2026, 12, 24, 18, 30, 0)
    private val clock = "TM120261224183000"
    private val onWarm100 = listOf("PW1", "PT1111000010000", "PT0000000000000")

    private class MemoryStore(var state: DesiredState? = null) : DesiredStore {
        override fun load() = state
        override fun save(state: DesiredState) { this.state = state }
    }

    private fun TestScope.controller(
        t: FakeTransport,
        store: DesiredStore = MemoryStore(),
        cfg: ControllerConfig = ControllerConfig(heartbeatMinutes = 0),
    ): LightController {
        val c = LightController(t, store, { cfg }, now = { fixedNow }, wallMillis = { testScheduler.currentTime })
        c.start(backgroundScope)
        return c
    }

    private fun seq(start: Int, commands: List<String>) =
        commands.mapIndexed { i, c -> ((start + i) % 100).toString().padStart(2, '0') + c }

    @Test fun onConnectSyncsClockThenSendsDesiredState() = runTest {
        val t = FakeTransport()
        val c = controller(t, MemoryStore(DesiredState(true, LightSetting())))
        runCurrent()
        assertEquals(seq(0, listOf(clock) + onWarm100), t.writes)
        assertEquals(LinkStatus.VERBONDEN, c.status.value.link)
        assertEquals(DesiredState(true, LightSetting()), c.confirmed.value)
    }

    @Test fun sequenceContinuesAcrossCommandsOnSameConnection() = runTest {
        val t = FakeTransport()
        val c = controller(t)
        runCurrent()
        c.turnOn()
        runCurrent()
        c.turnOff()
        runCurrent()
        // klok(00), aan(01..03), uit(04): geen nieuwe verbinding, volgnummer loopt door
        assertEquals(seq(0, listOf(clock) + onWarm100 + "PW0"), t.writes)
        assertEquals(1, t.connects)
    }

    @Test fun confirmedOnlyAfterAck() = runTest {
        val t = FakeTransport().apply { replyFor = { f, _ -> if (f.endsWith("PT0000000000000")) null else f.take(2) + "AK" } }
        val c = controller(t)
        runCurrent()
        c.turnOn()
        advanceTimeBy(4_000)
        assertNull(c.confirmed.value?.takeIf { it.on })
    }

    @Test fun timeoutCausesReconnectAndFullResendFromSequenceZero() = runTest {
        var failNext = true
        val t = FakeTransport()
        t.replyFor = { f, _ ->
            if (failNext && f.endsWith("PT1111000010000")) { failNext = false; null } else f.take(2) + "AK"
        }
        val c = controller(t, MemoryStore(DesiredState(true, LightSetting())))
        runCurrent()
        assertEquals(seq(0, listOf(clock, "PW1", "PT1111000010000")), t.writes)
        advanceTimeBy(5_001) // time-out op de bevestiging
        runCurrent()
        assertEquals(LinkStatus.FOUT, c.status.value.link)
        assertEquals(1, t.disconnects)
        advanceTimeBy(1_001) // eerste backoff 1 s
        runCurrent()
        assertEquals(2, t.connects)
        assertEquals(seq(0, listOf(clock) + onWarm100), t.writes.drop(3))
        assertEquals(LinkStatus.VERBONDEN, c.status.value.link)
        assertEquals(DesiredState(true, LightSetting()), c.confirmed.value)
    }

    @Test fun linkDroppedByLightsReconnectsAndRestoresState() = runTest {
        val t = FakeTransport()
        val c = controller(t, MemoryStore(DesiredState(true, LightSetting(50))))
        runCurrent()
        t.writes.clear()
        t.dropLink()
        runCurrent()
        assertEquals(LinkStatus.VERBROKEN, c.status.value.link)
        advanceTimeBy(1_001)
        runCurrent()
        assertEquals(seq(0, listOf(clock, "PW1", "PT1110500005000", "PT0000000000000")), t.writes)
    }

    @Test fun backoffSequenceIs1_2_5_10_30_30() = runTest {
        val t = FakeTransport()
        repeat(7) { t.connectOutcomes.add(BleException(BleException.Kind.CONNECT_FAILED, "bezet")) }
        val c = controller(t)
        runCurrent()
        assertEquals(1, t.connects)
        assertEquals(LinkStatus.BEZET, c.status.value.link)
        val expected = listOf(1_000L, 2_000L, 5_000L, 10_000L, 30_000L, 30_000L)
        var at = 0L
        for ((i, wait) in expected.withIndex()) {
            at += wait
            advanceTimeBy(at - 1 - testScheduler.currentTime)
            runCurrent()
            assertEquals("poging ${i + 2} nog niet", i + 1, t.connects)
            advanceTimeBy(2)
            runCurrent()
            assertEquals("poging ${i + 2}", i + 2, t.connects)
        }
    }

    @Test fun notFoundStatusMentionsBusy() = runTest {
        val t = FakeTransport().apply { connectOutcomes.add(BleException(BleException.Kind.NOT_FOUND, "niet gevonden")) }
        val c = controller(t)
        runCurrent()
        assertEquals(LinkStatus.NIET_GEVONDEN, c.status.value.link)
        assertTrue(c.status.value.link.label.contains("bezet"))
    }

    @Test fun newCommandShortensBackoff() = runTest {
        val t = FakeTransport()
        repeat(5) { t.connectOutcomes.add(BleException(BleException.Kind.CONNECT_FAILED, "bezet")) }
        val c = controller(t)
        // Vijf mislukte pogingen (0, 1, 3, 8, 18 s): nu in de backoff van 30 s.
        advanceTimeBy(18_010)
        runCurrent()
        assertEquals(5, t.connects)
        // Een nieuw commando breekt de backoff af na 3 s in plaats van 30 s.
        c.turnOn()
        advanceTimeBy(3_001)
        runCurrent()
        assertEquals(6, t.connects)
        assertEquals(true, c.confirmed.value?.on)
    }

    @Test fun configurableOffCommands() = runTest {
        val t = FakeTransport()
        val c = controller(t, cfg = ControllerConfig(offCommands = listOf("PW1", "PT1110000000000", "PT0000000000000"), heartbeatMinutes = 0))
        runCurrent()
        t.writes.clear()
        c.turnOff()
        runCurrent()
        assertEquals(seq(1, listOf("PW1", "PT1110000000000", "PT0000000000000")), t.writes)
    }

    @Test fun heartbeatSendsClockEveryInterval() = runTest {
        val t = FakeTransport()
        controller(t, cfg = ControllerConfig(heartbeatMinutes = 5, heartbeatMode = HeartbeatMode.KLOK))
        runCurrent()
        assertEquals(seq(0, listOf(clock)), t.writes)
        advanceTimeBy(5 * 60_000L + 1)
        runCurrent()
        assertEquals(seq(0, listOf(clock, clock)), t.writes)
        advanceTimeBy(5 * 60_000L)
        runCurrent()
        assertEquals(3, t.writes.size)
        assertEquals(1, t.connects)
    }

    @Test fun repeatedRejectionStopsAutomaticResend() = runTest {
        val t = FakeTransport().apply { replyFor = { f, _ -> if (f.endsWith("PW0")) f.take(2) + "NK" else f.take(2) + "AK" } }
        val c = controller(t, MemoryStore(DesiredState(false, LightSetting())))
        runCurrent()
        advanceTimeBy(1_001); runCurrent()
        advanceTimeBy(2_001); runCurrent()
        val pw0Count = t.writes.count { it.endsWith("PW0") }
        assertEquals(3, pw0Count)
        advanceTimeBy(5_001); runCurrent()
        // Na 3 afwijzingen: verbonden, maar PW0 niet nogmaals.
        assertEquals(3, t.writes.count { it.endsWith("PW0") })
        assertEquals(LinkStatus.VERBONDEN, c.status.value.link)
        // Een nieuw expliciet commando probeert het wel weer.
        c.turnOff()
        runCurrent()
        assertEquals(4, t.writes.count { it.endsWith("PW0") })
    }

    @Test fun rawCommandsGetSequenceAndDoNotChangeDesired() = runTest {
        val t = FakeTransport()
        val c = controller(t, MemoryStore(DesiredState(true, LightSetting())))
        runCurrent()
        val r = async { c.sendRaw(listOf("PW0")) }
        runCurrent()
        assertTrue(r.await().startsWith("OK"))
        assertEquals("04PW0", t.writes.last())
        assertEquals(true, c.desired.value?.on)
    }

    @Test fun rawCommandWhileDisconnectedFailsFast() = runTest {
        val t = FakeTransport().apply { readiness = BleTransport.Readiness.BLUETOOTH_OFF }
        val c = controller(t)
        runCurrent()
        assertEquals(LinkStatus.BLUETOOTH_UIT, c.status.value.link)
        val r = async { c.sendRaw(listOf("PW0")) }
        runCurrent()
        assertTrue(r.await().startsWith("Mislukt"))
    }

    @Test fun bluetoothComingBackConnects() = runTest {
        val t = FakeTransport().apply { readiness = BleTransport.Readiness.BLUETOOTH_OFF }
        val c = controller(t)
        runCurrent()
        assertEquals(0, t.connects)
        t.readiness = BleTransport.Readiness.READY
        c.reconnect()
        runCurrent()
        assertEquals(1, t.connects)
        assertEquals(LinkStatus.VERBONDEN, c.status.value.link)
    }
}
