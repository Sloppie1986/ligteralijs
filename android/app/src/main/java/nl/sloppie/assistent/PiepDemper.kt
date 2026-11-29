package nl.sloppie.assistent

import android.content.Context
import android.media.AudioManager

/**
 * De spraakherkenning van Google speelt bij elke start en stop een korte piep via het
 * meldingsvolume, en Sloppie start hem om de paar seconden opnieuw. Zolang Sloppie luistert,
 * zetten we daarom het meldings- en systeemgeluid stil, en zetten we het daarna terug.
 * Sloppie zelf praat via het mediavolume en alarmen via het alarmvolume; die blijven hoorbaar.
 *
 * Of wij het hebben stilgezet wordt bewaard, zodat het ook na een crash weer wordt teruggezet.
 */
class PiepDemper(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val prefs = context.getSharedPreferences("sloppie_demper", Context.MODE_PRIVATE)

    private val stromen = listOf(AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_SYSTEM)

    fun demp() {
        val gedempt = prefs.getStringSet("door_ons", emptySet())!!.toMutableSet()
        for (s in stromen) {
            if (s.toString() in gedempt || audio.isStreamMute(s)) continue   // al stil: niet aankomen
            // Kan een SecurityException geven als het "Niet storen" zou veranderen; dan laten we het.
            if (runCatching { audio.adjustStreamVolume(s, AudioManager.ADJUST_MUTE, 0) }.isSuccess) gedempt += s.toString()
        }
        prefs.edit().putStringSet("door_ons", gedempt).apply()
    }

    fun herstel() {
        val gedempt = prefs.getStringSet("door_ons", emptySet())!!
        for (s in gedempt) {
            runCatching { audio.adjustStreamVolume(s.toInt(), AudioManager.ADJUST_UNMUTE, 0) }
        }
        prefs.edit().remove("door_ons").apply()
    }
}
