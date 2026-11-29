package nl.isparklebridge

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import nl.isparklebridge.ble.AndroidBleTransport
import nl.isparklebridge.core.control.LightController
import nl.isparklebridge.http.LocalHttpServer
import nl.isparklebridge.log.AppLog
import nl.isparklebridge.mqtt.MqttBridge
import nl.isparklebridge.settings.Settings

/**
 * Alles wat bij de achtergronddienst hoort, één keer per proces.
 * De [nl.isparklebridge.service.BridgeService] roept [start] en [stop] aan;
 * de schermen lezen alleen de toestand en sturen verzoeken in.
 */
class Bridge(context: Context) {
    val app: Context = context.applicationContext
    val log = AppLog(app)
    val settings = Settings(app)
    val transport = AndroidBleTransport(app, settings, log)
    val controller = LightController(transport, settings, { settings.controllerConfig() }, log)
    val mqtt = MqttBridge(settings, controller, log, BuildConfigCompat.versionName(app))
    val http = LocalHttpServer(controller, log)

    private var scope: CoroutineScope? = null
    val running: Boolean get() = scope != null

    init {
        settings.secretsResetReason?.let { log.warn(it) }
    }

    @Synchronized
    fun start() {
        if (scope != null) return
        log.info("Dienst start (versie ${BuildConfigCompat.versionName(app)})")
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope = s
        controller.start(s)
        mqtt.start(s)
        if (settings.httpEnabled) http.start(settings.httpPort, settings.httpKey)
    }

    @Synchronized
    fun stop() {
        val s = scope ?: return
        scope = null
        log.info("Dienst stopt")
        http.stop()
        runBlocking {
            runCatching { mqtt.stop() }
            runCatching { controller.stop() }
        }
        s.cancel()
    }

    /** Na het opslaan van instellingen: MQTT en HTTP opnieuw opbouwen. */
    fun applySettings() {
        val s = scope ?: return
        s.launch {
            mqtt.stop()
            mqtt.start(s)
        }
        if (settings.httpEnabled) http.start(settings.httpPort, settings.httpKey) else http.stop()
        controller.reconnect()
    }
}

object BuildConfigCompat {
    fun versionName(c: Context): String =
        runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull() ?: "?"
}
