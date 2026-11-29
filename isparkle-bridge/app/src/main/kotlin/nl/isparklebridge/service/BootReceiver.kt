package nl.isparklebridge.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import nl.isparklebridge.BridgeApp

/** Start de dienst na een herstart van de tablet of na een update van de app. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val bridge = BridgeApp.of(context)
        if (!bridge.settings.autostart || !bridge.settings.setupDone) {
            bridge.log.info("${intent.action}: automatisch starten staat uit of eerste start nog niet afgerond")
            return
        }
        bridge.log.info("${intent.action}: dienst automatisch starten")
        runCatching { BridgeService.start(context) }
            .onFailure { bridge.log.warn("Automatisch starten mislukt: ${it.message}") }
    }
}
