package app.radiograb.android

import org.junit.Assert.assertEquals
import org.junit.Test

/** Fortsetzen statt von vorn — die Grenzen sind die eigentliche Logik. */
class ResumePolicyTest {

    @Test
    fun `kurz gehoert - von vorn`() {
        assertEquals(0L, ResumePolicy.resumeAt(0))
        assertEquals(0L, ResumePolicy.resumeAt(29_999))
        assertEquals(30_000L, ResumePolicy.resumeAt(30_000))
    }

    @Test
    fun `fast am ende - von vorn`() {
        val duration = 3_600_000L
        assertEquals(0L, ResumePolicy.resumeAt(duration - 10_000, duration))
        assertEquals(duration - 60_000, ResumePolicy.resumeAt(duration - 60_000, duration))
    }

    @Test
    fun `unbekannte laenge - nur Untergrenze`() {
        assertEquals(120_000L, ResumePolicy.resumeAt(120_000, 0))
    }

    @Test
    fun `Zeitcode`() {
        assertEquals("0:00", ResumePolicy.timecode(0))
        assertEquals("0:45", ResumePolicy.timecode(45_000))
        assertEquals("12:30", ResumePolicy.timecode(750_000))
        assertEquals("1:02:30", ResumePolicy.timecode(3_750_000))
    }
}
