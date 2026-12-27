package app.radiograb.android

import app.radiograb.capture.StationRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Playlist-Erkennung und -Auswertung vor dem Aufnehmen — reine Logik, ohne Netz. */
class StreamResolverTest {

    @Test
    fun `Direkte Stream-Adressen werden nicht angefasst`() {
        assertFalse(StreamResolver.shouldInspect("http://stream.example/jazz.mp3"))
        assertFalse(StreamResolver.shouldInspect("https://ice.example:8000/live"))
        assertFalse("Seite ohne Pfad", StreamResolver.shouldInspect("http://example.com"))
        assertTrue("pls", StreamResolver.shouldInspect("http://example/listen.pls"))
        assertTrue("m3u", StreamResolver.shouldInspect("http://example/radio.m3u"))
        assertTrue("xspf", StreamResolver.shouldInspect("http://example/list.xspf"))
        assertTrue("Query stört nicht", StreamResolver.shouldInspect("http://example/listen.pls?token=abc"))
    }

    @Test
    fun `PLS wird zur Stream-URL aufgeloest`() {
        val body = "[playlist]\nFile1=http://stream.example/jazz\nTitle1=Jazz\nNumberOfEntries=1\n"
        val outcome = StreamResolver.interpret(body.toByteArray(), "http://example/listen.pls")
        assertTrue(outcome is StreamResolver.Outcome.Ready)
        val ready = outcome as StreamResolver.Outcome.Ready
        assertEquals("http://stream.example/jazz", ready.station.streamUrl)
    }

    @Test
    fun `HLS wird abgelehnt statt still aufgenommen`() {
        val body = "#EXTM3U\n#EXT-X-VERSION:3\nhttp://x/seg.m3u8\n"
        val outcome = StreamResolver.interpret(body.toByteArray(), "http://example/live.m3u8")
        assertTrue(outcome is StreamResolver.Outcome.Unsupported)
    }

    @Test
    fun `Bare URL in einer Liste wird uebernommen`() {
        val outcome = StreamResolver.interpret(
            "http://stream.example/only\n".toByteArray(),
            "http://example/listen.pls",
        )
        assertEquals(
            "http://stream.example/only",
            (outcome as StreamResolver.Outcome.Ready).station.streamUrl,
        )
    }

    @Test
    fun `Nicht-Playlist liefert dieselbe Adresse`() {
        val station = StationRef("id", "Name", "http://example/x.pls")
        val outcome = StreamResolver.interpret(ByteArray(0), station.streamUrl)
        assertEquals(station.streamUrl, (outcome as StreamResolver.Outcome.Ready).station.streamUrl)
    }
}
