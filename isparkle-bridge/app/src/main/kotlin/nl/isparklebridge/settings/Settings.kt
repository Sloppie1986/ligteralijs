@file:Suppress("DEPRECATION") // EncryptedSharedPreferences is verouderd maar gevraagd en werkt prima
package nl.isparklebridge.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import nl.isparklebridge.core.control.ControllerConfig
import nl.isparklebridge.core.control.DesiredState
import nl.isparklebridge.core.control.DesiredStore
import nl.isparklebridge.core.control.HeartbeatMode
import nl.isparklebridge.core.protocol.Commands
import nl.isparklebridge.core.protocol.Effect
import nl.isparklebridge.core.protocol.LightColor
import nl.isparklebridge.core.protocol.LightSetting
import java.security.SecureRandom

/**
 * Instellingen. Gewone waarden in normale SharedPreferences; het MQTT-wachtwoord
 * en de HTTP-sleutel in EncryptedSharedPreferences (sleutel in de Android Keystore).
 */
class Settings(context: Context) : DesiredStore {
    private val app = context.applicationContext
    private val prefs: SharedPreferences = app.getSharedPreferences("instellingen", Context.MODE_PRIVATE)
    private val state: SharedPreferences = app.getSharedPreferences("toestand", Context.MODE_PRIVATE)
    private val secrets: SharedPreferences = openSecrets()

    /** Wordt gezet als de versleutelde opslag opnieuw aangemaakt moest worden. */
    var secretsResetReason: String? = null
        private set

    private fun openSecrets(): SharedPreferences {
        fun create(): SharedPreferences {
            val key = MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            return EncryptedSharedPreferences.create(
                app, "geheimen", key,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        }
        return try {
            create()
        } catch (e: Exception) {
            // Bekend probleem: na herstel van een back-up of keystore-reset is het bestand onleesbaar.
            secretsResetReason = "Versleutelde instellingen waren onleesbaar en zijn gewist (${e.javaClass.simpleName}); vul wachtwoord/sleutel opnieuw in."
            app.deleteSharedPreferences("geheimen")
            create()
        }
    }

    // ------------------------------------------------------------- MQTT
    var mqttEnabled by bool("mqtt_aan", false)
    var mqttHost by str("mqtt_host", "")
    var mqttPort by int("mqtt_poort", 1883)
    var mqttUser by str("mqtt_gebruiker", "")
    var mqttTls by bool("mqtt_tls", false)
    var topicPrefix by str("topic_prefix", "isparkle")
    var discoveryPrefix by str("discovery_prefix", "homeassistant")
    var mqttPassword: String
        get() = secrets.getString("mqtt_wachtwoord", "") ?: ""
        set(v) = secrets.edit().putString("mqtt_wachtwoord", v).apply()

    // ------------------------------------------------------------- Bluetooth/gedrag
    var offCommandsText by str("uit_commando", Commands.POWER_OFF)
    var heartbeatMinutes by int("heartbeat_minuten", 5)
    var heartbeatMode by str("heartbeat_soort", HeartbeatMode.KLOK.name)
    var syncClockOnConnect by bool("klok_bij_verbinden", true)
    var resendOnReconnect by bool("opnieuw_sturen", true)
    var autostart by bool("autostart", true)
    var deviceAddress: String?
        get() = prefs.getString("apparaat_adres", null)
        set(v) = prefs.edit().putString("apparaat_adres", v).apply()

    // ------------------------------------------------------------- HTTP
    var httpEnabled by bool("http_aan", false)
    var httpPort by int("http_poort", 8765)
    var httpKey: String
        get() = secrets.getString("http_sleutel", "") ?: ""
        set(v) = secrets.edit().putString("http_sleutel", v).apply()

    /** Vaste, willekeurige id voor MQTT-client en HA-unique_id's. */
    val nodeId: String
        get() {
            prefs.getString("node_id", null)?.let { return it }
            val bytes = ByteArray(3).also { SecureRandom().nextBytes(it) }
            val id = "isparkle_bridge_" + bytes.joinToString("") { "%02x".format(it) }
            prefs.edit().putString("node_id", id).apply()
            return id
        }

    var setupDone by bool("eerste_start_klaar", false)

    fun controllerConfig(): ControllerConfig = ControllerConfig(
        offCommands = runCatching { Commands.parseList(offCommandsText) }.getOrNull()?.ifEmpty { null }
            ?: listOf(Commands.POWER_OFF),
        heartbeatMinutes = heartbeatMinutes.coerceIn(0, 1440),
        heartbeatMode = runCatching { HeartbeatMode.valueOf(heartbeatMode) }.getOrDefault(HeartbeatMode.KLOK),
        syncClockOnConnect = syncClockOnConnect,
        resendOnReconnect = resendOnReconnect,
    )

    // ------------------------------------------------------------- gewenste toestand
    override fun load(): DesiredState? {
        if (!state.contains("aan")) return null
        return runCatching {
            DesiredState(
                on = state.getBoolean("aan", false),
                setting = LightSetting(
                    brightness = LightSetting.roundBrightness(state.getInt("helderheid", 100)),
                    color = LightColor.valueOf(state.getString("kleur", LightColor.WARM_WIT.name)!!),
                    effect = Effect.valueOf(state.getString("effect", Effect.VAST.name)!!),
                ),
            )
        }.getOrNull()
    }

    override fun save(state: DesiredState) {
        this.state.edit()
            .putBoolean("aan", state.on)
            .putInt("helderheid", state.setting.brightness)
            .putString("kleur", state.setting.color.name)
            .putString("effect", state.setting.effect.name)
            .apply()
    }

    // ------------------------------------------------------------- helpers
    private fun bool(key: String, def: Boolean) = Pref({ prefs.getBoolean(key, def) }, { prefs.edit().putBoolean(key, it).apply() })
    private fun int(key: String, def: Int) = Pref({ prefs.getInt(key, def) }, { prefs.edit().putInt(key, it).apply() })
    private fun str(key: String, def: String) = Pref({ prefs.getString(key, def) ?: def }, { prefs.edit().putString(key, it).apply() })

    class Pref<T>(private val get: () -> T, private val set: (T) -> Unit) {
        operator fun getValue(thisRef: Any?, p: kotlin.reflect.KProperty<*>): T = get()
        operator fun setValue(thisRef: Any?, p: kotlin.reflect.KProperty<*>, value: T) = set(value)
    }
}
