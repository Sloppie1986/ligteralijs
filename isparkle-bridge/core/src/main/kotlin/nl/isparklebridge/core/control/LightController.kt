package nl.isparklebridge.core.control

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import nl.isparklebridge.core.log.BridgeLog
import nl.isparklebridge.core.protocol.Commands
import nl.isparklebridge.core.protocol.LightSetting
import nl.isparklebridge.core.protocol.ProtocolException
import nl.isparklebridge.core.protocol.ProtocolSession
import nl.isparklebridge.core.protocol.Replies
import nl.isparklebridge.core.transport.BleException
import nl.isparklebridge.core.transport.BleTransport
import java.time.LocalDateTime
import java.util.concurrent.atomic.AtomicBoolean

/** Wat de lampjes moeten doen. */
data class DesiredState(val on: Boolean, val setting: LightSetting) {
    fun describe(): String = if (on) "Aan (${setting.describe()})" else "Uit"

    companion object {
        val DEFAULT = DesiredState(on = false, setting = LightSetting())
    }
}

enum class LinkStatus(val label: String, val code: String) {
    GESTOPT("Gestopt", "gestopt"),
    BLUETOOTH_UIT("Bluetooth staat uit", "bluetooth_uit"),
    GEEN_TOESTEMMING("Geen Bluetooth-toestemming", "geen_toestemming"),
    NIET_ONDERSTEUND("Geen Bluetooth LE op dit apparaat", "niet_ondersteund"),
    VERBINDEN("Verbinden…", "verbinden"),
    VERBONDEN("Verbonden", "verbonden"),
    NIET_GEVONDEN("Niet gevonden – geen stroom, buiten bereik of bezet door ander apparaat", "niet_gevonden"),
    BEZET("Kan niet verbinden – mogelijk bezet door ander apparaat", "bezet"),
    VERBROKEN("Verbinding verbroken", "verbroken"),
    FOUT("Fout", "fout"),
}

data class ControllerStatus(
    val link: LinkStatus,
    val detail: String = "",
    /** Tijdstip (ms sinds epoch) van de volgende poging, of null. */
    val retryAtMillis: Long? = null,
    val device: String? = null,
)

/** Laatste verzonden frame en het resultaat. */
data class Exchange(val frame: String, val result: String, val ok: Boolean?, val atMillis: Long)

enum class HeartbeatMode(val label: String) {
    KLOK("Klok synchroniseren (TM1)"),
    TOESTAND("Toestand opnieuw sturen"),
}

data class ControllerConfig(
    /** Commando's voor "uit". Standaard PW0 (zoals de referentie-app). */
    val offCommands: List<String> = listOf(Commands.POWER_OFF),
    /** 0 = geen heartbeat. */
    val heartbeatMinutes: Int = 5,
    val heartbeatMode: HeartbeatMode = HeartbeatMode.KLOK,
    val syncClockOnConnect: Boolean = true,
    /** Na elke (her)verbinding de gewenste toestand opnieuw sturen. */
    val resendOnReconnect: Boolean = true,
)

class Timing(
    val backoffMs: List<Long> = listOf(1_000, 2_000, 5_000, 10_000, 30_000),
    val ackTimeoutMs: Long = 5_000,
    val notReadyPollMs: Long = 5_000,
    /** Minimale pauze voordat een nieuw commando een lopende backoff onderbreekt. */
    val minReconnectGapMs: Long = 3_000,
    /** Na zoveel afwijzingen van dezelfde toestand stoppen we met opnieuw sturen. */
    val maxRejections: Int = 3,
    val rawTimeoutMs: Long = 90_000,
)

interface DesiredStore {
    fun load(): DesiredState?
    fun save(state: DesiredState)
}

/**
 * Toestandsbeheer. Eén coroutine ("de lus") doet alle Bluetooth-werk, dus alles
 * gaat vanzelf één voor één. Andere threads sturen alleen verzoeken in.
 *
 * - Houdt de verbinding open en herverbindt met backoff 1, 2, 5, 10, 30 s (max 30 s).
 * - Na elke (her)verbinding: klok synchroniseren en de gewenste toestand opnieuw sturen.
 * - Bij time-out, afwijzing of verbroken verbinding: verbinding sluiten, opnieuw verbinden,
 *   en de hele reeks opnieuw sturen (nieuwe sessie, volgnummer vanaf 0).
 * - [confirmed] verandert pas als alle commando's met "NNAK" bevestigd zijn.
 */
class LightController(
    private val transport: BleTransport,
    private val store: DesiredStore,
    private val config: () -> ControllerConfig,
    private val log: BridgeLog = BridgeLog.None,
    private val now: () -> LocalDateTime = { LocalDateTime.now() },
    private val wallMillis: () -> Long = { System.currentTimeMillis() },
    private val timing: Timing = Timing(),
) {
    private sealed interface Request {
        data object Apply : Request
        data object SyncClock : Request
        data object Reconnect : Request
        class Raw(val commands: List<String>, val result: CompletableDeferred<String>) : Request
    }

    private class ReconnectRequested : Exception("Opnieuw verbinden op verzoek")

    private val _status = MutableStateFlow(ControllerStatus(LinkStatus.GESTOPT))
    val status: StateFlow<ControllerStatus> = _status.asStateFlow()

    private val _desired = MutableStateFlow(store.load())
    val desired: StateFlow<DesiredState?> = _desired.asStateFlow()

    private val _confirmed = MutableStateFlow<DesiredState?>(null)
    val confirmed: StateFlow<DesiredState?> = _confirmed.asStateFlow()

    private val _exchange = MutableStateFlow<Exchange?>(null)
    val lastExchange: StateFlow<Exchange?> = _exchange.asStateFlow()

    private val requests = Channel<Request>(Channel.UNLIMITED)
    private val applyPending = AtomicBoolean(false)
    @Volatile private var clockSyncPending = false
    @Volatile private var rejections = 0
    @Volatile private var givenUp: DesiredState? = null
    private var job: Job? = null

    val isRunning: Boolean get() = job?.isActive == true

    fun start(scope: CoroutineScope) {
        if (isRunning) return
        job = scope.launch { runLoop() }
    }

    suspend fun stop() {
        job?.cancelAndJoin()
        job = null
        _status.value = ControllerStatus(LinkStatus.GESTOPT)
    }

    // ---------------------------------------------------------------- verzoeken

    /** Nieuwe gewenste toestand; wordt opgeslagen en zo snel mogelijk verstuurd. */
    fun setDesired(state: DesiredState) {
        _desired.value = state
        store.save(state)
        givenUp = null
        rejections = 0
        applyPending.set(true)
        requests.trySend(Request.Apply)
    }

    @Synchronized
    fun update(transform: (DesiredState) -> DesiredState) {
        setDesired(transform(_desired.value ?: DesiredState.DEFAULT))
    }

    fun turnOn() = update { it.copy(on = true) }
    fun turnOff() = update { it.copy(on = false) }

    fun syncClock() {
        clockSyncPending = true
        requests.trySend(Request.SyncClock)
    }

    fun reconnect() {
        requests.trySend(Request.Reconnect)
    }

    /**
     * Verstuurt losse commando's (diagnose). Het volgnummer wordt toegevoegd.
     * Verandert de gewenste toestand niet.
     */
    suspend fun sendRaw(commands: List<String>): String {
        if (!isRunning) return "Mislukt: dienst draait niet"
        if (commands.isEmpty()) return "Niets te versturen"
        val result = CompletableDeferred<String>()
        requests.send(Request.Raw(commands, result))
        return withTimeoutOrNull(timing.rawTimeoutMs) { result.await() } ?: "Mislukt: geen resultaat binnen ${timing.rawTimeoutMs / 1000} s"
    }

    // ---------------------------------------------------------------- de lus

    private fun setStatus(link: LinkStatus, detail: String = "", retryAt: Long? = null, device: String? = _status.value.device) {
        _status.value = ControllerStatus(link, detail, retryAt, device)
    }

    private suspend fun runLoop() {
        var attempt = 0
        log.info("Bluetooth-lus gestart")
        try {
            while (true) {
                val readiness = transport.readiness()
                if (readiness != BleTransport.Readiness.READY) {
                    setStatus(statusFor(readiness), "Wacht tot dit is opgelost")
                    idle(timing.notReadyPollMs, wakeOnApply = false)
                    continue
                }

                setStatus(LinkStatus.VERBINDEN, if (attempt > 0) "Poging ${attempt + 1}" else "")
                val session = ProtocolSession(transport, log, timing.ackTimeoutMs)
                val lost = CompletableDeferred<String>()
                transport.setListener(object : BleTransport.Listener {
                    override fun onNotification(data: ByteArray) = session.onNotification(data)
                    override fun onDisconnected(reason: String) {
                        session.onLinkLost(reason)
                        lost.complete(reason)
                    }
                })

                var failure: Pair<LinkStatus, String>? = null
                var immediate = false
                try {
                    val device = transport.connect()
                    log.info("Verbonden met $device")
                    setStatus(LinkStatus.VERBONDEN, "", device = device)
                    connected(session, lost) { attempt = 0 }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ReconnectRequested) {
                    log.info("Opnieuw verbinden op verzoek")
                    immediate = true
                } catch (e: BleException) {
                    failure = statusFor(e.kind) to (e.message ?: e.kind.name)
                } catch (e: ProtocolException) {
                    val link = if (e.kind == ProtocolException.Kind.LINK_LOST) LinkStatus.VERBROKEN else LinkStatus.FOUT
                    failure = link to (e.message ?: e.kind.name)
                } catch (e: Exception) {
                    failure = LinkStatus.FOUT to e.toString()
                } finally {
                    transport.setListener(null)
                    withContext(NonCancellable) { transport.disconnect() }
                }

                if (immediate) {
                    attempt = 0
                    setStatus(LinkStatus.VERBINDEN, "Opnieuw verbinden…")
                    idle(500, wakeOnApply = false)
                    continue
                }
                val f = failure ?: (LinkStatus.VERBROKEN to "Verbinding gesloten")
                val wait = timing.backoffMs[minOf(attempt, timing.backoffMs.lastIndex)]
                attempt++
                log.warn("${f.second} – opnieuw proberen over ${wait / 1000} s")
                setStatus(f.first, f.second, wallMillis() + wait)
                idle(wait, wakeOnApply = true)
            }
        } finally {
            failQueuedRaw("dienst gestopt")
            log.info("Bluetooth-lus gestopt")
        }
    }

    /** Wachten zonder verbinding. Verzoeken worden afgehandeld of uitgesteld. */
    private suspend fun idle(ms: Long, wakeOnApply: Boolean) {
        withTimeoutOrNull(ms) {
            while (true) {
                when (val r = requests.receive()) {
                    Request.Reconnect -> return@withTimeoutOrNull
                    Request.Apply -> if (wakeOnApply && applyPending.get()) {
                        // Nieuw commando: niet de hele backoff afwachten, maar wel even pauzeren.
                        delay(minOf(ms, timing.minReconnectGapMs))
                        return@withTimeoutOrNull
                    }
                    Request.SyncClock -> Unit // gebeurt bij de volgende verbinding
                    is Request.Raw -> r.result.complete("Mislukt: niet verbonden (${_status.value.link.label})")
                }
            }
        }
    }

    private suspend fun connected(session: ProtocolSession, lost: CompletableDeferred<String>, onReady: () -> Unit) {
        val cfg = config()
        if (cfg.syncClockOnConnect || clockSyncPending) {
            clockSyncPending = false
            send(session, Commands.clock(now()))
        }
        val d = _desired.value
        applyPending.set(false)
        if (d != null && (cfg.resendOnReconnect || d != _confirmed.value)) {
            applyDesired(session)
        }
        onReady()

        while (true) {
            val hbMinutes = config().heartbeatMinutes
            val waitMs = if (hbMinutes > 0) hbMinutes * 60_000L else Long.MAX_VALUE
            val event: Any? = withTimeoutOrNull(waitMs) {
                select<Any> {
                    lost.onAwait { it }
                    requests.onReceive { it }
                }
            }
            when (event) {
                null -> heartbeat(session)
                is String -> throw ProtocolException(ProtocolException.Kind.LINK_LOST, event)
                Request.Apply -> if (applyPending.getAndSet(false)) applyDesired(session)
                Request.SyncClock -> if (clockSyncPending) {
                    clockSyncPending = false
                    log.info("Klok synchroniseren")
                    send(session, Commands.clock(now()))
                }
                Request.Reconnect -> throw ReconnectRequested()
                is Request.Raw -> sendRaw(session, event)
            }
        }
    }

    private suspend fun heartbeat(session: ProtocolSession) {
        when (config().heartbeatMode) {
            HeartbeatMode.KLOK -> {
                log.info("Heartbeat: klok")
                send(session, Commands.clock(now()))
            }
            HeartbeatMode.TOESTAND -> {
                log.info("Heartbeat: toestand opnieuw")
                applyDesired(session)
            }
        }
    }

    private suspend fun applyDesired(session: ProtocolSession) {
        val d = _desired.value ?: return
        if (givenUp == d) {
            log.warn("Toestand '${d.describe()}' is eerder ${timing.maxRejections}× afgewezen; niet opnieuw gestuurd")
            return
        }
        val commands = if (d.on) {
            Commands.light(d.setting)
        } else {
            config().offCommands.ifEmpty { listOf(Commands.POWER_OFF) }
        }
        log.info("Toestand sturen: ${d.describe()}")
        try {
            for (c in commands) send(session, c)
        } catch (e: ProtocolException) {
            if (e.kind == ProtocolException.Kind.REJECTED || e.kind == ProtocolException.Kind.INVALID) {
                rejections++
                if (rejections >= timing.maxRejections || e.kind == ProtocolException.Kind.INVALID) {
                    givenUp = d
                    log.warn("Toestand '${d.describe()}' wordt niet meer automatisch opnieuw gestuurd (afgewezen/ongeldig)")
                }
            }
            throw e
        }
        rejections = 0
        _confirmed.value = d
        log.info("Bevestigd: ${d.describe()}")
    }

    private suspend fun sendRaw(session: ProtocolSession, r: Request.Raw) {
        log.info("Diagnose: ${r.commands.joinToString(" ; ")}")
        try {
            for (c in r.commands) send(session, c)
            r.result.complete("OK: ${r.commands.size} commando('s) bevestigd met AK")
        } catch (e: ProtocolException) {
            r.result.complete("Mislukt: ${e.message}")
            // Volgens het protocol is de toestand na een fout onzeker: opnieuw verbinden.
            throw e
        }
    }

    private suspend fun send(session: ProtocolSession, command: String) {
        val frame = runCatching { Replies.prefix(session.nextSequence) + command }.getOrDefault(command)
        _exchange.value = Exchange(frame, "wacht op antwoord…", null, wallMillis())
        try {
            session.send(command)
            _exchange.value = Exchange(frame, session.lastReply ?: "AK", true, wallMillis())
        } catch (e: ProtocolException) {
            _exchange.value = Exchange(frame, e.message ?: e.kind.name, false, wallMillis())
            throw e
        }
    }

    private fun failQueuedRaw(reason: String) {
        while (true) {
            val r = requests.tryReceive().getOrNull() ?: break
            if (r is Request.Raw) r.result.complete("Mislukt: $reason")
            if (r is Request.Apply) applyPending.set(true)
        }
    }

    companion object {
        fun statusFor(r: BleTransport.Readiness): LinkStatus = when (r) {
            BleTransport.Readiness.READY -> LinkStatus.VERBINDEN
            BleTransport.Readiness.BLUETOOTH_OFF -> LinkStatus.BLUETOOTH_UIT
            BleTransport.Readiness.NO_PERMISSION -> LinkStatus.GEEN_TOESTEMMING
            BleTransport.Readiness.UNSUPPORTED -> LinkStatus.NIET_ONDERSTEUND
        }

        fun statusFor(k: BleException.Kind): LinkStatus = when (k) {
            BleException.Kind.BLUETOOTH_OFF -> LinkStatus.BLUETOOTH_UIT
            BleException.Kind.NO_PERMISSION -> LinkStatus.GEEN_TOESTEMMING
            BleException.Kind.UNSUPPORTED -> LinkStatus.NIET_ONDERSTEUND
            BleException.Kind.NOT_FOUND -> LinkStatus.NIET_GEVONDEN
            BleException.Kind.CONNECT_FAILED -> LinkStatus.BEZET
            BleException.Kind.SERVICE_MISSING, BleException.Kind.NOTIFY_FAILED -> LinkStatus.FOUT
            BleException.Kind.WRITE_FAILED, BleException.Kind.NOT_CONNECTED -> LinkStatus.VERBROKEN
        }
    }
}
