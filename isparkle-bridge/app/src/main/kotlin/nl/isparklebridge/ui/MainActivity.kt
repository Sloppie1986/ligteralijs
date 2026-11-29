package nl.isparklebridge.ui

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import nl.isparklebridge.BridgeApp
import nl.isparklebridge.ble.AndroidBleTransport
import nl.isparklebridge.core.control.DesiredState
import nl.isparklebridge.core.protocol.Effect
import nl.isparklebridge.core.protocol.LightColor
import nl.isparklebridge.service.BridgeService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private val bridge by lazy { BridgeApp.of(this) }
    private var scope: CoroutineScope? = null

    private lateinit var setupBox: LinearLayout
    private lateinit var stepPerm: TextView
    private lateinit var stepNotify: TextView
    private lateinit var stepBattery: TextView
    private lateinit var stepBluetooth: TextView
    private lateinit var btStatus: TextView
    private lateinit var lampInfo: TextView
    private lateinit var exchange: TextView
    private lateinit var mqttStatus: TextView
    private lateinit var serviceButton: Button
    private lateinit var brightnessLabel: TextView
    private lateinit var brightness: SeekBar
    private var updatingUi = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "iSparkle Bridge"
        setContentView(page {
            setupBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            addView(setupBox)
            with(setupBox) {
                heading("Eerste start – stap voor stap")
                label("Doorloop deze stappen één keer. Daarna draait de dienst op de achtergrond, ook als Fully Kiosk op de voorgrond staat.", 13f)
                stepPerm = label()
                button("1. Bluetooth-toestemming geven (Apparaten in de buurt)") { askBluetoothPermission() }
                stepNotify = label()
                button("2. Meldingen toestaan") { askNotifications() }
                stepBattery = label()
                button("3. Batterijoptimalisatie uitzetten") { askBattery() }
                stepBluetooth = label()
                button("4. Bluetooth aanzetten") { askBluetoothOn() }
                button("5. Klaar – dienst starten") { finishSetup() }
                divider()
            }

            heading("Status")
            btStatus = label(sizeSp = 17f)
            lampInfo = label(sizeSp = 13f)
            exchange = label(sizeSp = 13f, mono = true)
            mqttStatus = label(sizeSp = 13f)

            heading("Bediening")
            row {
                button("Aan") { bridge.controller.turnOn() }
                button("Uit") { bridge.controller.turnOff() }
            }
            brightnessLabel = label()
            brightness = SeekBar(context).apply {
                max = 9
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                        brightnessLabel.text = "Helderheid: ${(p + 1) * 10}%"
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar) {
                        val pct = (s.progress + 1) * 10
                        bridge.controller.update { it.copy(on = true, setting = it.setting.copy(brightness = pct)) }
                    }
                })
            }
            addView(brightness)
            val current = bridge.controller.desired.value ?: DesiredState.DEFAULT
            label("Kleur", 13f)
            spinner(LightColor.entries, current.setting.color, { it.label }) { c ->
                if (!updatingUi) bridge.controller.update { it.copy(on = true, setting = it.setting.copy(color = c)) }
            }
            label("Effect", 13f)
            spinner(Effect.entries, current.setting.effect, { it.label }) { e ->
                if (!updatingUi) bridge.controller.update { it.copy(on = true, setting = it.setting.copy(effect = e)) }
            }
            row {
                button("Klok synchroniseren") {
                    bridge.controller.syncClock()
                    toast("Klok wordt gesynchroniseerd")
                }
                button("Opnieuw verbinden") { bridge.controller.reconnect() }
            }

            heading("Meer")
            row {
                button("Instellingen") { startActivity(Intent(context, SettingsActivity::class.java)) }
                button("Diagnose") { startActivity(Intent(context, DiagnosticsActivity::class.java)) }
            }
            serviceButton = button("") { toggleService() }
        })
    }

    override fun onResume() {
        super.onResume()
        refreshSetup()
        if (bridge.settings.setupDone && !bridge.running) BridgeService.start(this)
        val s = MainScope()
        scope = s
        s.launch {
            combine(bridge.controller.status, bridge.controller.desired, bridge.controller.confirmed, bridge.controller.lastExchange, bridge.mqtt.status) { st, d, c, ex, mq ->
                arrayOf(st, d, c, ex, mq)
            }.collect { render() }
        }
        s.launch {
            while (true) { delay(1_000); render() } // aftellen tot volgende poging
        }
    }

    override fun onPause() {
        scope?.cancel()
        scope = null
        super.onPause()
    }

    private fun render() {
        val st = bridge.controller.status.value
        val retry = st.retryAtMillis?.let { ((it - System.currentTimeMillis()) / 1000).coerceAtLeast(0) }
        btStatus.text = "Bluetooth: ${st.link.label}" +
            (if (st.detail.isNotBlank()) "\n${st.detail}" else "") +
            (if (retry != null) "\nVolgende poging over $retry s" else "") +
            (if (!bridge.running) "\n(dienst draait niet)" else "")
        val d = bridge.controller.desired.value
        val c = bridge.controller.confirmed.value
        lampInfo.text = "Lampjes: ${st.device ?: bridge.settings.deviceAddress ?: "nog niet gevonden"}\n" +
            "Gewenst: ${d?.describe() ?: "nog niets"}\nBevestigd door lampjes: ${c?.describe() ?: "nog niets"}"
        val ex = bridge.controller.lastExchange.value
        exchange.text = if (ex == null) "Laatste commando: –" else
            "Laatste commando (${SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date(ex.atMillis))}): ${ex.frame}\nAntwoord: ${ex.result}"
        mqttStatus.text = "MQTT: ${bridge.mqtt.status.value.label}" +
            (if (bridge.settings.httpEnabled) "\nHTTP: ${bridge.http.statusText}" else "")
        serviceButton.text = if (bridge.running) "Dienst stoppen" else "Dienst starten"
        updatingUi = true
        val pct = (d ?: DesiredState.DEFAULT).setting.brightness
        if (!brightness.isPressed) brightness.progress = pct / 10 - 1
        brightnessLabel.text = "Helderheid: ${(brightness.progress + 1) * 10}%"
        updatingUi = false
    }

    // ---------------------------------------------------------------- eerste start

    private fun permissionOk() = AndroidBleTransport.hasPermissions(this)
    private fun notifyOk() = Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    private fun batteryOk() = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
    private fun bluetoothOk() = runCatching { getSystemService(android.bluetooth.BluetoothManager::class.java).adapter?.isEnabled == true }.getOrDefault(false)

    private fun refreshSetup() {
        fun mark(ok: Boolean, text: String) = (if (ok) "✅ " else "⬜ ") + text
        stepPerm.text = mark(permissionOk(), "Bluetooth-toestemming")
        stepNotify.text = mark(notifyOk(), "Meldingen (voor de vaste melding van de dienst)")
        stepBattery.text = mark(batteryOk(), "Geen batterijoptimalisatie (Android stopt de dienst dan niet)")
        stepBluetooth.text = mark(bluetoothOk(), "Bluetooth staat aan")
        val allOk = permissionOk() && notifyOk() && batteryOk() && bluetoothOk()
        setupBox.visibility = if (bridge.settings.setupDone && allOk) android.view.View.GONE else android.view.View.VISIBLE
    }

    private fun askBluetoothPermission() {
        if (permissionOk()) return toast("Al toegestaan")
        requestPermissions(AndroidBleTransport.requiredPermissions(), 1)
    }

    private fun askNotifications() {
        if (notifyOk()) return toast("Al toegestaan")
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
    }

    @android.annotation.SuppressLint("BatteryLife")
    private fun askBattery() {
        if (batteryOk()) return toast("Al uitgezet")
        runCatching {
            startActivity(Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }.onFailure { startActivity(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun askBluetoothOn() {
        if (bluetoothOk()) return toast("Bluetooth staat al aan")
        if (!permissionOk()) return toast("Geef eerst de Bluetooth-toestemming (stap 1)")
        startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
    }

    private fun finishSetup() {
        if (!permissionOk()) return toast("Stap 1 (Bluetooth-toestemming) is nodig")
        if (!batteryOk()) toast("Let op: batterijoptimalisatie staat nog aan")
        bridge.settings.setupDone = true
        BridgeService.start(this)
        refreshSetup()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshSetup()
        if (requestCode == 1 && permissionOk()) bridge.controller.reconnect()
        if (grantResults.any { it != PackageManager.PERMISSION_GRANTED }) {
            toast("Geweigerd. Zet het eventueel aan via Android-instellingen › Apps › iSparkle Bridge › Rechten.")
        }
    }

    private fun toggleService() {
        if (bridge.running) BridgeService.stop(this) else {
            bridge.settings.setupDone = true
            BridgeService.start(this)
        }
        window.decorView.postDelayed({ render() }, 500)
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()
}
