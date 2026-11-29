package nl.isparklebridge.core

import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import nl.isparklebridge.core.protocol.ProtocolException
import nl.isparklebridge.core.protocol.ProtocolSession
import nl.isparklebridge.core.protocol.Replies
import nl.isparklebridge.core.protocol.Reply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ProtocolSessionTest {
    private suspend fun connectedFake() = FakeTransport().also { it.connect() }

    @Test fun replyCleaningAndClassification() {
        assertEquals("05AK", Replies.clean("05AK\u0000\r\n ".toByteArray()))
        assertEquals("05AK", Replies.clean(" 0 5A K".toByteArray()))
        assertEquals(Reply.Ack(5), Replies.classify("05AK", 5))
        assertEquals(Reply.Rejected(5, "05ER"), Replies.classify("05ER", 5))
        assertEquals(Reply.Unrelated("04AK"), Replies.classify("04AK", 5))
        assertEquals(Reply.Unrelated("hallo"), Replies.classify("hallo", 5))
    }

    @Test fun sequenceStartsAtZeroAndContinuesOnSameConnection() = runTest {
        val t = connectedFake()
        val s = ProtocolSession(t).also { session -> t.setListener(listener(session)) }
        s.send("PW1")
        s.sendAll(listOf("PT1111000010000", "PT0000000000000"))
        s.send("PW0")
        assertEquals(listOf("00PW1", "01PT1111000010000", "02PT0000000000000", "03PW0"), t.writes)
    }

    @Test fun sequenceWrapsAfter99() = runTest {
        val t = connectedFake()
        val s = ProtocolSession(t).also { session -> t.setListener(listener(session)) }
        repeat(101) { s.send("PW1") }
        assertEquals(listOf("98PW1", "99PW1", "00PW1"), t.writes.takeLast(3))
    }

    @Test fun rejectionThrows() = runTest {
        val t = connectedFake().apply { replyFor = { f, _ -> f.take(2) + "ER" } }
        val s = ProtocolSession(t).also { session -> t.setListener(listener(session)) }
        val e = runCatching { s.send("XX1") }.exceptionOrNull() as ProtocolException
        assertEquals(ProtocolException.Kind.REJECTED, e.kind)
    }

    @Test fun replyWithOtherSequenceIsIgnoredThenTimesOut() = runTest {
        val t = connectedFake().apply { replyFor = { _, _ -> "77AK" } }
        val s = ProtocolSession(t, ackTimeoutMs = 5_000).also { session -> t.setListener(listener(session)) }
        val r = async { runCatching { s.send("PW1") }.exceptionOrNull() }
        advanceTimeBy(4_999)
        assertFalse(r.isCompleted)
        advanceTimeBy(2)
        assertEquals(ProtocolException.Kind.TIMEOUT, (r.await() as ProtocolException).kind)
    }

    @Test fun linkLossFailsPendingCommandImmediately() = runTest {
        val t = connectedFake().apply { replyFor = { _, _ -> null } }
        val s = ProtocolSession(t).also { session -> t.setListener(listener(session)) }
        val r = async { runCatching { s.send("PW1") }.exceptionOrNull() }
        advanceTimeBy(100)
        t.dropLink()
        advanceTimeBy(1)
        assertTrue(r.isCompleted)
        assertEquals(ProtocolException.Kind.LINK_LOST, (r.await() as ProtocolException).kind)
    }

    @Test fun commandsAreStrictlySerial() = runTest {
        // Geen antwoord tot we het zelf geven: het tweede commando mag pas na de AK van het eerste.
        val t = connectedFake().apply { replyFor = { _, _ -> null } }
        lateinit var s: ProtocolSession
        s = ProtocolSession(t).also { session -> t.setListener(listener(session)) }
        val a = async { s.send("PW1") }
        val b = async { s.send("PW0") }
        advanceTimeBy(1_000)
        assertEquals(listOf("00PW1"), t.writes)
        s.onNotification("00AK".toByteArray())
        advanceTimeBy(10)
        assertEquals(listOf("00PW1", "01PW0"), t.writes)
        s.onNotification("01AK".toByteArray())
        a.await(); b.await()
    }

    private fun listener(s: ProtocolSession) = object : nl.isparklebridge.core.transport.BleTransport.Listener {
        override fun onNotification(data: ByteArray) = s.onNotification(data)
        override fun onDisconnected(reason: String) = s.onLinkLost(reason)
    }
}
