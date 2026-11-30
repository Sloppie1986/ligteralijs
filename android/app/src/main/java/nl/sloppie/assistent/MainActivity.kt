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
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

/** Eén scherm: instellingen invullen, stem kiezen, starten/stoppen, en zien wat Sloppie hoort en zegt. */
class MainActivity : Activity() {

    private lateinit var instellingen: Instellingen
    private lateinit var statusTekst: TextView
    private lateinit var proefStem: Stem
    private lateinit var stemKeuze: Spinner
    private val toonStatus: (String) -> Unit = { statusTekst.text = it }

    @SuppressLint("SetTextI18n")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        instellingen = Instellingen(this)
        val dp = resources.displayMetrics.density

        val kolom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((24 * dp).toInt(), (32 * dp).toInt(), (24 * dp).toInt(), (48 * dp).toInt())
        }
        fun voeg(v: View) = v.also { kolom.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
        fun kop(t: String) = voeg(TextView(this).apply {
            text = t; textSize = 16f; setTypeface(typeface, Typeface.BOLD)
            setPadding(0, (20 * dp).toInt(), 0, (4 * dp).toInt())
        })
        fun uitleg(t: String) = voeg(TextView(this).apply { text = t; textSize = 13f; alpha = 0.7f }) as TextView
        fun veld(waarde: String, hint: String, geheim: Boolean = false, regels: Int = 1) = voeg(EditText(this).apply {
            setText(waarde); this.hint = hint
            if (regels == 1) {
                isSingleLine = true
                inputType = if (geheim) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            } else {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                minLines = regels
            }
        }) as EditText
        fun knop(t: String, actie: () -> Unit) = voeg(Button(this).apply { text = t; setOnClickListener { actie() } }) as Button
        fun schakelaar(t: String, aan: Boolean, bij: (Boolean) -> Unit) = voeg(Switch(this).apply {
            text = t; isChecked = aan; textSize = 15f; setPadding(0, (8 * dp).toInt(), 0, (8 * dp).toInt())
            setOnCheckedChangeListener { _, b -> bij(b) }
        })
        fun schuif(t: String, min: Float, max: Float, waarde: Float, bij: (Float) -> Unit) {
            val label = uitleg("")
            fun toon(w: Float) { label.text = "$t: ${"%.2f".format(w)}" }
            toon(waarde)
            voeg(SeekBar(this).apply {
                this.max = 100
                progress = (((waarde - min) / (max - min)) * 100).toInt()
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, p: Int, vanGebruiker: Boolean) {
                        val w = min + (max - min) * p / 100f; toon(w); bij(w)
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) { proefStem.pasToe() }
                })
            })
        }

        voeg(TextView(this).apply { text = "Sloppie"; textSize = 30f; setTypeface(typeface, Typeface.BOLD) })
        uitleg("Roep \"Hé Sloppie\" en zeg wat er moet gebeuren. Sloppie luistert op de achtergrond, ook als je dashboard voorin staat.")

        statusTekst = voeg(TextView(this).apply { textSize = 17f; setPadding(0, (16 * dp).toInt(), 0, (8 * dp).toInt()) }) as TextView

        knop("▶  Start luisteren") { start() }
        knop("■  Afsluiten") {
            instellingen.actief = false
            startService(Intent(this, LuisterService::class.java).setAction(LuisterService.ACTIE_STOP))
        }

        kop("Typ een opdracht om te testen")
        val test = veld("", "bv. zet een timer van 5 minuten")
        knop("Stuur naar Sloppie") {
            val t = test.text.toString().trim()
            if (t.isNotEmpty() && klaarOmTeStarten()) {
                instellingen.actief = true
                startForegroundService(Intent(this, LuisterService::class.java).setAction(LuisterService.ACTIE_TEST).putExtra("tekst", t))
                test.setText("")
            }
        }

        // ----- Stem -----
        kop("Stem")
        uitleg("Mijn voorstel staat bovenaan: de beste Nederlandse stem die op de tablet zelf draait (snel, gratis, ook zonder internet). Tik op \"Laat horen\" om te vergelijken. Staan er weinig stemmen? Tik op \"Meer stemmen\" en download Nederlands in hoge kwaliteit.")
        stemKeuze = voeg(Spinner(this)) as Spinner
        proefStem = Stem(this, instellingen) { }
        knop("🔊  Laat horen") {
            proefStem.pasToe()
            proefStem.zeg("Hoi, ik ben Sloppie. De keukenlamp staat aan, en je timer loopt nog vier minuten.", "proef")
        }
        knop("Meer stemmen downloaden") {
            runCatching { startActivity(Intent("com.android.settings.TTS_SETTINGS")) }
                .onFailure { startActivity(Intent(Settings.ACTION_SETTINGS)) }
        }
        schuif("Spreeksnelheid", 0.6f, 1.6f, instellingen.spreeksnelheid) { instellingen.spreeksnelheid = it }
        schuif("Toonhoogte", 0.7f, 1.3f, instellingen.toonhoogte) { instellingen.toonhoogte = it }
        schuif("Volume van Sloppie", 0.1f, 1f, instellingen.spraakvolume / 100f) { instellingen.spraakvolume = (it * 100).toInt() }
        stemmenVullen()

        // ----- Gedrag -----
        kop("Gedrag")
        schakelaar("Zwevend kaartje boven het dashboard", instellingen.zwevendVenster) {
            instellingen.zwevendVenster = it
            if (it && !Settings.canDrawOverlays(this)) vraagZwevend()
        }
        schakelaar("Piepjes van de spraakherkenning stilzetten (meldingsgeluid staat uit zolang Sloppie luistert)", instellingen.piepjesDempen) {
            instellingen.piepjesDempen = it
            if (!it) PiepDemper(this).herstel()
        }
        schakelaar("Doorpraten: na elk antwoord nog even luisteren zonder wekwoord", instellingen.doorpraten) { instellingen.doorpraten = it }
        kop("Wekwoord")
        uitleg("Wat je na \"Hé\" roept.")
        val woord = veld(instellingen.wekwoord, "sloppie")
        kop("Berichtenlijst (voorlezen op afstand)")
        uitleg("Alles wat op deze to-do-lijst in Home Assistant komt, leest Sloppie direct hardop voor en haalt het daarna van de lijst. Zo kun je vanaf je telefoon of vanuit een Claude-chat een spraakbericht naar de tablet sturen. Leeg laten = uit.")
        val lijst = veld(instellingen.berichtenlijst, "todo.sloppie")
        kop("Eigen afspraken en routines")
        uitleg("Schrijf in gewone taal wat Sloppie moet weten of doen. Bijvoorbeeld:\n• Als ik \"goedenacht\" zeg: alle lampen uit en de voordeur op slot.\n• Als ik \"goedemorgen\" zeg: keukenlamp aan, het weer van vandaag en mijn agenda.\n• Noem me Sam. \"De bank\" is de lamp light.woonkamer_2.")
        val extra = veld(instellingen.extraInstructies, "Jouw afspraken…", regels = 4)

        // ----- Verbinding -----
        kop("Home Assistant-adres")
        val url = veld(instellingen.haUrl, "http://192.168.1.10:8123")
        kop("Home Assistant-token")
        uitleg("Home Assistant → je profiel → Beveiliging → Langlevende toegangstokens → Token aanmaken.")
        val token = veld(instellingen.haToken, "eyJ…", geheim = true)
        kop("Claude API-sleutel")
        uitleg("console.anthropic.com → API Keys. Begint met sk-ant-.")
        val sleutel = veld(instellingen.claudeSleutel, "sk-ant-…", geheim = true)

        knop("💾  Opslaan") {
            instellingen.haUrl = url.text.toString()
            instellingen.haToken = token.text.toString()
            instellingen.claudeSleutel = sleutel.text.toString()
            instellingen.wekwoord = woord.text.toString()
            instellingen.extraInstructies = extra.text.toString()
            instellingen.berichtenlijst = lijst.text.toString()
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

        kop("Rechten")
        knop("Batterijbeperking uitzetten (aanbevolen)") { batterijUit() }
        knop("Zwevend kaartje toestaan") { vraagZwevend() }

        setContentView(ScrollView(this).apply { addView(kolom) })
        vraagToestemming()
        if (instellingen.actief && instellingen.compleet() && heeftMicrofoon()) start()
    }

    /** Stemmen komen pas binnen als de spraakmotor klaar is; even wachten en dan de lijst vullen. */
    private fun stemmenVullen(poging: Int = 0) {
        if (!proefStem.gereed) {
            if (poging < 20) statusTekst.postDelayed({ stemmenVullen(poging + 1) }, 250)
            return
        }
        val stemmen = proefStem.nederlandseStemmen()
        val namen = mutableListOf("Automatisch (mijn voorstel: ${proefStem.besteStem()?.name ?: "standaard"})")
        stemmen.forEachIndexed { i, v -> namen += Stem.beschrijf(v, i + 1) }
        stemKeuze.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, namen)
        val huidig = stemmen.indexOfFirst { it.name == instellingen.stemNaam }
        stemKeuze.setSelection(if (huidig >= 0) huidig + 1 else 0)
        stemKeuze.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                instellingen.stemNaam = if (pos == 0) "" else stemmen[pos - 1].name
                proefStem.pasToe()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
    }

    override fun onStart() { super.onStart(); Status.volg(toonStatus) }
    override fun onStop() { Status.stop(toonStatus); super.onStop() }
    override fun onDestroy() { proefStem.sluit(); super.onDestroy() }

    override fun onPause() {
        super.onPause()
        // Gekozen stem, snelheid en volume direct doorgeven aan de draaiende service.
        if (instellingen.actief && heeftMicrofoon()) {
            runCatching { startService(Intent(this, LuisterService::class.java).setAction(LuisterService.ACTIE_STEM)) }
        }
    }

    private fun heeftMicrofoon() =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun vraagToestemming() {
        val nodig = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (android.os.Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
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
        instellingen.gedempt = false
        // Altijd vers opstarten, zodat gewijzigde instellingen (ook de stem) meteen gelden.
        stopService(Intent(this, LuisterService::class.java))
        startForegroundService(Intent(this, LuisterService::class.java))
        if (instellingen.zwevendVenster && !Settings.canDrawOverlays(this)) vraagZwevend()
    }

    private fun vraagZwevend() {
        if (Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Zwevend kaartje is al toegestaan.", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "Zet \"Sloppie\" aan bij Weergeven vóór andere apps.", Toast.LENGTH_LONG).show()
        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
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
