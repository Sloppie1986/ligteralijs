package nl.isparklebridge.core.transport

/**
 * Bluetooth-transport: verbinden, bytes schrijven, notificaties ontvangen.
 * De Android-implementatie zit in de app-module; voor tests is er een nep-transport.
 *
 * Alle methodes worden alleen door de [nl.isparklebridge.core.control.LightController]
 * aangeroepen, en altijd één tegelijk.
 */
interface BleTransport {
    /** Kan er nu überhaupt verbonden worden? */
    fun readiness(): Readiness

    /** Ontvanger van notificaties en verbroken verbindingen (callbacks mogen van elke thread komen). */
    fun setListener(listener: Listener?)

    /**
     * Zoek (indien nodig) en verbind met de lampjes, haal de service op en zet
     * notificaties op RX aan. Geeft een korte omschrijving terug (bijv. het adres).
     * @throws BleException
     */
    suspend fun connect(): String

    /** Schrijf één frame (write without response). @throws BleException */
    suspend fun write(data: ByteArray)

    /** Verbreek de verbinding (max. 4 s) en ruim alles op. Gooit nooit. */
    suspend fun disconnect()

    interface Listener {
        fun onNotification(data: ByteArray)
        fun onDisconnected(reason: String)
    }

    enum class Readiness { READY, BLUETOOTH_OFF, NO_PERMISSION, UNSUPPORTED }
}

class BleException(val kind: Kind, message: String) : Exception(message) {
    enum class Kind {
        BLUETOOTH_OFF,
        NO_PERMISSION,
        UNSUPPORTED,
        /** Niet gevonden bij scannen (geen stroom, buiten bereik, of bezet door een ander apparaat). */
        NOT_FOUND,
        /** Gevonden maar verbinden mislukt (vaak: bezet door een ander apparaat). */
        CONNECT_FAILED,
        SERVICE_MISSING,
        NOTIFY_FAILED,
        WRITE_FAILED,
        NOT_CONNECTED,
    }
}
