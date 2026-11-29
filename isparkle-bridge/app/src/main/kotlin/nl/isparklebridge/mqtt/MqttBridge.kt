package nl.isparklebridge.mqtt

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nl.isparklebridge.core.control.DesiredState
import nl.isparklebridge.core.control.LightController
import nl.isparklebridge.core.ha.HaAction
import nl.isparklebridge.core.ha.HaMapping
import nl.isparklebridge.core.ha.HaTopics
import nl.isparklebridge.core.log.BridgeLog
import nl.isparklebridge.settings.Settings
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.MqttCallback
import org.eclipse.paho.client.mqttv3.MqttClient
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence

/**
 * Koppeling met Home Assistant via MQTT (Eclipse Paho). Eigen herverbindlus met
 * backoff, zodat een broker die even weg is nooit tot een crash leidt.
 * De lichttoestand wordt alleen gepubliceerd zoals de lampjes hem bevestigd hebben.
 */
class MqttBridge(
    private val settings: Settings,
    private val controller: LightController,
    private val log: BridgeLog,
    private val appVersion: String,
) {
    data class Status(val label: String, val connected: Boolean = false)

    private val _status = MutableStateFlow(Status("Uit"))
    val status: StateFlow<Status> = _status

    @Volatile private var client: MqttClient? = null
    @Volatile private var topics: HaTopics? = null
    private var job: Job? = null
    private var publisher: Job? = null
    private val publishLock = Any()

    fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        if (!settings.mqttEnabled || settings.mqttHost.isBlank()) {
            _status.value = Status(if (settings.mqttEnabled) "Geen broker ingesteld" else "Uit")
            return
        }
        job = scope.launch(Dispatchers.IO) { loop() }
        publisher = scope.launch(Dispatchers.IO) { publishChanges() }
    }

    suspend fun stop() {
        publisher?.cancelAndJoin()
        job?.cancelAndJoin()
        job = null
        publisher = null
        withContext(Dispatchers.IO) { closeClient(graceful = true) }
        _status.value = Status("Uit")
    }

    private suspend fun loop() {
        val backoff = listOf(2_000L, 5_000L, 10_000L, 30_000L, 60_000L)
        var attempt = 0
        try {
            while (true) {
                val t = HaTopics(
                    settings.topicPrefix.trim().trimEnd('/').ifEmpty { "isparkle" },
                    settings.discoveryPrefix.trim().trimEnd('/').ifEmpty { "homeassistant" },
                    settings.nodeId,
                )
                val uri = (if (settings.mqttTls) "ssl://" else "tcp://") + settings.mqttHost.trim() + ":" + settings.mqttPort
                _status.value = Status("Verbinden met ${settings.mqttHost}:${settings.mqttPort}…")
                val lost = CompletableDeferred<Throwable?>()
                try {
                    val c = MqttClient(uri, settings.nodeId, MemoryPersistence())
                    c.setCallback(object : MqttCallback {
                        override fun connectionLost(cause: Throwable?) { lost.complete(cause) }
                        override fun messageArrived(topic: String, message: MqttMessage) {
                            onMessage(t, topic, String(message.payload, Charsets.UTF_8))
                        }
                        override fun deliveryComplete(token: IMqttDeliveryToken?) {}
                    })
                    val opts = MqttConnectOptions().apply {
                        isCleanSession = true
                        isAutomaticReconnect = false
                        connectionTimeout = 10
                        keepAliveInterval = 30
                        if (settings.mqttUser.isNotBlank()) {
                            userName = settings.mqttUser
                            password = settings.mqttPassword.toCharArray()
                        }
                        setWill(t.availability, HaMapping.OFFLINE.toByteArray(), 1, true)
                    }
                    c.connect(opts)
                    client = c
                    topics = t
                    c.subscribe(t.commandTopics.toTypedArray(), IntArray(t.commandTopics.size) { 1 })
                    publishAll(t)
                    log.info("MQTT verbonden met ${settings.mqttHost}:${settings.mqttPort} (prefix ${t.prefix})")
                    _status.value = Status("Verbonden met ${settings.mqttHost}:${settings.mqttPort}", true)
                    attempt = 0
                    val cause = lost.await()
                    log.warn("MQTT-verbinding verloren: ${cause?.message ?: "onbekend"}")
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log.warn("MQTT-fout: ${e.message ?: e.javaClass.simpleName}")
                }
                closeClient(graceful = false)
                val wait = backoff[minOf(attempt, backoff.lastIndex)]
                attempt++
                _status.value = Status("Niet verbonden – opnieuw over ${wait / 1000} s")
                delay(wait)
            }
        } finally {
            topics = null
        }
    }

    private fun onMessage(t: HaTopics, topic: String, payload: String) {
        val current = controller.desired.value ?: DesiredState.DEFAULT
        when (val action = HaMapping.interpret(t, topic, payload, current)) {
            is HaAction.SetState -> {
                log.info("HA-commando: ${action.state.describe()}")
                controller.setDesired(action.state)
            }
            HaAction.SyncClock -> controller.syncClock()
            HaAction.Reconnect -> controller.reconnect()
            HaAction.HomeAssistantOnline -> {
                log.info("Home Assistant is (opnieuw) gestart: discovery en toestand opnieuw publiceren")
                Thread { runCatching { publishAll(t) } }.start()
            }
            is HaAction.Ignored -> log.warn(action.reason)
        }
    }

    private fun publishAll(t: HaTopics) {
        for ((topic, payload) in HaMapping.discovery(t, appVersion)) publish(topic, payload, true)
        publish(t.availability, HaMapping.ONLINE, true)
        publishLight(t)
        publishBluetooth(t)
    }

    private fun publishLight(t: HaTopics) {
        val confirmed = controller.confirmed.value
        val shown = confirmed ?: controller.desired.value ?: return
        if (confirmed != null) publish(t.lightState, HaMapping.lightStateJson(confirmed), true)
        publish(t.colorState, shown.setting.color.label, true)
    }

    private fun publishBluetooth(t: HaTopics) {
        val s = controller.status.value
        publish(t.bluetoothState, s.link.code, true)
        publish(
            t.bluetoothAttributes,
            HaMapping.bluetoothAttributesJson(s, controller.lastExchange.value, controller.desired.value, controller.confirmed.value),
            true,
        )
    }

    /** Publiceert bij elke wijziging van bevestigde toestand of Bluetooth-status. */
    private suspend fun publishChanges() = kotlinx.coroutines.coroutineScope {
        launch {
            controller.confirmed.filterNotNull().distinctUntilChanged().collect { topics?.let { publishLight(it) } }
        }
        launch {
            combine(controller.status, controller.desired, controller.lastExchange) { s, d, e -> Triple(s, d, e) }
                .distinctUntilChanged()
                .collect { topics?.let { publishBluetooth(it) } }
        }
    }

    private fun publish(topic: String, payload: String, retained: Boolean) {
        val c = client ?: return
        synchronized(publishLock) {
            try {
                if (c.isConnected) c.publish(topic, payload.toByteArray(Charsets.UTF_8), 1, retained)
            } catch (e: Exception) {
                log.warn("Publiceren op $topic mislukt: ${e.message}")
            }
        }
    }

    private fun closeClient(graceful: Boolean) {
        val c = client ?: return
        client = null
        runCatching {
            if (graceful && c.isConnected) {
                topics?.let { c.publish(it.availability, HaMapping.OFFLINE.toByteArray(), 1, true) }
                c.disconnect(2_000)
            } else if (c.isConnected) {
                c.disconnectForcibly(1_000, 1_000)
            }
        }
        runCatching { c.close(true) }
    }
}
