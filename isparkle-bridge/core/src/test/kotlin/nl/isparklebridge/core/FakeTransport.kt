package nl.isparklebridge.core

import kotlinx.coroutines.delay
import nl.isparklebridge.core.transport.BleException
import nl.isparklebridge.core.transport.BleTransport

/**
 * Nep-transport voor tests. Antwoordt standaard op elk frame met "NNAK\0\r\n".
 * Met [replyFor] kun je per frame een ander antwoord (of geen antwoord) kiezen.
 */
class FakeTransport : BleTransport {
    var readiness = BleTransport.Readiness.READY
    /** Uitkomsten voor opeenvolgende connect()-pogingen; leeg = altijd gelukt. */
    val connectOutcomes = ArrayDeque<BleException?>()
    var connectDelayMs = 0L

    /** Antwoord op een frame; null = geen antwoord (time-out). */
    var replyFor: (frame: String, index: Int) -> String? = { frame, _ -> frame.take(2) + "AK\u0000\r\n" }

    val writes = mutableListOf<String>()
    var connects = 0
    var disconnects = 0
    var connected = false
        private set
    private var listener: BleTransport.Listener? = null

    override fun readiness() = readiness
    override fun setListener(listener: BleTransport.Listener?) { this.listener = listener }

    override suspend fun connect(): String {
        connects++
        if (connectDelayMs > 0) delay(connectDelayMs)
        connectOutcomes.removeFirstOrNull()?.let { throw it }
        connected = true
        return "AA:BB:CC:DD:EE:FF"
    }

    override suspend fun write(data: ByteArray) {
        if (!connected) throw BleException(BleException.Kind.NOT_CONNECTED, "niet verbonden")
        val frame = String(data, Charsets.US_ASCII)
        writes += frame
        replyFor(frame, writes.size - 1)?.let { listener?.onNotification(it.toByteArray(Charsets.ISO_8859_1)) }
    }

    override suspend fun disconnect() {
        if (connected) disconnects++
        connected = false
    }

    /** Simuleert dat de lampjes zelf de verbinding verbreken. */
    fun dropLink(reason: String = "verbroken door lampjes") {
        connected = false
        listener?.onDisconnected(reason)
    }
}
