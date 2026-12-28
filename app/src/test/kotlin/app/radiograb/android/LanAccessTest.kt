package app.radiograb.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Der Code für den LAN-Zugriffsschutz — Länge, Zeichenvorrat, Zufall. */
class LanAccessTest {

    @Test
    fun `Code hat die zugesagte Laenge und nur eindeutige Zeichen`() {
        val token = LanAccess.newToken(Random(1))
        assertEquals(LanAccess.LENGTH, token.length)
        assertTrue("nur Zeichen aus dem Vorrat: $token", token.all { it in LanAccess.ALPHABET })
        // Verwechslungsfrei: kein l/i/o/0/1.
        assertFalse(token.any { it in "lio01" })
    }

    @Test
    fun `fester Zufall ergibt reproduzierbaren Code, anderer Zufall einen anderen`() {
        assertEquals(LanAccess.newToken(Random(7)), LanAccess.newToken(Random(7)))
        assertNotEquals(LanAccess.newToken(Random(7)), LanAccess.newToken(Random(8)))
        // Zwei echte Codes dürfen nicht gleich sein (bei 31^16 praktisch ausgeschlossen).
        assertNotEquals(LanAccess.newToken(), LanAccess.newToken())
    }

    @Test
    fun `Pruefung akzeptiert nur Codes aus dem Vorrat`() {
        assertTrue(LanAccess.isValid(LanAccess.newToken()))
        assertTrue(LanAccess.isValid("abc234"))
        assertFalse("leer ist kein Schutz", LanAccess.isValid(""))
        assertFalse("null", LanAccess.isValid(null))
        assertFalse("Leerzeichen", LanAccess.isValid("abc 234"))
        assertFalse("verbotene Zeichen", LanAccess.isValid("abc0"))
        assertFalse("Großbuchstaben", LanAccess.isValid("ABC234"))
    }
}
