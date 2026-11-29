package nl.isparklebridge.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import nl.isparklebridge.core.log.BridgeLog
import nl.isparklebridge.core.protocol.Commands
import nl.isparklebridge.core.transport.BleException
import nl.isparklebridge.core.transport.BleException.Kind
import nl.isparklebridge.core.transport.BleTransport
import nl.isparklebridge.settings.Settings
import java.util.UUID

/**
 * Bluetooth LE via de ingebouwde android.bluetooth-API.
 *
 * Verbinden: eerst direct op het opgeslagen adres (werkt ook met scherm uit), anders
 * ~8 s scannen op de naam "iSparkle". De UART-service staat niet in de advertentie,
 * dus we filteren op naam en vragen de service pas na het verbinden op.
 */
@SuppressLint("MissingPermission") // readiness() controleert de toestemmingen vooraf
class AndroidBleTransport(
    private val context: Context,
    private val settings: Settings,
    private val log: BridgeLog,
) : BleTransport {

    companion object {
        val SERVICE: UUID = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e")
        val TX: UUID = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e")
        val RX: UUID = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        const val NAME = "isparkle"

        const val SCAN_MS = 8_000L
        const val CONNECT_MS = 15_000L
        const val SERVICES_MS = 8_000L
        const val NOTIFY_MS = 8_000L
        const val DISCONNECT_MS = 4_000L

        fun requiredPermissions(): Array<String> =
            if (Build.VERSION.SDK_INT >= 31) {
                arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
            }

        fun hasPermissions(context: Context): Boolean = requiredPermissions().all {
            context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
        }

        fun gattStatusText(status: Int): String = when (status) {
            0 -> "ok"
            8 -> "time-out van de verbinding (8)"
            19 -> "verbroken door de lampjes (19)"
            22 -> "verbroken door de tablet (22)"
            62 -> "verbinding niet tot stand gekomen (62)"
            133 -> "algemene GATT-fout (133), vaak bezet of buiten bereik"
            147 -> "verbinding mislukt (147)"
            else -> "status $status"
        }
    }

    private val manager = context.getSystemService(BluetoothManager::class.java)
    private val adapter get() = manager?.adapter

    @Volatile private var listener: BleTransport.Listener? = null
    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var tx: BluetoothGattCharacteristic? = null
    @Volatile private var linkUp = false

    @Volatile private var connectWait: CompletableDeferred<Unit>? = null
    @Volatile private var servicesWait: CompletableDeferred<Unit>? = null
    @Volatile private var descriptorWait: CompletableDeferred<Unit>? = null
    @Volatile private var disconnectWait: CompletableDeferred<Unit>? = null

    override fun readiness(): BleTransport.Readiness {
        val a = adapter
        if (a == null || !context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) {
            return BleTransport.Readiness.UNSUPPORTED
        }
        if (!hasPermissions(context)) return BleTransport.Readiness.NO_PERMISSION
        if (!a.isEnabled) return BleTransport.Readiness.BLUETOOTH_OFF
        return BleTransport.Readiness.READY
    }

    override fun setListener(listener: BleTransport.Listener?) {
        this.listener = listener
    }

    override suspend fun connect(): String {
        when (readiness()) {
            BleTransport.Readiness.UNSUPPORTED -> throw BleException(Kind.UNSUPPORTED, "Geen Bluetooth LE")
            BleTransport.Readiness.NO_PERMISSION -> throw BleException(Kind.NO_PERMISSION, "Bluetooth-toestemming ontbreekt")
            BleTransport.Readiness.BLUETOOTH_OFF -> throw BleException(Kind.BLUETOOTH_OFF, "Bluetooth staat uit")
            BleTransport.Readiness.READY -> Unit
        }
        val a = adapter!!
        val saved = settings.deviceAddress?.takeIf { BluetoothAdapterCompat.validAddress(it) }

        if (saved != null) {
            try {
                log.info("Direct verbinden met opgeslagen lampjes $saved")
                connectTo(a.getRemoteDevice(saved))
                return saved
            } catch (e: BleException) {
                log.warn("Direct verbinden mislukt: ${e.message}. Nu scannen…")
                closeGatt()
            }
        }

        val found = scan(saved)
            ?: throw BleException(
                Kind.NOT_FOUND,
                "Lampjes niet gevonden in ${SCAN_MS / 1000} s scannen (geen stroom, buiten bereik, of verbonden met een ander apparaat zoals de officiële app of een telefoon)",
            )
        if (saved == null) {
            settings.deviceAddress = found.address
            log.info("Lampjes gevonden en opgeslagen: ${found.address}")
        }
        try {
            connectTo(found)
        } catch (e: BleException) {
            closeGatt()
            throw if (e.kind == Kind.CONNECT_FAILED) {
                BleException(Kind.CONNECT_FAILED, "Gevonden maar verbinden mislukt: ${e.message}. Mogelijk bezet door een ander apparaat.")
            } else {
                e
            }
        }
        return found.address
    }

    private suspend fun connectTo(device: BluetoothDevice) {
        closeGatt()
        linkUp = false
        val cw = CompletableDeferred<Unit>().also { connectWait = it }
        val g = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            ?: throw BleException(Kind.CONNECT_FAILED, "connectGatt gaf niets terug")
        gatt = g
        try {
            withTimeoutOrNull(CONNECT_MS) { cw.await() }
                ?: throw BleException(Kind.CONNECT_FAILED, "Geen verbinding binnen ${CONNECT_MS / 1000} s")

            val sw = CompletableDeferred<Unit>().also { servicesWait = it }
            if (!g.discoverServices()) throw BleException(Kind.SERVICE_MISSING, "Services ophalen kon niet starten")
            withTimeoutOrNull(SERVICES_MS) { sw.await() }
                ?: throw BleException(Kind.SERVICE_MISSING, "Services niet opgehaald binnen ${SERVICES_MS / 1000} s")

            val service = g.getService(SERVICE)
                ?: throw BleException(Kind.SERVICE_MISSING, "UART-service 6e400001 niet gevonden – is dit wel het iSparkle-kastje?")
            val txChar = service.getCharacteristic(TX) ?: throw BleException(Kind.SERVICE_MISSING, "TX-kenmerk ontbreekt")
            val rxChar = service.getCharacteristic(RX) ?: throw BleException(Kind.SERVICE_MISSING, "RX-kenmerk ontbreekt")

            if (!g.setCharacteristicNotification(rxChar, true)) {
                throw BleException(Kind.NOTIFY_FAILED, "Notificaties op RX aanzetten mislukt")
            }
            val cccd = rxChar.getDescriptor(CCCD)
            if (cccd != null) {
                val dw = CompletableDeferred<Unit>().also { descriptorWait = it }
                val started = if (Build.VERSION.SDK_INT >= 33) {
                    g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    @Suppress("DEPRECATION")
                    g.writeDescriptor(cccd)
                }
                if (!started) throw BleException(Kind.NOTIFY_FAILED, "Notificatie-descriptor schrijven kon niet starten")
                withTimeoutOrNull(NOTIFY_MS) { dw.await() }
                    ?: throw BleException(Kind.NOTIFY_FAILED, "Notificaties niet bevestigd binnen ${NOTIFY_MS / 1000} s")
            } else {
                log.warn("RX heeft geen CCCD-descriptor; notificaties alleen lokaal aangezet")
            }

            // Best effort: snellere verbinding; fouten negeren.
            runCatching { g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) }
            tx = txChar
            linkUp = true
        } catch (e: Exception) {
            closeGatt()
            throw e
        } finally {
            connectWait = null
            servicesWait = null
            descriptorWait = null
        }
    }

    override suspend fun write(data: ByteArray) {
        val g = gatt
        val c = tx
        if (!linkUp || g == null || c == null) throw BleException(Kind.NOT_CONNECTED, "Niet verbonden")
        if (data.size > Commands.MAX_FRAME_BYTES) throw BleException(Kind.WRITE_FAILED, "Frame te lang (${data.size} bytes)")
        repeat(10) {
            val ok = if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(c, data, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                @Suppress("DEPRECATION")
                c.value = data
                @Suppress("DEPRECATION")
                g.writeCharacteristic(c)
            }
            if (ok) return
            if (!linkUp) throw BleException(Kind.NOT_CONNECTED, "Verbinding weggevallen tijdens schrijven")
            delay(50) // Bluetooth-stack bezig: kort wachten en opnieuw
        }
        throw BleException(Kind.WRITE_FAILED, "Bluetooth-stack weigert te schrijven")
    }

    override suspend fun disconnect() {
        val g = gatt ?: return
        val wasUp = linkUp
        linkUp = false
        tx = null
        if (wasUp) {
            val dw = CompletableDeferred<Unit>().also { disconnectWait = it }
            runCatching { g.disconnect() }
            withTimeoutOrNull(DISCONNECT_MS) { dw.await() }
            disconnectWait = null
        }
        closeGatt()
    }

    private fun closeGatt() {
        val g = gatt
        gatt = null
        tx = null
        linkUp = false
        runCatching { g?.close() }
    }

    // ---------------------------------------------------------------- scannen

    private suspend fun scan(saved: String?): BluetoothDevice? {
        val scanner = adapter?.bluetoothLeScanner ?: throw BleException(Kind.BLUETOOTH_OFF, "Scanner niet beschikbaar")
        // Met het scherm uit levert Android geen resultaten van ongefilterde scans.
        // Dan filteren we op exacte naam/adres; met scherm aan vergelijken we de naam zonder hoofdletters.
        val interactive = context.getSystemService(PowerManager::class.java)?.isInteractive ?: true
        val filters = if (interactive) {
            null
        } else {
            buildList<ScanFilter> {
                add(ScanFilter.Builder().setDeviceName("iSparkle").build())
                if (saved != null) add(ScanFilter.Builder().setDeviceAddress(saved).build())
            }
        }
        val scanSettings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        val result = CompletableDeferred<BluetoothDevice>()
        val others = mutableSetOf<String>()

        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, r: ScanResult) {
                val name = r.scanRecord?.deviceName ?: runCatching { r.device.name }.getOrNull()
                val isSparkle = name?.lowercase() == NAME
                val address = r.device.address
                when {
                    saved != null && address == saved -> result.complete(r.device)
                    saved == null && isSparkle -> result.complete(r.device)
                    isSparkle && others.add(address) ->
                        log.warn("Ander iSparkle-kastje gezien ($address, ${r.rssi} dBm); opgeslagen is $saved. Gebruik 'Lampjes vergeten' als dit de juiste is.")
                }
            }

            override fun onScanFailed(errorCode: Int) {
                result.completeExceptionally(BleException(Kind.NOT_FOUND, "Scannen mislukt (code $errorCode)"))
            }
        }
        log.info("Scannen naar 'iSparkle' (${SCAN_MS / 1000} s, ${if (filters == null) "zonder filter" else "met filter, scherm uit"})")
        scanner.startScan(filters, scanSettings, cb)
        return try {
            withTimeoutOrNull(SCAN_MS) { result.await() }
        } finally {
            runCatching { scanner.stopScan(cb) }
        }
    }

    // ---------------------------------------------------------------- callbacks

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (g !== gatt) {
                // Oude verbinding: alleen opruimen.
                if (newState == BluetoothProfile.STATE_DISCONNECTED) runCatching { g.close() }
                return
            }
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                connectWait?.complete(Unit)
                return
            }
            if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                val wasUp = linkUp
                linkUp = false
                val reason = gattStatusText(status)
                val err = BleException(Kind.CONNECT_FAILED, "Verbinding mislukt: $reason")
                connectWait?.completeExceptionally(err)
                servicesWait?.completeExceptionally(BleException(Kind.SERVICE_MISSING, "Verbroken tijdens services ophalen: $reason"))
                descriptorWait?.completeExceptionally(BleException(Kind.NOTIFY_FAILED, "Verbroken tijdens notificaties aanzetten: $reason"))
                disconnectWait?.complete(Unit)
                if (wasUp) listener?.onDisconnected("Verbinding verbroken: $reason")
                if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    runCatching { g.close() }
                    if (gatt === g) gatt = null
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                servicesWait?.complete(Unit)
            } else {
                servicesWait?.completeExceptionally(BleException(Kind.SERVICE_MISSING, "Services ophalen mislukt: ${gattStatusText(status)}"))
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                descriptorWait?.complete(Unit)
            } else {
                descriptorWait?.completeExceptionally(BleException(Kind.NOTIFY_FAILED, "Notificaties aanzetten mislukt: ${gattStatusText(status)}"))
            }
        }

        // Android 13+: deze variant.
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            if (c.uuid == RX) listener?.onNotification(value.copyOf())
        }

        // Android 12 en ouder. (Op 13+ roept Android beide aan; dan negeren we deze.)
        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT >= 33) return
            @Suppress("DEPRECATION")
            val v = c.value ?: return
            if (c.uuid == RX) listener?.onNotification(v.copyOf())
        }
    }
}

object BluetoothAdapterCompat {
    fun validAddress(a: String): Boolean = android.bluetooth.BluetoothAdapter.checkBluetoothAddress(a)
}
