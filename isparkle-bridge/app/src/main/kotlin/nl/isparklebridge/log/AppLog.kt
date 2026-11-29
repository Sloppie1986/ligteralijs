package nl.isparklebridge.log

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import nl.isparklebridge.core.log.BridgeLog
import nl.isparklebridge.core.log.toHex
import nl.isparklebridge.core.log.toPrintable
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Logboek: laatste regels in het geheugen (voor het diagnosescherm) en ook naar
 * een bestand (max. ~2 × 1 MB), zodat je na een nacht nog kunt zien wat er gebeurde.
 * Hier komen nooit wachtwoorden of sleutels in.
 */
class AppLog(context: Context) : BridgeLog {
    private val file = File(context.filesDir, "isparkle-log.txt")
    private val old = File(context.filesDir, "isparkle-log.1.txt")
    private val lines = ArrayDeque<String>()
    private val writer = Executors.newSingleThreadExecutor()
    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT)
    private val _version = MutableStateFlow(0)
    /** Verandert bij elke nieuwe regel (voor het verversen van de UI). */
    val version: StateFlow<Int> = _version

    override fun info(message: String) = add("   ", message)
    override fun warn(message: String) = add("!! ", message)
    override fun tx(frame: ByteArray) = add("TX ", "${frame.toPrintable()}   [${frame.toHex()}]")
    override fun rx(data: ByteArray) = add("RX ", "${data.toPrintable()}   [${data.toHex()}]")

    private fun add(kind: String, message: String) {
        val line = synchronized(fmt) { fmt.format(Date()) } + "  " + kind + message
        Log.i("iSparkleBridge", line)
        synchronized(lines) {
            lines.addLast(line)
            while (lines.size > MAX_LINES) lines.removeFirst()
        }
        _version.value++
        writer.execute {
            runCatching {
                if (file.length() > MAX_FILE) {
                    old.delete()
                    file.renameTo(old)
                }
                file.appendText(line + "\n")
            }
        }
    }

    fun recent(): List<String> = synchronized(lines) { lines.toList() }

    /** Volledig log (beide bestanden), ingekort tot [maxChars] vanaf het einde. */
    fun export(maxChars: Int = 400_000): String {
        val text = runCatching { (if (old.exists()) old.readText() else "") + (if (file.exists()) file.readText() else "") }
            .getOrDefault(recent().joinToString("\n"))
        return if (text.length > maxChars) text.takeLast(maxChars) else text
    }

    fun clear() {
        synchronized(lines) { lines.clear() }
        writer.execute { file.delete(); old.delete() }
        _version.value++
    }

    companion object {
        const val MAX_LINES = 1500
        const val MAX_FILE = 1_000_000L
    }
}
