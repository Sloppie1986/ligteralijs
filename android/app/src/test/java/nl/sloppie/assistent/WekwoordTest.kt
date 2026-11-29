package nl.sloppie.assistent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WekwoordTest {
    private fun o(t: String) = Wekwoord.opdracht(t, "sloppie")

    @Test fun herkentVarianten() {
        assertEquals("doe de keukenlamp aan", o("Hé Sloppie, doe de keukenlamp aan"))
        assertEquals("zet de muziek zachter", o("hey sloppy zet de muziek zachter"))
        assertEquals("hoe warm is het", o("Slopie hoe warm is het?"))
        assertEquals("", o("Hé Sloppie"))
        assertEquals("", o("hee slobbie"))
        assertEquals("stop", o("ja eh hé sloppie stop"))
    }

    @Test fun negeertGewonePraat() {
        assertNull(o("wat eten we vanavond"))
        assertNull(o("die sloppiejas is mooi"))
        assertNull(o(""))
    }

    @Test fun eigenWekwoord() {
        assertEquals("licht aan", Wekwoord.opdracht("Hé Jarvis licht aan", "jarvis"))
    }
}
