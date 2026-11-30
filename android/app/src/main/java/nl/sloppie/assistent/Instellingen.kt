package nl.sloppie.assistent

import android.content.Context

/** Alles wat je één keer op de tablet invult. Blijft bewaard op het apparaat zelf. */
class Instellingen(context: Context) {
    private val prefs = context.getSharedPreferences("sloppie", Context.MODE_PRIVATE)

    private fun str(k: String, d: String) = prefs.getString(k, d)!!
    private fun zet(k: String, v: String) = prefs.edit().putString(k, v).apply()

    var haUrl: String
        get() = str("ha_url", "http://homeassistant.local:8123")
        set(v) = zet("ha_url", v.trim().trimEnd('/'))

    var haToken: String
        get() = str("ha_token", "")
        set(v) = zet("ha_token", v.trim())

    var claudeSleutel: String
        get() = str("claude_key", "")
        set(v) = zet("claude_key", v.trim())

    /** Het wekwoord zonder "hé"; varianten zoals "sloppy" en "slopie" worden ook herkend. */
    var wekwoord: String
        get() = str("wekwoord", "sloppie")
        set(v) = zet("wekwoord", v.trim().lowercase().ifEmpty { "sloppie" })

    /** Eigen afspraken voor Sloppie, bv. "Als ik goedenacht zeg: alle lampen uit en de deur op slot." */
    var extraInstructies: String
        get() = str("extra", "")
        set(v) = zet("extra", v.trim())

    /** Naam van de gekozen Android-stem; leeg = automatisch de beste Nederlandse stem. */
    var stemNaam: String
        get() = str("stem", "")
        set(v) = zet("stem", v)

    var spreeksnelheid: Float
        get() = prefs.getFloat("snelheid", 1.0f)
        set(v) = prefs.edit().putFloat("snelheid", v.coerceIn(0.5f, 2.0f)).apply()

    var toonhoogte: Float
        get() = prefs.getFloat("toon", 1.0f)
        set(v) = prefs.edit().putFloat("toon", v.coerceIn(0.5f, 2.0f)).apply()

    /** 0..100, hoe hard Sloppie praat (los van het mediavolume van de tablet). */
    var spraakvolume: Int
        get() = prefs.getInt("volume", 100)
        set(v) = prefs.edit().putInt("volume", v.coerceIn(10, 100)).apply()

    /** Na elk antwoord nog even luisteren zonder wekwoord (zoals "doorlopend gesprek"). */
    var doorpraten: Boolean
        get() = prefs.getBoolean("doorpraten", false)
        set(v) = prefs.edit().putBoolean("doorpraten", v).apply()

    /** Een zwevend kaartje boven het dashboard met wat Sloppie hoorde en zegt. */
    var zwevendVenster: Boolean
        get() = prefs.getBoolean("zwevend", true)
        set(v) = prefs.edit().putBoolean("zwevend", v).apply()

    /** De piep van Google bij elke herstart van de spraakherkenning stilzetten (meldingsvolume). */
    var piepjesDempen: Boolean
        get() = prefs.getBoolean("piep_dempen", true)
        set(v) = prefs.edit().putBoolean("piep_dempen", v).apply()

    /** To-do-lijst in Home Assistant waarvan Sloppie elk nieuw item hardop voorleest. Leeg = uit. */
    var berichtenlijst: String
        get() = str("berichtenlijst", "todo.sloppie")
        set(v) = zet("berichtenlijst", v.trim())

    var actief: Boolean
        get() = prefs.getBoolean("actief", false)
        set(v) = prefs.edit().putBoolean("actief", v).apply()

    var gedempt: Boolean
        get() = prefs.getBoolean("gedempt", false)
        set(v) = prefs.edit().putBoolean("gedempt", v).apply()

    /** Opgeslagen timers/wekkers/herinneringen (JSON), zodat ze een herstart overleven. */
    var klokken: String
        get() = str("klokken", "[]")
        set(v) = zet("klokken", v)

    fun compleet() = haUrl.isNotBlank() && haToken.isNotBlank() && claudeSleutel.isNotBlank()
}
