package nl.sloppie.assistent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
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
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Draait op de achtergrond (voorgrondservice met microfoon), ook als het dashboard voorin
 * staat of het scherm uit is. Luistert continu naar "Hé Sloppie", stuurt de opdracht naar
 * Claude en spreekt het antwoord uit.
 */
class LuisterService : Service() {

    private enum class Fase { WACHT_OP_WEKWOORD, WACHT_OP_OPDRACHT, DENKT, PRAAT, UIT }

    private val hoofd = Handler(Looper.getMainLooper())
    private val werker = Executors.newSingleThreadExecutor()
    private lateinit var instellingen: Instellingen
    private lateinit var brein: ClaudeBrein
    private var herkenner: SpeechRecognizer? = null
    private var opApparaat = true
    private var tts: TextToSpeech? = null
    private var ttsKlaar = false
    private var piep: ToneGenerator? = null
    private var wakelock: PowerManager.WakeLock? = null
    private var fase = Fase.UIT
    private var foutenOpRij = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instellingen = Instellingen(this)
        brein = ClaudeBrein(instellingen.claudeSleutel, HomeAssistant(instellingen.haUrl, instellingen.haToken))
        piep = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 60) }.getOrNull()
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale("nl", "NL")
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) { hoofd.post { naPraten(id) } }
                    @Deprecated("oud") override fun onError(id: String?) { hoofd.post { naPraten(id) } }
                })
                ttsKlaar = true
            }
        }
        wakelock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sloppie:luisteren")
            .apply { setReferenceCounted(false); acquire() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTIE_STOP) {
            instellingen.actief = false
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(
            NOTIFICATIE_ID, melding("Luistert naar \"Hé ${instellingen.wekwoord.replaceFirstChar { it.uppercase() }}\""),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
        )
        if (intent?.action == ACTIE_TEST) {
            intent.getStringExtra("tekst")?.let { verwerk(it) }
            return START_STICKY
        }
        if (fase == Fase.UIT) {
            fase = Fase.WACHT_OP_WEKWOORD
            luister()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        fase = Fase.UIT
        hoofd.removeCallbacksAndMessages(null)
        herkenner?.destroy()
        tts?.shutdown()
        piep?.release()
        werker.shutdownNow()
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
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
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
        try {
            r.startListening(luisterIntent(fase == Fase.WACHT_OP_OPDRACHT))
            if (fase == Fase.WACHT_OP_WEKWOORD) Status.meld("Luistert naar \"Hé ${instellingen.wekwoord}\"…")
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
        override fun onPartialResults(partialResults: Bundle?) {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onResults(results: Bundle?) {
            foutenOpRij = 0
            val zinnen = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            gehoord(zinnen)
        }

        override fun onError(error: Int) {
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    if (fase == Fase.WACHT_OP_OPDRACHT) {
                        // Niets gehoord na het wekwoord: terug naar wachten.
                        fase = Fase.WACHT_OP_WEKWOORD
                    }
                    luister(50)
                }
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> {
                    // Nederlands taalpakket ontbreekt op het apparaat: downloaden en intussen online herkennen.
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
                    // Bezet, client- of netwerkfout: herkenner opnieuw opbouwen en rustig opnieuw proberen.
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

    private fun gehoord(zinnen: List<String>) {
        if (zinnen.isEmpty()) { luister(50); return }
        when (fase) {
            Fase.WACHT_OP_WEKWOORD -> {
                val opdracht = zinnen.firstNotNullOfOrNull { Wekwoord.opdracht(it, instellingen.wekwoord) }
                when {
                    opdracht == null -> luister(50)
                    opdracht.split(' ').size >= 2 -> verwerk(opdracht)   // "Hé Sloppie, doe de lamp aan"
                    else -> {                                            // alleen "Hé Sloppie"
                        fase = Fase.WACHT_OP_OPDRACHT
                        piep?.startTone(ToneGenerator.TONE_PROP_BEEP, 120)
                        Status.meld("Ja? Zeg maar…")
                        luister(250)
                    }
                }
            }
            Fase.WACHT_OP_OPDRACHT -> {
                // Als iemand toch nog eens "Hé Sloppie …" zegt, dat stukje eraf halen.
                val tekst = zinnen.first()
                verwerk(Wekwoord.opdracht(tekst, instellingen.wekwoord)?.ifBlank { null } ?: tekst)
            }
            else -> Unit
        }
    }

    // ---------- Claude en spreken ----------

    private fun verwerk(opdracht: String) {
        fase = Fase.DENKT
        herkenner?.cancel()
        Status.meld("Jij: $opdracht\nSloppie denkt na…")
        werkMelding("Denkt na: $opdracht")
        werker.execute {
            val antwoord = try {
                brein.vraag(opdracht)
            } catch (e: Exception) {
                Log.e(TAG, "Claude", e)
                "Er ging iets mis: ${e.message ?: "onbekende fout"}"
            }
            hoofd.post { zeg(opdracht, antwoord) }
        }
    }

    private fun zeg(opdracht: String, antwoord: String) {
        if (fase == Fase.UIT) return
        Status.meld("Jij: $opdracht\nSloppie: $antwoord")
        werkMelding("Luistert naar \"Hé ${instellingen.wekwoord}\"")
        fase = Fase.PRAAT
        val vervolg = if (antwoord.trimEnd().endsWith("?")) "vraag" else "klaar"
        if (ttsKlaar) {
            tts?.speak(antwoord, TextToSpeech.QUEUE_FLUSH, null, vervolg)
        } else {
            naPraten(vervolg)
        }
    }

    private fun naPraten(id: String?) {
        if (fase == Fase.UIT) return
        // Stelde Sloppie een vraag? Dan meteen luisteren naar het antwoord, zonder wekwoord.
        fase = if (id == "vraag") Fase.WACHT_OP_OPDRACHT else Fase.WACHT_OP_WEKWOORD
        if (fase == Fase.WACHT_OP_OPDRACHT) Status.meld(Status.laatste + "\n(luistert naar je antwoord)")
        luister(300)
    }

    // ---------- Melding ----------

    private fun melding(tekst: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(KANAAL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(KANAAL, "Sloppie luistert", NotificationManager.IMPORTANCE_LOW)
                    .apply { description = "Laat zien dat Sloppie op de achtergrond luistert" }
            )
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, LuisterService::class.java).setAction(ACTIE_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, KANAAL)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("Sloppie")
            .setContentText(tekst)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    private fun werkMelding(tekst: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATIE_ID, melding(tekst))
    }

    companion object {
        private const val TAG = "Sloppie"
        private const val KANAAL = "luisteren"
        private const val NOTIFICATIE_ID = 1
        const val ACTIE_STOP = "nl.sloppie.STOP"
        const val ACTIE_TEST = "nl.sloppie.TEST"
    }
}
