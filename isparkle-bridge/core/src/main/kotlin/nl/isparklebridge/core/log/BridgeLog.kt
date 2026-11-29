package nl.isparklebridge.core.log

/** Logboek. Nooit wachtwoorden of sleutels doorgeven. */
interface BridgeLog {
    fun info(message: String)
    fun warn(message: String)
    /** Verzonden frame (inclusief volgnummer). */
    fun tx(frame: ByteArray)
    /** Ontvangen notificatie (ruw). */
    fun rx(data: ByteArray)

    object None : BridgeLog {
        override fun info(message: String) {}
        override fun warn(message: String) {}
        override fun tx(frame: ByteArray) {}
        override fun rx(data: ByteArray) {}
    }
}

fun ByteArray.toHex(): String = joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }

/** ASCII-weergave; niet-afdrukbare bytes als \xNN. */
fun ByteArray.toPrintable(): String = buildString {
    for (b in this@toPrintable) {
        val c = b.toInt() and 0xFF
        when {
            c == 0 -> append("\\0")
            c == 0x0D -> append("\\r")
            c == 0x0A -> append("\\n")
            c in 0x20..0x7E -> append(c.toChar())
            else -> append("\\x%02X".format(c))
        }
    }
}
