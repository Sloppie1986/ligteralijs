package nl.isparklebridge.ui

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.widget.EditText
import android.widget.Switch
import android.widget.Toast
import nl.isparklebridge.BridgeApp
import nl.isparklebridge.core.control.HeartbeatMode
import nl.isparklebridge.core.protocol.Commands
import nl.isparklebridge.core.protocol.InvalidCommandException

class SettingsActivity : Activity() {
    private val bridge by lazy { BridgeApp.of(this) }
    private val s get() = bridge.settings

    private lateinit var mqttOn: Switch
    private lateinit var host: EditText
    private lateinit var port: EditText
    private lateinit var user: EditText
    private lateinit var password: EditText
    private lateinit var tls: Switch
    private lateinit var prefix: EditText
    private lateinit var discovery: EditText
    private lateinit var offCmd: EditText
    private lateinit var hbMinutes: EditText
    private var hbMode = HeartbeatMode.KLOK
    private lateinit var clockSync: Switch
    private lateinit var resend: Switch
    private lateinit var autostart: Switch
    private lateinit var httpOn: Switch
    private lateinit var httpPort: EditText
    private lateinit var httpKey: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hbMode = runCatching { HeartbeatMode.valueOf(s.heartbeatMode) }.getOrDefault(HeartbeatMode.KLOK)
        setContentView(page {
            heading("Home Assistant (MQTT)")
            mqttOn = switch("MQTT gebruiken", s.mqttEnabled)
            host = field("Broker (IP-adres of naam, bijv. 192.168.1.10)", s.mqttHost)
            port = field("Poort", s.mqttPort.toString(), numeric = true)
            user = field("Gebruikersnaam", s.mqttUser)
            password = field("Wachtwoord", "", password = true,
                hint = if (s.mqttPassword.isEmpty()) "(leeg)" else "•••••• bewaard – leeg laten = ongewijzigd")
            tls = switch("TLS (ssl://) gebruiken", s.mqttTls)
            prefix = field("Topic-prefix", s.topicPrefix)
            discovery = field("Discovery-prefix van Home Assistant", s.discoveryPrefix)
            label("Wachtwoorden worden versleuteld opgeslagen (Android Keystore) en nooit gelogd.", 12f)

            heading("Lampjes")
            offCmd = field("Uit-commando('s), zonder volgnummer, gescheiden door ;", s.offCommandsText)
            label("Standaard PW0 (zoals de referentie-app). Test in Diagnose wat bij jouw lampjes werkt.", 12f)
            hbMinutes = field("Heartbeat-interval in minuten (0 = uit)", s.heartbeatMinutes.toString(), numeric = true)
            label("Heartbeat-soort", 13f)
            spinner(HeartbeatMode.entries, hbMode, { it.label }) { hbMode = it }
            clockSync = switch("Klok synchroniseren bij elke verbinding", s.syncClockOnConnect)
            resend = switch("Toestand opnieuw sturen na elke herverbinding", s.resendOnReconnect)
            button("Opgeslagen lampjes vergeten (opnieuw zoeken)") { forgetDevice() }

            heading("Opstarten")
            autostart = switch("Automatisch starten na herstart van de tablet", s.autostart)

            heading("Lokale HTTP-server (noodroute)")
            httpOn = switch("HTTP-server aan", s.httpEnabled)
            httpPort = field("Poort", s.httpPort.toString(), numeric = true)
            httpKey = field("Gedeelde sleutel (header X-Bridge-Key, min. 8 tekens)", "", password = true,
                hint = if (s.httpKey.isEmpty()) "(leeg)" else "•••••• bewaard – leeg laten = ongewijzigd")

            divider()
            button("Opslaan") { save() }
        })
    }

    private fun save() {
        val offText = offCmd.text.toString().trim()
        try {
            if (Commands.parseList(offText).isEmpty()) throw InvalidCommandException("Uit-commando is leeg")
        } catch (e: InvalidCommandException) {
            return toast("Uit-commando ongeldig: ${e.message}")
        }
        val p = port.text.toString().toIntOrNull()?.takeIf { it in 1..65535 } ?: return toast("Ongeldige MQTT-poort")
        val hp = httpPort.text.toString().toIntOrNull()?.takeIf { it in 1024..65535 } ?: return toast("HTTP-poort moet 1024..65535 zijn")
        val hb = hbMinutes.text.toString().toIntOrNull()?.takeIf { it in 0..1440 } ?: return toast("Heartbeat: 0..1440 minuten")
        if (mqttOn.isChecked && host.text.isBlank()) return toast("Vul de broker in")
        val newKey = httpKey.text.toString()
        if (httpOn.isChecked && newKey.isEmpty() && s.httpKey.length < 8) return toast("Vul een HTTP-sleutel van minstens 8 tekens in")
        if (newKey.isNotEmpty() && newKey.length < 8) return toast("HTTP-sleutel moet minstens 8 tekens zijn")

        s.mqttEnabled = mqttOn.isChecked
        s.mqttHost = host.text.toString().trim()
        s.mqttPort = p
        s.mqttUser = user.text.toString().trim()
        if (password.text.isNotEmpty()) s.mqttPassword = password.text.toString()
        s.mqttTls = tls.isChecked
        s.topicPrefix = prefix.text.toString().trim().ifEmpty { "isparkle" }
        s.discoveryPrefix = discovery.text.toString().trim().ifEmpty { "homeassistant" }
        s.offCommandsText = offText
        s.heartbeatMinutes = hb
        s.heartbeatMode = hbMode.name
        s.syncClockOnConnect = clockSync.isChecked
        s.resendOnReconnect = resend.isChecked
        s.autostart = autostart.isChecked
        s.httpEnabled = httpOn.isChecked
        s.httpPort = hp
        if (newKey.isNotEmpty()) s.httpKey = newKey
        bridge.log.info("Instellingen opgeslagen (MQTT ${if (s.mqttEnabled) "aan" else "uit"}, uit-commando '$offText', heartbeat $hb min ${hbMode.name}, HTTP ${if (s.httpEnabled) "aan" else "uit"})")
        bridge.applySettings()
        toast("Opgeslagen")
        finish()
    }

    private fun forgetDevice() {
        AlertDialog.Builder(this)
            .setMessage("Opgeslagen lampjes (${s.deviceAddress ?: "geen"}) vergeten? De app zoekt daarna opnieuw naar 'iSparkle' en kiest de eerste die hij vindt.")
            .setPositiveButton("Vergeten") { _, _ ->
                s.deviceAddress = null
                bridge.log.info("Opgeslagen lampjes vergeten")
                bridge.controller.reconnect()
            }
            .setNegativeButton("Annuleren", null)
            .show()
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()
}
