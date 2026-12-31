package app.radiograb.android

import androidx.media3.common.MediaMetadata
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.time.Instant

/**
 * Ebene **L1** (`docs/12`): der Bibliotheksbaum für Android Auto (`AutoLibrary`).
 *
 * Warum das auf die JVM gehört: Im Auto sieht man **nur** diese Einträge — keine Oberfläche, keine
 * Fehlermeldung, keine Chance zum Nachbessern während der Fahrt. Ist eine Media-ID falsch oder ein
 * Eintrag nicht `playable`, bleibt der Bildschirm leer, und niemand merkt es im Emulator.
 */
@RunWith(RobolectricTestRunner::class)
class AutoLibraryTest {

    private val cacheDir: File = ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir

    private fun eintrag(
        pfad: String = "2026-12-26/07-30 DRS 3.mp3",
        cover: ByteArray? = null,
    ) = LibraryViewModel.Entry(
        file = File("/tmp/RadioGrab/$pfad"),
        name = pfad.substringAfterLast('/'),
        sizeBytes = 1_024,
        recordedAt = Instant.parse("2026-12-26T06:30:00Z"),
        title = "Nachtmusik",
        artist = "Anna Muster",
        station = "DRS 3",
        tags = TrackTags.Tags(title = "Nachtmusik", artist = "Anna Muster", cover = cover),
        relativePath = pfad,
    )

    @Test
    fun wurzel_und_ordner_sind_zum_blaettern_nicht_zum_abspielen() {
        val wurzel = AutoLibrary.rootItem()
        assertEquals(AutoLibrary.ROOT_ID, wurzel.mediaId)
        assertEquals("RadioGrab", wurzel.mediaMetadata.title.toString())
        assertTrue("Wurzel muss aufklappbar sein", wurzel.mediaMetadata.isBrowsable == true)
        assertFalse("Wurzel ist nichts zum Abspielen", wurzel.mediaMetadata.isPlayable == true)

        val ordner = AutoLibrary.folderItems()
        assertEquals(listOf(AutoLibrary.RECENT_ID, AutoLibrary.ALL_ID), ordner.map { it.mediaId })
        assertEquals(listOf("Zuletzt gehört", "Alle Aufnahmen"), ordner.map { it.mediaMetadata.title.toString() })
        assertTrue(ordner.all { it.mediaMetadata.isBrowsable == true && it.mediaMetadata.isPlayable != true })
    }

    @Test
    fun aufnahme_ist_abspielbar_und_traegt_ihre_angaben() {
        val eintrag = eintrag()
        val item = AutoLibrary.recording(eintrag)

        // ID stabil und lesbar, aber vom Pfad entkoppelt (Autos cachen IDs stundenlang).
        assertEquals("radiograb.file:" + eintrag.relativePath, item.mediaId)
        assertEquals(android.net.Uri.fromFile(eintrag.file), item.localConfiguration?.uri)
        assertTrue(item.mediaMetadata.isPlayable == true)
        assertFalse("kein Aufklappen nötig", item.mediaMetadata.isBrowsable == true)
        assertEquals("Nachtmusik", item.mediaMetadata.title.toString())
        assertEquals("Anna Muster", item.mediaMetadata.artist.toString())
        assertEquals(eintrag.timeLabel, item.mediaMetadata.subtitle.toString())
        assertNull("ohne Cover keine Kunst-URI", item.mediaMetadata.artworkUri)
    }

    @Test
    fun cover_landet_als_datei_im_cache_und_wird_wiederverwendet() {
        val cover = ByteArray(64) { it.toByte() }
        val eintrag = eintrag(cover = cover)

        val erste = AutoLibrary.artworkUri(cacheDir, eintrag)
        assertNotNull("Cover vorhanden, aber keine URI", erste)
        val datei = File(erste!!.path!!)
        assertTrue("Cover muss als Datei im Cache liegen", datei.isFile)
        assertTrue("nur JPEG-Namen", datei.name.endsWith(".jpg"))
        assertArrayEquals(cover, datei.readBytes())

        // Zweiter Aufruf darf nicht neu schreiben: gleicher Name (Pfad + Größe), gleiche Datei.
        val zweite = AutoLibrary.artworkUri(cacheDir, eintrag)
        assertEquals(erste, zweite)
    }

    @Test
    fun ohne_cover_gibt_es_keine_kunst() {
        assertNull(AutoLibrary.artworkUri(cacheDir, eintrag(cover = null)))
        assertNull(AutoLibrary.artworkUri(cacheDir, eintrag(cover = ByteArray(0))))
    }

    @Test
    fun nur_die_drei_bekannten_ids_sind_ordner() {
        assertTrue(AutoLibrary.isFolder(AutoLibrary.ROOT_ID))
        assertTrue(AutoLibrary.isFolder(AutoLibrary.RECENT_ID))
        assertTrue(AutoLibrary.isFolder(AutoLibrary.ALL_ID))
        assertFalse(AutoLibrary.isFolder("radiograb.file:2026-12-26/x.mp3"))
        assertFalse(AutoLibrary.isFolder(""))
    }

    @Test
    fun aufnahmeordner_ist_der_bibliotheksordner() {
        assertEquals(File("/data/files/RadioGrab"), AutoLibrary.recordingsDir(File("/data/files")))
    }

    @Test
    fun zu_viele_cover_werden_ausgeduennnt() {
        val dir = File(cacheDir, "artwork").apply { mkdirs() }
        // Ein Cover mehr als erlaubt; die ältesten müssen weichen (Cache darf nicht wachsen).
        repeat(AutoLibrary.MAX_ARTWORK_FILES + 1) { i ->
            File(dir, "alt-$i.jpg").apply {
                writeBytes(byteArrayOf(i.toByte()))
                setLastModified(1_000L + i)
            }
        }

        AutoLibrary.artworkUri(cacheDir, eintrag(cover = ByteArray(8)))

        val uebrig = dir.listFiles()?.size ?: 0
        assertTrue("Cache wächst unbegrenzt ($uebrig Dateien)", uebrig <= AutoLibrary.MAX_ARTWORK_FILES)
        assertFalse("der älteste Eintrag muss weg sein", File(dir, "alt-0.jpg").exists())
    }

    @Test
    fun titel_und_untertitel_bleiben_leer_wenn_der_tag_nichts_hat() {
        val ohneTag = LibraryViewModel.Entry(
            file = File("/tmp/RadioGrab/x.mp3"),
            name = "x.mp3",
            sizeBytes = 0,
            recordedAt = Instant.parse("2026-12-26T06:30:00Z"),
            title = "x",
            relativePath = "x.mp3",
        )
        val metadata: MediaMetadata = AutoLibrary.recording(ohneTag).mediaMetadata

        assertEquals("x", metadata.title.toString())
        assertNull("kein Künstler, kein Sender → keine Zeile", metadata.artist)
    }
}
