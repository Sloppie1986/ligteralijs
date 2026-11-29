package nl.sloppie.assistent

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

/** Eén scherm: instellingen invullen, starten/stoppen, en zien wat Sloppie hoort en zegt. */
class MainActivity : Activity() {

    private lateinit var instellingen: Instellingen
    private lateinit var statusTekst: TextView
    private val toonStatus: (String) -> Unit = { statusTekst.text = it }

    @SuppressLint("SetTextI18n")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        instellingen = Instellingen(this)
        val dp = resources.displayMetrics.density

        val kolom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((24 * dp).toInt(), (32 * dp).toInt(), (24 * dp).toInt(), (24 * dp).toInt())
        }
        fun kop(t: String) = TextView(this).apply {
            text = t; textSize = 15f; setTypeface(typeface, Typeface.BOLD)
            setPadding(0, (16 * dp).toInt(), 0, (4 * dp).toInt())
        }.also { kolom.addView(it) }
        fun uitleg(t: String) = TextView(this).apply { text = t; textSize = 13f; alpha = 0.7f }.also { kolom.addView(it) }
        fun veld(waarde: String, hint: String, geheim: Boolean = false) = EditText(this).apply {
            setText(waarde); this.hint = hint; isSingleLine = true
            inputType = if (geheim) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }.also { kolom.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
        fun knop(t: String, actie: () -> Unit) = Button(this).apply { text = t; setOnClickListener { actie() } }
            .also { kolom.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }

        kolom.addView(TextView(this).apply {
            text = "Sloppie"; textSize = 30f; setTypeface(typeface, Typeface.BOLD); gravity = Gravity.START
        })
        uitleg("Roep \"Hé Sloppie\" en zeg wat er moet gebeuren. Sloppie luistert op de achtergrond, ook als je dashboard voorin staat.")

        statusTekst = TextView(this).apply {
            textSize = 17f; setPadding(0, (16 * dp).toInt(), 0, (8 * dp).toInt())
        }
        kolom.addView(statusTekst)

        knop("▶  Start luisteren") { start() }
        knop("■  Stop") {
            instellingen.actief = false
            startService(Intent(this, LuisterService::class.java).setAction(LuisterService.ACTIE_STOP))
        }

        kop("Typ een opdracht om te testen")
        val test = veld("", "bv. doe de keukenlamp aan")
        knop("Stuur naar Sloppie") {
            val t = test.text.toString().trim()
            if (t.isNotEmpty() && klaarOmTeStarten()) {
                startForegroundService(Intent(this, LuisterService::class.java).setAction(LuisterService.ACTIE_TEST).putExtra("tekst", t))
                test.setText("")
            }
        }

        kop("Home Assistant-adres")
        val url = veld(instellingen.haUrl, "http://192.168.1.10:8123")
        kop("Home Assistant-token")
        uitleg("Home Assistant → je profiel → Beveiliging → Langlevende toegangstokens → Token aanmaken.")
        val token = veld(instellingen.haToken, "eyJ…", geheim = true)
        kop("Claude API-sleutel")
        uitleg("console.anthropic.com → API Keys. Begint met sk-ant-.")
        val sleutel = veld(instellingen.claudeSleutel, "sk-ant-…", geheim = true)
        kop("Wekwoord")
        uitleg("Wat je na \"Hé\" roept.")
        val woord = veld(instellingen.wekwoord, "sloppie")

        knop("Opslaan") {
            instellingen.haUrl = url.text.toString()
            instellingen.haToken = token.text.toString()
            instellingen.claudeSleutel = sleutel.text.toString()
            instellingen.wekwoord = woord.text.toString()
            Toast.makeText(this, "Opgeslagen", Toast.LENGTH_SHORT).show()
            if (instellingen.actief) start()   // service opnieuw opstarten met de nieuwe gegevens
        }
        knop("Verbinding met Home Assistant testen") {
            val ha = HomeAssistant(url.text.toString().trim().trimEnd('/'), token.text.toString().trim())
            Executors.newSingleThreadExecutor().execute {
                val r = runCatching { "Home Assistant: " + ha.test() }.getOrElse { "Mislukt: ${it.message}" }
                runOnUiThread { Toast.makeText(this, r, Toast.LENGTH_LONG).show() }
            }
        }
        knop("Batterijbeperking uitzetten (aanbevolen)") { batterijUit() }

        setContentView(ScrollView(this).apply { addView(kolom) })
        vraagToestemming()
        if (instellingen.actief && instellingen.compleet() && heeftMicrofoon()) start()
    }

    override fun onStart() { super.onStart(); Status.volg(toonStatus) }
    override fun onStop() { Status.stop(toonStatus); super.onStop() }

    private fun heeftMicrofoon() =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun vraagToestemming() {
        val nodig = listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
            .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (nodig.isNotEmpty()) requestPermissions(nodig.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (instellingen.actief && instellingen.compleet() && heeftMicrofoon()) start()
    }

    private fun klaarOmTeStarten(): Boolean {
        if (!instellingen.compleet()) {
            Toast.makeText(this, "Vul eerst het Home Assistant-adres, token en Claude-sleutel in en tik Opslaan.", Toast.LENGTH_LONG).show()
            return false
        }
        if (!heeftMicrofoon()) {
            vraagToestemming()
            return false
        }
        return true
    }

    private fun start() {
        if (!klaarOmTeStarten()) return
        instellingen.actief = true
        // Altijd vers opstarten, zodat gewijzigde instellingen meteen gelden.
        stopService(Intent(this, LuisterService::class.java))
        startForegroundService(Intent(this, LuisterService::class.java))
    }

    @SuppressLint("BatteryLife")
    private fun batterijUit() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            Toast.makeText(this, "Staat al goed.", Toast.LENGTH_SHORT).show()
        } else {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
    }
}
