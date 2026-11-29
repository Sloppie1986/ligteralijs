package nl.isparklebridge.core

import nl.isparklebridge.core.protocol.Commands
import nl.isparklebridge.core.protocol.Effect
import nl.isparklebridge.core.protocol.InvalidCommandException
import nl.isparklebridge.core.protocol.LightColor
import nl.isparklebridge.core.protocol.LightSetting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.LocalDateTime
import java.time.LocalTime

class CommandsTest {
    private fun light(b: Int, c: LightColor, e: Effect) = Commands.light(LightSetting(b, c, e))

    @Test fun steadyWarmWhite100() {
        assertEquals(listOf("PW1", "PT1111000010000", "PT0000000000000"), light(100, LightColor.WARM_WIT, Effect.VAST))
    }

    @Test fun steadyMulti30() {
        assertEquals(listOf("PW1", "PT1010300003000", "PT0000000000000"), light(30, LightColor.MEERKLEURIG, Effect.VAST))
    }

    @Test fun blinkIs12OnThen12Off() {
        assertEquals("PT1110501200012", light(50, LightColor.WARM_WIT, Effect.KNIPPEREN)[1])
    }

    @Test fun strobeIs4OnThen8Off() {
        assertEquals("PT1111000400008", light(100, LightColor.WARM_WIT, Effect.STROBO)[1])
    }

    @Test fun pulseIsFadeFrameWithLevelZeroAnd50Ticks() {
        assertEquals("PT1120005000050", light(80, LightColor.WARM_WIT, Effect.PULS)[1])
    }

    @Test fun alternateUsesBothColours() {
        assertEquals(
            listOf("PW1", "PT1110701207012", "PT1010701207012", "PT0000000000000"),
            light(70, LightColor.WARM_WIT, Effect.AFWISSELEND),
        )
    }

    @Test fun sparkleHasThreeFrames() {
        assertEquals(
            listOf("PW1", "PT1010400402011", "PT1110400601018", "PT1010400502009", "PT0000000000000"),
            light(40, LightColor.MEERKLEURIG, Effect.TWINKELEN),
        )
    }

    @Test fun speedScalesTicks() {
        assertEquals("PT1110102400024", Commands.light(LightSetting(10, LightColor.WARM_WIT, Effect.KNIPPEREN), speed = 0.5)[1])
        assertEquals("PT1120002500025", Commands.light(LightSetting(10, LightColor.WARM_WIT, Effect.PULS), speed = 2.0)[1])
    }

    @Test fun framesFitInMtu() {
        for (c in LightColor.entries) for (e in Effect.entries) for (b in 10..100 step 10) {
            Commands.light(LightSetting(b, c, e)).forEach { Commands.validate(it) }
        }
        Commands.validate(Commands.clock(LocalDateTime.of(2026, 12, 24, 23, 59, 58)))
    }

    @Test fun ticksAreClampedAndRounded() {
        assertEquals("PT1110199910000", Commands.frame(LightColor.WARM_WIT, false, 1, 5000.0, 10, -3.0))
        assertEquals("PT1110100310002", Commands.frame(LightColor.WARM_WIT, false, 1, 2.5, 10, 2.4))
    }

    @Test fun brightnessMustBeStepOfTen() {
        assertThrows(IllegalArgumentException::class.java) { LightSetting(55) }
        assertThrows(IllegalArgumentException::class.java) { LightSetting(0) }
        assertEquals(60, LightSetting.roundBrightness(55))
        assertEquals(10, LightSetting.roundBrightness(1))
        assertEquals(100, LightSetting.roundBrightness(140))
    }

    @Test fun clockCommand() {
        assertEquals("TM120261205070908", Commands.clock(LocalDateTime.of(2026, 12, 5, 7, 9, 8)))
    }

    @Test fun timerCommands() {
        assertEquals("SP116002200", Commands.timer(1, LocalTime.of(16, 0), LocalTime.of(22, 0)))
        assertEquals("SP306000800", Commands.timer(2, LocalTime.of(6, 0), LocalTime.of(8, 0)))
        assertEquals("SP200000000", Commands.timer(1, null, null))
        assertEquals("SP400000000", Commands.timer(2, null, null))
    }

    @Test fun parseListAndValidation() {
        assertEquals(listOf("PW0"), Commands.parseList(" PW0 "))
        assertEquals(listOf("PW1", "PT1110000000000", "PT0000000000000"), Commands.parseList("PW1; PT1110000000000;PT0000000000000"))
        assertThrows(InvalidCommandException::class.java) { Commands.parseList("PW 0") }
        assertThrows(InvalidCommandException::class.java) { Commands.parseList("1234567890123456789") }
        assertThrows(InvalidCommandException::class.java) { Commands.validate("PWé") }
    }
}
