package nl.sloppie.assistent

import android.content.Context

/** Alles wat je één keer op de tablet invult. Blijft bewaard op het apparaat zelf. */
class Instellingen(context: Context) {
    private val prefs = context.getSharedPreferences("sloppie", Context.MODE_PRIVATE)

    var haUrl: String
        get() = prefs.getString("ha_url", "http://homeassistant.local:8123")!!
        set(v) = prefs.edit().putString("ha_url", v.trim().trimEnd('/')).apply()

    var haToken: String
        get() = prefs.getString("ha_token", "")!!
        set(v) = prefs.edit().putString("ha_token", v.trim()).apply()

    var claudeSleutel: String
        get() = prefs.getString("claude_key", "")!!
        set(v) = prefs.edit().putString("claude_key", v.trim()).apply()

    /** Het wekwoord zonder "hé"; varianten zoals "sloppy" en "slopie" worden ook herkend. */
    var wekwoord: String
        get() = prefs.getString("wekwoord", "sloppie")!!
        set(v) = prefs.edit().putString("wekwoord", v.trim().lowercase().ifEmpty { "sloppie" }).apply()

    var actief: Boolean
        get() = prefs.getBoolean("actief", false)
        set(v) = prefs.edit().putBoolean("actief", v).apply()

    fun compleet() = haUrl.isNotBlank() && haToken.isNotBlank() && claudeSleutel.isNotBlank()
}
