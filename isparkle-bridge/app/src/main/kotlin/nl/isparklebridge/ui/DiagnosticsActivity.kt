package nl.isparklebridge.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import nl.isparklebridge.BridgeApp
import nl.isparklebridge.core.protocol.Commands
import nl.isparklebridge.core.protocol.Effect
import nl.isparklebridge.core.protocol.InvalidCommandException
import nl.isparklebridge.core.protocol.LightColor
import nl.isparklebridge.core.protocol.LightSetting
import java.time.LocalDateTime

/**
 * Diagnose: kandidaat-commando's proberen en ruwe TX/RX bekijken (ASCII en hex).
 * Commando's hier veranderen de gewenste toestand NIET; na een herverbinding stuurt
 * de app gewoon weer de gewenste toestand.
 */
@OptIn(kotlinx.coroutines.FlowPreview::class)
class DiagnosticsActivity : Activity() {
    private val bridge by lazy { BridgeApp.of(this) }
    private var scope: CoroutineScope? = null
    private lateinit var result: TextView
    private lateinit var logView: TextView
    private lateinit var custom: EditText

    private data class Candidate(val label: String, val commands: List<String>)

    private val candidates = listOf(
        Candidate("PW0 – uit (uit referentie-app)", listOf("PW0")),
        Candidate("Vast warm wit 100% (PW1 … PT0000000000000)", Commands.light(LightSetting(100, LightColor.WARM_WIT, Effect.VAST))),
        Candidate("Vast warm wit 10%", Commands.light(LightSetting(10, LightColor.WARM_WIT, Effect.VAST))),
        Candidate("Vast meerkleurig 100%", Commands.light(LightSetting(100, LightColor.MEERKLEURIG, Effect.VAST))),
        Candidate("GOK: uit als frame met niveau 00", listOf("PW1", Commands.frame(LightColor.WARM_WIT, false, 0, 0.0, 0, 0.0), Commands.END_OF_PATTERN)),
        Candidate("Alleen PW1", listOf("PW1")),
        Candidate("Klok (TM1…)", emptyList()), // wordt bij klikken gevuld met de actuele tijd
        Candidate("Timer slot 1 wissen (SP200000000)", listOf(Commands.TIMER_SLOT1_OFF)),
        Candidate("Timer slot 2 wissen (SP400000000)", listOf(Commands.TIMER_SLOT2_OFF)),
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(page {
            heading("Kandidaat-commando's")
            label("Elk commando krijgt automatisch het volgnummer. Je gewenste toestand verandert niet.", 12f)
            for (c in candidates) {
                button(c.label) {
                    val cmds = if (c.commands.isEmpty()) listOf(Commands.clock(LocalDateTime.now())) else c.commands
                    send(cmds)
                }
            }
            heading("Eigen commando")
            custom = field("Commando('s) zonder volgnummer, gescheiden door ; (max 18 tekens per stuk)", "", hint = "bijv. PW0")
            button("Versturen") {
                try {
                    send(Commands.parseList(custom.text.toString()))
                } catch (e: InvalidCommandException) {
                    toast(e.message ?: "Ongeldig")
                }
            }
            result = label(sizeSp = 14f, mono = true)

            heading("Logboek (TX = verzonden, RX = ontvangen)")
            row {
                button("Kopiëren") { copyLog() }
                button("Delen") { shareLog() }
                button("Wissen") { bridge.log.clear() }
            }
            logView = label(sizeSp = 11f, mono = true)
        })
    }

    override fun onResume() {
        super.onResume()
        val s = MainScope()
        scope = s
        s.launch { bridge.log.version.debounce(300).collect { renderLog() } }
        renderLog()
    }

    override fun onPause() {
        scope?.cancel()
        super.onPause()
    }

    private fun renderLog() {
        logView.text = bridge.log.recent().takeLast(400).asReversed().joinToString("\n")
    }

    private fun send(commands: List<String>) {
        if (commands.isEmpty()) return toast("Niets om te versturen")
        result.text = "Bezig: ${commands.joinToString(" ; ")}"
        scope?.launch {
            val r = bridge.controller.sendRaw(commands)
            result.text = r
        }
    }

    private fun copyLog() {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("iSparkle-log", bridge.log.export(200_000)))
        toast("Log gekopieerd")
    }

    private fun shareLog() {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "iSparkle Bridge log")
            putExtra(Intent.EXTRA_TEXT, bridge.log.export(200_000))
        }
        startActivity(Intent.createChooser(send, "Log delen"))
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()
}
