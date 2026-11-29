package nl.isparklebridge.core.protocol

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import nl.isparklebridge.core.log.BridgeLog
import nl.isparklebridge.core.transport.BleException
import nl.isparklebridge.core.transport.BleTransport

class ProtocolException(val kind: Kind, message: String) : Exception(message) {
    enum class Kind { TIMEOUT, REJECTED, LINK_LOST, WRITE_FAILED, INVALID }
}

/**
 * Eén open Bluetooth-verbinding. Het volgnummer begint op 0 en loopt per
 * verzonden commando door (modulo 100) zolang deze sessie bestaat. Na een nieuwe
 * verbinding hoort er een nieuwe sessie bij, dus weer vanaf 0.
 *
 * Commando's gaan strikt één voor één: [send] keert pas terug na "NNAK".
 */
class ProtocolSession(
    private val transport: BleTransport,
    private val log: BridgeLog = BridgeLog.None,
    private val ackTimeoutMs: Long = 5_000,
) {
    private class Waiter(val sequence: Int, val reply: CompletableDeferred<Reply>)

    private val mutex = Mutex()
    private val lock = Any()
    private var waiter: Waiter? = null
    @Volatile private var lostReason: String? = null

    /** Volgnummer dat het volgende commando krijgt. */
    @Volatile var nextSequence: Int = 0
        private set

    /** Laatst ontvangen (opgeschoonde) antwoordtekst, voor de statusweergave. */
    @Volatile var lastReply: String? = null
        private set

    fun onNotification(data: ByteArray) {
        log.rx(data)
        val text = Replies.clean(data)
        lastReply = text
        val w = synchronized(lock) { waiter } ?: return
        when (val r = Replies.classify(text, w.sequence)) {
            is Reply.Ack, is Reply.Rejected -> w.reply.complete(r)
            is Reply.Unrelated -> log.warn("Antwoord '$text' hoort niet bij volgnummer ${Replies.prefix(w.sequence)}; genegeerd")
        }
    }

    fun onLinkLost(reason: String) {
        lostReason = reason
        val w = synchronized(lock) { waiter }
        w?.reply?.completeExceptionally(ProtocolException(ProtocolException.Kind.LINK_LOST, reason))
    }

    /** Verstuurt één commando (zonder volgnummer) en wacht op de bevestiging. */
    suspend fun send(command: String): Unit = mutex.withLock {
        lostReason?.let { throw ProtocolException(ProtocolException.Kind.LINK_LOST, it) }
        try {
            Commands.validate(command)
        } catch (e: InvalidCommandException) {
            throw ProtocolException(ProtocolException.Kind.INVALID, e.message ?: "Ongeldig commando")
        }
        val sequence = nextSequence
        nextSequence = (sequence + 1) % 100
        val frame = Replies.prefix(sequence) + command
        val bytes = frame.toByteArray(Charsets.US_ASCII)
        val w = Waiter(sequence, CompletableDeferred())
        synchronized(lock) { waiter = w }
        try {
            log.tx(bytes)
            try {
                transport.write(bytes)
            } catch (e: BleException) {
                throw ProtocolException(ProtocolException.Kind.WRITE_FAILED, "Schrijven van $frame mislukt: ${e.message}")
            }
            val reply = withTimeoutOrNull(ackTimeoutMs) { w.reply.await() }
                ?: throw ProtocolException(
                    ProtocolException.Kind.TIMEOUT,
                    "Geen bevestiging op $frame binnen ${ackTimeoutMs / 1000} s",
                )
            if (reply is Reply.Rejected) {
                throw ProtocolException(ProtocolException.Kind.REJECTED, "Commando $frame afgewezen (antwoord: ${reply.text})")
            }
        } finally {
            synchronized(lock) { if (waiter === w) waiter = null }
        }
    }

    /** Verstuurt een reeks; stopt bij de eerste fout. */
    suspend fun sendAll(commands: List<String>) {
        for (c in commands) send(c)
    }
}
