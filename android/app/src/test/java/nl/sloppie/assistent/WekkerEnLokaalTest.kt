package nl.sloppie.assistent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class WekkerEnLokaalTest {

    @Test fun wekkerGaatAfEnOverleeftHerstart() {
        var opslag = "[]"
        val w = Wekker({ opslag = it }, opslag)
        w.zet(Wekker.Soort.TIMER, "eieren", 1_000, 300)
        w.zet(Wekker.Soort.HERINNERING, "planten water", 5_000)
        assertTrue(w.overzicht(0).contains("eieren"))

        val opnieuw = Wekker({ opslag = it }, opslag)          // na herstart van de app
        assertEquals(listOf("eieren"), opnieuw.verlopen(2_000).map { it.naam })
        assertEquals(emptyList<Wekker.Klok>(), opnieuw.verlopen(2_000))
        assertEquals(1, opnieuw.schrap("plant", null))
        assertEquals("Er lopen geen timers, wekkers of herinneringen.", opnieuw.overzicht(0))
    }

    @Test fun duurUitgesproken() {
        assertEquals("5 minuten", Wekker.duurTekst(300))
        assertEquals("1 uur en 30 minuten", Wekker.duurTekst(5400))
        assertEquals("1 minuut en 5 seconden", Wekker.duurTekst(65))
    }

    @Test fun lokaleOpdrachten() {
        val t = LocalDateTime.of(2026, 11, 30, 14, 25)
        assertEquals(Lokaal.Actie.Stop, Lokaal.herken("Stop!"))
        assertEquals(Lokaal.Actie.Stop, Lokaal.herken("laat maar"))
        assertEquals(Lokaal.Actie.Zeg("Het is 5 voor half drie."), Lokaal.herken("hoe laat is het", t))
        assertEquals(Lokaal.Actie.Zeg("Het is vandaag maandag 30 november."), Lokaal.herken("welke dag is het vandaag", t))
        assertEquals(Lokaal.Actie.MicrofoonUit, Lokaal.herken("stop met luisteren"))
        assertNull(Lokaal.herken("stop de muziek"))
        assertNull(Lokaal.herken("doe het licht aan"))
    }

    @Test fun klokkijken() {
        assertEquals("kwart over drie", Lokaal.tijdUitgesproken(15, 15))
        assertEquals("half acht", Lokaal.tijdUitgesproken(7, 30))
        assertEquals("twaalf uur", Lokaal.tijdUitgesproken(0, 0))
        assertEquals("10 over half twaalf", Lokaal.tijdUitgesproken(23, 40))
        assertEquals("kwart voor een", Lokaal.tijdUitgesproken(12, 45))
    }
}
