package nl.isparklebridge.core.protocol

import java.time.LocalDateTime
import java.time.LocalTime
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/** Kleurmodus van de lampjes. [code] is de tweecijferige code in een PT-frame. */
enum class LightColor(val code: String, val label: String, val id: String) {
    WARM_WIT("11", "Warm wit", "warm"),
    MEERKLEURIG("10", "Meerkleurig", "multi");

    fun other(): LightColor = if (this == WARM_WIT) MEERKLEURIG else WARM_WIT

    companion object {
        fun parse(text: String?): LightColor? {
            val t = text?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.label.lowercase() == t || it.id == t || it.name.lowercase() == t }
                ?: when (t) {
                    "white", "wit", "warmwit" -> WARM_WIT
                    "meer", "kleur", "multicolor", "meerkleur" -> MEERKLEURIG
                    else -> null
                }
        }
    }
}

/**
 * Lichteffecten. De framewaarden staan in [Commands.light] en volgen de
 * protocolbeschrijving van de onafhankelijke iSparkle-remote (snelheid 1).
 */
enum class Effect(val label: String, val id: String) {
    VAST("Vast", "vast"),
    KNIPPEREN("Knipperen", "knipperen"),
    STROBO("Strobo", "strobo"),
    PULS("Puls", "puls"),
    AFWISSELEND("Afwisselend", "afwisselend"),
    TWINKELEN("Twinkelen", "twinkelen");

    companion object {
        fun parse(text: String?): Effect? {
            val t = text?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.label.lowercase() == t || it.id == t || it.name.lowercase() == t }
                ?: when (t) {
                    "steady" -> VAST
                    "blink" -> KNIPPEREN
                    "strobe" -> STROBO
                    "pulse" -> PULS
                    "alternate" -> AFWISSELEND
                    "sparkle" -> TWINKELEN
                    else -> null
                }
        }
    }
}

/** Eén lichtinstelling: helderheid 10..100 in stappen van 10, kleur en effect. */
data class LightSetting(
    val brightness: Int = 100,
    val color: LightColor = LightColor.WARM_WIT,
    val effect: Effect = Effect.VAST,
) {
    init {
        require(brightness in 10..100 && brightness % 10 == 0) {
            "Helderheid moet 10..100 zijn in stappen van 10 (was $brightness)"
        }
    }

    val level: Int get() = brightness / 10

    fun describe(): String = "${color.label}, $brightness%, ${effect.label.lowercase()}"

    companion object {
        /** Rondt een willekeurig percentage af naar 10..100 in stappen van 10. */
        fun roundBrightness(percent: Int): Int = (((percent + 5) / 10) * 10).coerceIn(10, 100)
    }
}

class InvalidCommandException(message: String) : IllegalArgumentException(message)

/**
 * Bouwt de ASCII-commando's (zonder volgnummer). Het volgnummer wordt pas bij
 * het versturen toegevoegd door [ProtocolSession].
 */
object Commands {
    const val POWER_ON = "PW1"
    /** Uit-commando zoals de referentie-app het gebruikt. Instelbaar in de app. */
    const val POWER_OFF = "PW0"
    const val END_OF_PATTERN = "PT0000000000000"

    /** Standaard-ATT-MTU (23) geeft 20 bytes; 2 daarvan zijn het volgnummer. */
    const val MAX_FRAME_BYTES = 20
    const val MAX_COMMAND_LENGTH = MAX_FRAME_BYTES - 2

    const val TIMER_SLOT1_OFF = "SP200000000"
    const val TIMER_SLOT2_OFF = "SP400000000"

    private fun two(n: Int): String = n.toString().padStart(2, '0')

    /** Tijdsduur in ticks: afgerond, begrensd op 0..999, drie cijfers. */
    private fun ticks(v: Double): String =
        min(999L, max(0L, v.roundToLong())).toString().padStart(3, '0')

    /**
     * Eén PT-frame: "PT" + kleurcode + fadecijfer + a(2) + t(3) + b(2) + u(3).
     * a en b zijn helderheidsniveaus, t en u tijdsduren in ticks.
     */
    fun frame(color: LightColor, fade: Boolean, a: Int, t: Double, b: Int, u: Double): String {
        require(a in 0..99 && b in 0..99) { "Niveau buiten bereik" }
        return "PT" + color.code + (if (fade) "2" else "1") + two(a) + ticks(t) + two(b) + ticks(u)
    }

    /** Volledige reeks voor een lichtinstelling: PW1, frames, PT0000000000000. */
    fun light(setting: LightSetting, speed: Double = 1.0): List<String> {
        require(speed == 0.5 || speed == 1.0 || speed == 2.0) { "Snelheid moet 0,5, 1 of 2 zijn" }
        val c = setting.color
        val level = setting.level
        fun timed(col: LightColor, a: Int, t: Int, b: Int, u: Int) =
            frame(col, false, a, t / speed, b, u / speed)

        val frames = when (setting.effect) {
            Effect.VAST -> listOf(frame(c, false, level, 0.0, level, 0.0))
            Effect.PULS -> listOf(frame(c, true, 0, 50 / speed, 0, 50 / speed))
            Effect.AFWISSELEND -> listOf(c, c.other()).map { timed(it, level, 12, level, 12) }
            Effect.KNIPPEREN -> listOf(timed(c, level, 12, 0, 12))
            Effect.STROBO -> listOf(timed(c, level, 4, 0, 8))
            Effect.TWINKELEN -> listOf(
                timed(c, level, 4, 2, 11),
                timed(c.other(), level, 6, 1, 18),
                timed(c, level, 5, 2, 9),
            )
        }
        return listOf(POWER_ON) + frames + END_OF_PATTERN
    }

    /** Klok: "TM1" + jjjj + mm + dd + uu + mm + ss. */
    fun clock(now: LocalDateTime): String =
        "TM1" + now.year.toString().padStart(4, '0') +
            listOf(now.monthValue, now.dayOfMonth, now.hour, now.minute, now.second).joinToString("") { two(it) }

    /** Timer: slot 1 → "SP1"+HHMM+HHMM, slot 2 → "SP3"+…; null wist het slot. */
    fun timer(slot: Int, start: LocalTime?, end: LocalTime?): String {
        require(slot == 1 || slot == 2) { "Slot moet 1 of 2 zijn" }
        if (start == null || end == null) return if (slot == 1) TIMER_SLOT1_OFF else TIMER_SLOT2_OFF
        require(start.hour * 60 + start.minute != end.hour * 60 + end.minute) { "Begin- en eindtijd gelijk" }
        fun hhmm(t: LocalTime) = two(t.hour) + two(t.minute)
        return "SP" + (if (slot == 1) "1" else "3") + hhmm(start) + hhmm(end)
    }

    /** Controleert of een commando verstuurd kan worden (ASCII, niet te lang). */
    fun validate(command: String) {
        if (command.isEmpty()) throw InvalidCommandException("Leeg commando")
        if (command.length > MAX_COMMAND_LENGTH) {
            throw InvalidCommandException(
                "Commando te lang (${command.length} tekens, max $MAX_COMMAND_LENGTH zonder volgnummer)",
            )
        }
        val bad = command.firstOrNull { it.code !in 0x21..0x7E }
        if (bad != null) throw InvalidCommandException("Ongeldig teken '${bad}' (alleen ASCII zonder spaties)")
    }

    /**
     * Leest een lijst commando's uit tekst (gescheiden door ';', ',' of regeleinden).
     * Wordt gebruikt voor het instelbare uit-commando en het diagnoseveld.
     */
    fun parseList(text: String): List<String> {
        val list = text.split(';', ',', '\n', '\r').map { it.trim() }.filter { it.isNotEmpty() }
        list.forEach { validate(it) }
        return list
    }
}
