package nl.sloppie.assistent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.ModelDownloadListener
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Draait op de achtergrond (voorgrondservice met microfoon), ook als het dashboard voorin
 * staat of het scherm uit is. Luistert continu naar "Hé Sloppie", handelt simpele dingen zelf af,
 * stuurt de rest naar Claude, en spreekt het antwoord uit. Beheert ook timers, wekkers en herinneringen.
 */
class LuisterService : Service(), ClaudeBrein.Apparaat {

    private enum class Fase { WACHT_OP_WEKWOORD, WACHT_OP_OPDRACHT, DENKT, PRAAT, GEDEMPT, UIT }

    private val hoofd = Handler(Looper.getMainLooper())
    private val werker = Executors.newSingleThreadExecutor()
    private val berichtenWerker = Executors.newSingleThreadScheduledExecutor()
    private lateinit var ha: HomeAssistant
    private val teZeggen = java.util.concurrent.ConcurrentLinkedQueue<String>()
    private lateinit var instellingen: Instellingen
    private lateinit var brein: ClaudeBrein
    private lateinit var stem: Stem
    private lateinit var wekker: Wekker
    private lateinit var zwevend: Zwevend
    private lateinit var demper: PiepDemper
    private var herkenner: SpeechRecognizer? = null
    private var opApparaat = true
    private var piep: ToneGenerator? = null
    private var alarm: Ringtone? = null
    private var alarmTekst: String? = null
    private var wakelock: PowerManager.WakeLock? = null
    private var fase = Fase.UIT
    private var foutenOpRij = 0
    private var opdrachtNummer = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instellingen = Instellingen(this)
        wekker = Wekker({ instellingen.klokken = it }, instellingen.klokken)
        ha = HomeAssistant(instellingen.haUrl, instellingen.haToken)
        brein = ClaudeBrein(
            instellingen.claudeSleutel, ha,
            apparaat = this, extraInstructies = instellingen.extraInstructies,
        )
        stem = Stem(this, instellingen) { id -> hoofd.post { naPraten(id) } }
        zwevend = Zwevend(this) { hoofd.post { stopAlles(stilletjes = true) } }
        demper = PiepDemper(this)
        piep = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 50) }.getOrNull()
        wakelock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sloppie:luisteren")
            .apply { setReferenceCounted(false); acquire() }
        hoofd.post(klokTik)
        berichtenWerker.scheduleWithFixedDelay({ haalBerichten() }, 5, 4, java.util.concurrent.TimeUnit.SECONDS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            startForeground(NOTIFICATIE_ID, melding(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (e: Exception) {
            // Android 14+ weigert de microfoon als de app niet in beeld is (bv. herstart door het systeem).
            // Dan niet crashen, maar netjes stoppen en vragen om Sloppie even te openen.
            Log.e(TAG, "startForeground geweigerd", e)
            Status.meld("Android gaf geen toegang tot de microfoon op de achtergrond. Open Sloppie en tik op Start luisteren.")
            NaHerstart.vraagOmTeOpenen(this, "Sloppie is gestopt", "Tik hier om Sloppie weer te laten luisteren.")
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTIE_STOP -> {
                instellingen.actief = false
                stopSelf()
                return START_NOT_STICKY
            }
            ACTIE_DEMP -> { zetGedempt(!instellingen.gedempt); return START_STICKY }
            ACTIE_STEM -> { stem.pasToe(); return START_STICKY }
            ACTIE_STIL -> { stopAlles(stilletjes = true); return START_STICKY }
            ACTIE_TEST -> {
                if (fase == Fase.UIT) fase = Fase.WACHT_OP_WEKWOORD
                intent.getStringExtra("tekst")?.let { verwerk(it) }
                return START_STICKY
            }
        }
        if (fase == Fase.UIT) {
            if (instellingen.gedempt) zetGedempt(true) else { fase = Fase.WACHT_OP_WEKWOORD; luister() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        fase = Fase.UIT
        hoofd.removeCallbacksAndMessages(null)
        herkenner?.destroy()
        demper.herstel()
        stopAlarm()
        stem.sluit()
        zwevend.weg()
        piep?.release()
        werker.shutdownNow()
        berichtenWerker.shutdownNow()
        wakelock?.release()
        Status.meld("Uit")
        super.onDestroy()
    }

    // ---------- Spraakherkenning ----------

    private fun maakHerkenner(): SpeechRecognizer {
        herkenner?.destroy()
        val r = if (opApparaat && SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
        } else {
            opApparaat = false
            SpeechRecognizer.createSpeechRecognizer(this)
        }
        r.setRecognitionListener(luisteraar)
        herkenner = r
        return r
    }

    private fun luisterIntent(opdracht: Boolean) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "nl-NL")
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        if (opdracht) {
            // Na "Hé Sloppie" even de tijd geven om na te denken.
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
        }
    }

    private fun luister(vertraging: Long = 0) {
        hoofd.removeCallbacks(startLuisteren)
        hoofd.postDelayed(startLuisteren, vertraging)
    }

    private val startLuisteren = Runnable {
        if (fase != Fase.WACHT_OP_WEKWOORD && fase != Fase.WACHT_OP_OPDRACHT) return@Runnable
        val r = herkenner ?: maakHerkenner()
        // Geen piepje van Google bij elke (her)start van de spraakherkenning.
        if (instellingen.piepjesDempen) demper.demp() else demper.herstel()
        try {
            r.startListening(luisterIntent(fase == Fase.WACHT_OP_OPDRACHT))
            if (fase == Fase.WACHT_OP_WEKWOORD && alarm == null) Status.meld("Luistert naar \"Hé ${naam()}\"…")
        } catch (e: Exception) {
            Log.w(TAG, "startListening mislukt", e)
            herkenner?.destroy(); herkenner = null
            luister(1000)
        }
    }

    private val luisteraar = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onPartialResults(partialResults: Bundle?) {
            // Live meelezen in het zwevende kaartje terwijl je een opdracht inspreekt.
            if (fase != Fase.WACHT_OP_OPDRACHT) return
            partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                ?.takeIf { it.isNotBlank() }?.let { if (instellingen.zwevendVenster) zwevend.toon("Ik luister…", it) }
        }

        override fun onResults(results: Bundle?) {
            foutenOpRij = 0
            gehoord(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty())
        }

        override fun onError(error: Int) {
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    if (fase == Fase.WACHT_OP_OPDRACHT) {
                        // Niets (meer) gehoord: terug naar wachten op het wekwoord.
                        fase = Fase.WACHT_OP_WEKWOORD
                        zwevend.verberg()
                    }
                    luister(50)
                }
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> {
                    if (opApparaat) {
                        downloadTaalpakket()
                        opApparaat = false
                        herkenner?.destroy(); herkenner = null
                        Status.meld("Nederlands spraakpakket wordt gedownload; tot die tijd via Google online.")
                    }
                    luister(300)
                }
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    Status.meld("Geen toestemming voor de microfoon. Open Sloppie en sta het toe.")
                    stopSelf()
                }
                else -> {
                    foutenOpRij++
                    herkenner?.destroy(); herkenner = null
                    luister(minOf(500L * foutenOpRij, 10_000L))
                }
            }
        }
    }

    private fun downloadTaalpakket() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        runCatching {
            val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
            val intent = luisterIntent(false)
            if (Build.VERSION.SDK_INT >= 34) {
                r.triggerModelDownload(intent, werker, object : ModelDownloadListener {
                    override fun onProgress(completedPercent: Int) {}
                    override fun onSuccess() { hoofd.post { opApparaat = true; r.destroy() } }
                    override fun onScheduled() { hoofd.post { r.destroy() } }
                    override fun onError(error: Int) { hoofd.post { r.destroy() } }
                })
            } else {
                r.triggerModelDownload(intent)
                r.destroy()
            }
        }
    }

    private fun naam() = instellingen.wekwoord.replaceFirstChar { it.uppercase() }

    private fun gehoord(zinnen: List<String>) {
        if (zinnen.isEmpty()) { luister(50); return }

        // Gaat er een wekker/timer af? Dan stopt elk "stop", "oké", "bedankt" of het wekwoord hem.
        if (alarm != null) {
            val stoppen = zinnen.any { z ->
                Lokaal.herken(z) == Lokaal.Actie.Stop || Wekwoord.opdracht(z, instellingen.wekwoord) != null ||
                    Regex("\\b(stop|uit|ok|oke|oké|ja)\\b", RegexOption.IGNORE_CASE).containsMatchIn(z)
            }
            if (stoppen) stopAlles(stilletjes = false) else luister(50)
            return
        }

        when (fase) {
            Fase.WACHT_OP_WEKWOORD -> {
                val opdracht = zinnen.firstNotNullOfOrNull { Wekwoord.opdracht(it, instellingen.wekwoord) }
                when {
                    opdracht == null -> luister(50)
                    opdracht.isNotBlank() -> verwerk(opdracht)          // "Hé Sloppie, doe de lamp aan"
                    else -> {                                            // alleen "Hé Sloppie"
                        fase = Fase.WACHT_OP_OPDRACHT
                        piep?.startTone(ToneGenerator.TONE_PROP_BEEP, 120)
                        Status.meld("Ja? Zeg maar…")
                        if (instellingen.zwevendVenster) zwevend.toon("Ja? Zeg maar…")
                        luister(250)
                    }
                }
            }
            Fase.WACHT_OP_OPDRACHT -> {
                val tekst = zinnen.first()
                verwerk(Wekwoord.opdracht(tekst, instellingen.wekwoord)?.ifBlank { null } ?: tekst)
            }
            else -> Unit
        }
    }

    // ---------- Opdrachten afhandelen ----------

    private fun verwerk(opdracht: String) {
        herkenner?.cancel()
        when (val lokaal = Lokaal.herken(opdracht)) {
            Lokaal.Actie.Stop -> { stopAlles(stilletjes = false); return }
            Lokaal.Actie.MicrofoonUit -> { zetGedempt(true); return }
            Lokaal.Actie.Vergeet -> { brein.vergeet(); zeg(opdracht, "Oké, ik ben het vergeten."); return }
            is Lokaal.Actie.Zeg -> { zeg(opdracht, lokaal.tekst); return }
            null -> Unit
        }

        fase = Fase.DENKT
        val nummer = ++opdrachtNummer
        Status.meld("Jij: $opdracht\nSloppie denkt na…")
        if (instellingen.zwevendVenster) zwevend.toon("Even denken…", opdracht)
        werker.execute {
            val antwoord = try {
                brein.vraag(opdracht)
            } catch (e: Exception) {
                Log.e(TAG, "Claude", e)
                "Er ging iets mis: ${e.message ?: "onbekende fout"}"
            }
            // Is er intussen "stop" gezegd of op het kaartje getikt? Dan niets meer zeggen.
            hoofd.post { if (nummer == opdrachtNummer && fase == Fase.DENKT) zeg(opdracht, antwoord) }
        }
        // Lang wachten? Laat merken dat er nog iets gebeurt.
        hoofd.postDelayed({
            if (nummer == opdrachtNummer && fase == Fase.DENKT) piep?.startTone(ToneGenerator.TONE_PROP_ACK, 80)
        }, 6000)
    }

    private fun zeg(opdracht: String, antwoord: String) {
        if (fase == Fase.UIT) return
        Status.meld("Jij: $opdracht\nSloppie: $antwoord")
        if (instellingen.zwevendVenster) zwevend.toon("Sloppie", antwoord)
        fase = Fase.PRAAT
        herkenner?.cancel()
        val vervolg = if (antwoord.trimEnd().endsWith("?") || instellingen.doorpraten) "vraag" else "klaar"
        stem.zeg(antwoord, vervolg)
    }

    private fun naPraten(id: String?) {
        if (fase == Fase.UIT || fase == Fase.GEDEMPT) return
        if (id == "bericht_gedempt") { fase = Fase.GEDEMPT; zwevend.verberg(); return }
        if (id == "bericht") {
            fase = Fase.WACHT_OP_WEKWOORD
            hoofd.postDelayed({ if (fase == Fase.WACHT_OP_WEKWOORD && alarm == null) zwevend.verberg() }, 6000)
            luister(300); return
        }
        if (id == "alarm") { if (fase == Fase.PRAAT) fase = Fase.WACHT_OP_WEKWOORD; luister(300); return }
        if (fase != Fase.PRAAT) return
        // Stelde Sloppie een vraag (of staat doorpraten aan)? Dan meteen luisteren, zonder wekwoord.
        fase = if (id == "vraag") Fase.WACHT_OP_OPDRACHT else Fase.WACHT_OP_WEKWOORD
        if (fase == Fase.WACHT_OP_OPDRACHT) {
            piep?.startTone(ToneGenerator.TONE_PROP_BEEP, 80)
            if (instellingen.zwevendVenster) zwevend.toon("Ik luister…")
        } else {
            hoofd.postDelayed({ if (fase == Fase.WACHT_OP_WEKWOORD && alarm == null) zwevend.verberg() }, 5000)
        }
        luister(300)
    }

    /** "Stop": praten, alarm en lopende vraag afbreken. */
    private fun stopAlles(stilletjes: Boolean) {
        opdrachtNummer++
        stem.stil()
        stopAlarm()
        zwevend.verberg()
        if (!stilletjes) piep?.startTone(ToneGenerator.TONE_PROP_NACK, 80)
        if (fase != Fase.UIT && fase != Fase.GEDEMPT) {
            fase = Fase.WACHT_OP_WEKWOORD
            luister(300)
        }
    }

    private fun zetGedempt(uit: Boolean) {
        instellingen.gedempt = uit
        if (uit) {
            fase = Fase.GEDEMPT
            hoofd.removeCallbacks(startLuisteren)
            herkenner?.destroy(); herkenner = null
            demper.herstel()
            stem.stil()
            zwevend.verberg()
            Status.meld("Microfoon staat uit. Tik op \"Microfoon aan\" in de melding.")
        } else {
            fase = Fase.WACHT_OP_WEKWOORD
            luister(200)
        }
        werkMelding()
    }

    // ---------- Timers, wekkers en herinneringen ----------

    // ---------- Berichten van buitenaf (to-do-lijst in Home Assistant) ----------

    private var berichtenPauzeTot = 0L

    /** Draait elke 4 seconden op een eigen draad: nieuwe items van de lijst ophalen en wegstrepen. */
    private fun haalBerichten() {
        val lijst = instellingen.berichtenlijst
        if (lijst.isBlank() || System.currentTimeMillis() < berichtenPauzeTot) return
        try {
            for (b in ha.berichten(lijst)) {
                // Eerst weghalen, dan pas uitspreken: zo wordt niets twee keer gezegd.
                ha.verwijderBericht(lijst, b.uid)
                teZeggen += b.tekst
            }
        } catch (e: Exception) {
            // Lijst bestaat (nog) niet of Home Assistant is even weg: een minuut wachten.
            Log.i(TAG, "Berichtenlijst $lijst niet bereikbaar: ${e.message}")
            berichtenPauzeTot = System.currentTimeMillis() + 60_000
        }
    }

    /** Spreekt een wachtend bericht uit zodra Sloppie niet bezig is. */
    private fun zegWachtendBericht() {
        if (teZeggen.isEmpty() || alarm != null) return
        if (fase != Fase.WACHT_OP_WEKWOORD && fase != Fase.GEDEMPT) return
        val tekst = teZeggen.poll() ?: return
        val wasGedempt = fase == Fase.GEDEMPT
        Status.meld("📨 Bericht: $tekst")
        if (instellingen.zwevendVenster) zwevend.toon("📨 Bericht", tekst)
        herkenner?.cancel()
        piep?.startTone(ToneGenerator.TONE_PROP_ACK, 150)
        fase = Fase.PRAAT
        hoofd.postDelayed({ stem.zeg(tekst, if (wasGedempt) "bericht_gedempt" else "bericht") }, 350)
    }

    private val klokTik = object : Runnable {
        override fun run() {
            zegWachtendBericht()
            wekker.verlopen().forEach { gaAf(it) }
            hoofd.postDelayed(this, 1000)
        }
    }

    private fun gaAf(k: Wekker.Klok) {
        val tekst = when (k.soort) {
            Wekker.Soort.TIMER -> "Je timer ${k.naam.ifBlank { "van ${Wekker.duurTekst(k.duurSec)}" }} is klaar."
            Wekker.Soort.WEKKER -> "Het is ${Lokaal.tijdUitgesproken(LocalDateTime.now().hour, LocalDateTime.now().minute)}. " +
                (k.naam.ifBlank { "Je wekker gaat." })
            Wekker.Soort.HERINNERING -> "Herinnering: ${k.naam}"
        }
        Status.meld("⏰ $tekst")
        if (instellingen.zwevendVenster) zwevend.toon("⏰ Tik of zeg \"stop\"", tekst)
        if (k.soort == Wekker.Soort.HERINNERING) {
            // Herinneringen worden twee keer uitgesproken, zonder alarmgeluid.
            fase = Fase.PRAAT
            herkenner?.cancel()
            stem.zeg("$tekst. Nogmaals: ${k.naam}.", "alarm")
            return
        }
        alarmTekst = tekst
        startAlarm()
    }

    private fun startAlarm() {
        if (alarm == null) {
            val uri = RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            alarm = RingtoneManager.getRingtone(this, uri)?.apply {
                audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
                isLooping = true
                play()
            }
        }
        // Tussendoor de tekst uitspreken; na 3 minuten stopt het alarm vanzelf.
        hoofd.postDelayed(alarmHerhaal, 4000)
        hoofd.postDelayed(alarmTimeout, 3 * 60_000)
        if (fase != Fase.GEDEMPT && fase != Fase.UIT) { fase = Fase.WACHT_OP_WEKWOORD; luister(200) }
    }

    private val alarmHerhaal = object : Runnable {
        override fun run() {
            val a = alarm ?: return
            a.volume = 0.3f
            alarmTekst?.let { stem.zeg(it, "alarm") }
            hoofd.postDelayed({ alarm?.volume = 1f }, 3500)
            hoofd.postDelayed(this, 15_000)
        }
    }

    private val alarmTimeout = Runnable { stopAlarm() }

    private fun stopAlarm() {
        hoofd.removeCallbacks(alarmHerhaal)
        hoofd.removeCallbacks(alarmTimeout)
        alarm?.stop()
        alarm = null
        alarmTekst = null
    }

    // ClaudeBrein.Apparaat (wordt vanaf de werkdraad aangeroepen)

    override fun timer(seconden: Long, naam: String): String {
        if (seconden <= 0) return "Fout: duur moet positief zijn"
        wekker.zet(Wekker.Soort.TIMER, naam, System.currentTimeMillis() + seconden * 1000, seconden)
        return "Timer ${naam.ifBlank { "" }} gezet voor ${Wekker.duurTekst(seconden)}."
    }

    override fun wekker(wanneer: LocalDateTime, naam: String, herinnering: Boolean): String {
        val ms = wanneer.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        if (ms < System.currentTimeMillis()) return "Fout: dat tijdstip is al voorbij (${wanneer})."
        val soort = if (herinnering) Wekker.Soort.HERINNERING else Wekker.Soort.WEKKER
        wekker.zet(soort, naam, ms)
        val tijd = wanneer.format(DateTimeFormatter.ofPattern("EEEE d MMMM 'om' HH:mm", Locale("nl", "NL")))
        return "${if (herinnering) "Herinnering" else "Wekker"} gezet op $tijd."
    }

    override fun overzicht(): String = wekker.overzicht()

    override fun schrap(naam: String?, soort: String?): String {
        val s = soort?.let { runCatching { Wekker.Soort.valueOf(it.uppercase()) }.getOrNull() }
        val aantal = wekker.schrap(naam, s)
        hoofd.post { stopAlarm() }
        return if (aantal == 0) "Niets gevonden om te stoppen." else "$aantal gestopt."
    }

    override fun stem(volume: Int?, snelheid: Float?): String {
        volume?.let { instellingen.spraakvolume = it }
        snelheid?.let { instellingen.spreeksnelheid = it }
        hoofd.post { stem.pasToe() }
        return "Stem aangepast: volume ${instellingen.spraakvolume}, snelheid ${instellingen.spreeksnelheid}."
    }

    // ---------- Melding ----------

    private fun melding(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(KANAAL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(KANAAL, "Sloppie luistert", NotificationManager.IMPORTANCE_LOW)
                    .apply { description = "Laat zien dat Sloppie op de achtergrond luistert" }
            )
        }
        fun actie(code: Int, actie: String) = PendingIntent.getService(
            this, code, Intent(this, LuisterService::class.java).setAction(actie), PendingIntent.FLAG_IMMUTABLE,
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val gedempt = instellingen.gedempt
        return Notification.Builder(this, KANAAL)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("Sloppie")
            .setContentText(if (gedempt) "Microfoon staat uit" else "Luistert naar \"Hé ${naam()}\"")
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, if (gedempt) "Microfoon aan" else "Microfoon uit", actie(2, ACTIE_DEMP)).build())
            .addAction(Notification.Action.Builder(null, "Stil", actie(3, ACTIE_STIL)).build())
            .addAction(Notification.Action.Builder(null, "Afsluiten", actie(1, ACTIE_STOP)).build())
            .build()
    }

    private fun werkMelding() {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATIE_ID, melding())
    }

    companion object {
        private const val TAG = "Sloppie"
        private const val KANAAL = "luisteren"
        private const val NOTIFICATIE_ID = 1
        const val ACTIE_STOP = "nl.sloppie.STOP"
        const val ACTIE_TEST = "nl.sloppie.TEST"
        const val ACTIE_DEMP = "nl.sloppie.DEMP"
        const val ACTIE_STIL = "nl.sloppie.STIL"
        const val ACTIE_STEM = "nl.sloppie.STEM"
    }
}
