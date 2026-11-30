package nl.sloppie.assistent

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.util.Locale

/**
 * De stem van Sloppie. Gebruikt de neurale Nederlandse stemmen die op de Pixel zelf staan
 * (Google Spraakservices): natuurlijk klinkend, offline, gratis.
 * Tijdens het praten gaat ander geluid van de tablet zachter (ducking), net als bij andere assistenten.
 */
class Stem(private val context: Context, private val instellingen: Instellingen, private val klaar: (String?) -> Unit) {

    private val audio = context.getSystemService(AudioManager::class.java)
    private var tts: TextToSpeech? = null
    var gereed = false
        private set
    private var wachtrij: Pair<String, String>? = null

    private val attributen = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributen)
        .build()

    init {
        tts = TextToSpeech(context) { status ->
            if (status != TextToSpeech.SUCCESS) return@TextToSpeech
            tts?.setAudioAttributes(attributen)
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) { klaarMet(id) }
                @Deprecated("oud") override fun onError(id: String?) { klaarMet(id) }
                override fun onStop(id: String?, interrupted: Boolean) { klaarMet(id) }
            })
            pasToe()
            gereed = true
            wachtrij?.let { (t, id) -> zeg(t, id) }
            wachtrij = null
        }
    }

    private fun klaarMet(id: String?) {
        audio.abandonAudioFocusRequest(focus)
        klaar(id)
    }

    /** Zet stem, snelheid en toonhoogte uit de instellingen. */
    fun pasToe() {
        val t = tts ?: return
        t.language = Locale("nl", "NL")
        val gekozen = nederlandseStemmen().firstOrNull { it.name == instellingen.stemNaam } ?: besteStem()
        gekozen?.let { t.voice = it }
        t.setSpeechRate(instellingen.spreeksnelheid)
        t.setPitch(instellingen.toonhoogte)
    }

    /** Alle Nederlandse stemmen op het apparaat, beste eerst. */
    fun nederlandseStemmen(): List<Voice> =
        tts?.voices.orEmpty()
            .filter { it.locale.language == "nl" && KEY_NIET_GEINSTALLEERD !in it.features.orEmpty() }
            .sortedWith(
                compareByDescending<Voice> { it.locale.country == "NL" }
                    .thenByDescending { it.quality }
                    .thenBy { it.isNetworkConnectionRequired }   // offline = sneller
                    .thenBy { it.name }
            )

    /** Mijn voorstel: de hoogste kwaliteit Nederlandse (NL) stem die offline werkt. */
    fun besteStem(): Voice? = nederlandseStemmen().firstOrNull()

    fun zeg(tekst: String, id: String) {
        val t = tts
        if (t == null || !gereed) { wachtrij = tekst to id; return }
        audio.requestAudioFocus(focus)
        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, instellingen.spraakvolume / 100f)
        }
        t.speak(tekst, TextToSpeech.QUEUE_FLUSH, params, id)
    }

    fun stil() {
        tts?.stop()
        audio.abandonAudioFocusRequest(focus)
    }

    val praat: Boolean get() = tts?.isSpeaking == true

    fun sluit() {
        stil()
        tts?.shutdown()
        tts = null
    }

    companion object {
        private const val KEY_NIET_GEINSTALLEERD = TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED

        /** Leesbare naam voor in de stemkeuze, bv. "Stem 2 – zeer hoog, offline (nl-nl-x-bmh-local)". */
        fun beschrijf(v: Voice, nr: Int): String {
            val kwaliteit = when {
                v.quality >= Voice.QUALITY_VERY_HIGH -> "zeer hoge kwaliteit"
                v.quality >= Voice.QUALITY_HIGH -> "hoge kwaliteit"
                else -> "normaal"
            }
            val waar = if (v.isNetworkConnectionRequired) "online" else "offline"
            val land = if (v.locale.country == "BE") "Vlaams" else "Nederlands"
            return "Stem $nr – $land, $kwaliteit, $waar (${v.name})"
        }
    }
}
