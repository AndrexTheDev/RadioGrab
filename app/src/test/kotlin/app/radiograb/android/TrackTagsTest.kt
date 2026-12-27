package app.radiograb.android

import app.radiograb.capture.Id3v23Writer
import app.radiograb.capture.TagMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** `TrackTags` liest genau das zurück, was der Kern in die Datei geschrieben hat. */
class TrackTagsTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `Tag mit Cover und Sendungs-Kennzeichen wird gelesen`() {
        val cover = ByteArray(1_024) { (it % 200).toByte() }
        val tag = Id3v23Writer.buildTag(
            TagMetadata(
                title = "So What",
                artist = "Miles Davis",
                album = "Kind of Blue",
                year = 1959,
                stationName = "Radio Example",
                contentKind = "mix",
                tracklistCount = 7,
            ),
            coverJpeg = cover,
        )
        val file = temp.newFile("track.mp3").apply {
            writeBytes(tag + ByteArray(4_096) { 0x55 })
        }

        val tags = requireNotNull(TrackTags.read(file))
        assertEquals("So What", tags.title)
        assertEquals("Miles Davis", tags.artist)
        assertEquals("Kind of Blue", tags.album)
        assertEquals(1959, tags.year)
        assertEquals("Radio Example", tags.station)
        assertEquals("mix", tags.kind)
        assertTrue("Cover wurde gelesen", tags.cover?.contentEquals(cover) == true)
    }

    @Test
    fun `Datei ohne ID3-Tag ergibt null`() {
        val file = temp.newFile("raw.mp3").apply { writeBytes(ByteArray(1_000) { 0x11 }) }
        assertNull(TrackTags.read(file))
    }

    @Test
    fun `abgeschnittene Datei ist kein Absturz`() {
        val tag = Id3v23Writer.buildTag(TagMetadata(title = "X"), reservedBytes = 4_096)
        val file = temp.newFile("cut.mp3").apply { writeBytes(tag.copyOfRange(0, 40)) }
        // Darf werfen-frei irgendetwas liefern; wichtig ist: kein Crash und keine Fantasiewerte.
        val tags = TrackTags.read(file)
        assertTrue(tags == null || tags.title == null || tags.title == "X")
    }
}
