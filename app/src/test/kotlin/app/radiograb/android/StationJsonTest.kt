package app.radiograb.android

import app.radiograb.capture.StationRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JSON-Ablage der Favoriten und des Sitzungs-Markers — reine JVM-Logik, kein Android nötig. */
class StationJsonTest {

    @Test
    fun `ein Sender ueberlebt den Roundtrip`() {
        val station = StationRef(
            uuid = "uuid-1",
            name = "Radio Example – Jazz",
            streamUrl = "http://stream.example/jazz?bitrate=192&fmt=mp3",
        )
        val decoded = StationJson.decode(StationJson.encode(station))
        assertEquals(station, decoded)
    }

    @Test
    fun `Anfuehrungszeichen und Backslashes werden escaped`() {
        val station = StationRef(uuid = "u", name = """Radio "Zwei" \ Nord""", streamUrl = "http://x/y")
        val json = StationJson.encode(station)
        assertTrue("Anführungszeichen escaped: $json", json.contains("\\\""))
        assertEquals(station.name, StationJson.decode(json)?.name)
    }

    @Test
    fun `Liste bleibt in Reihenfolge und Laenge`() {
        val stations = listOf(
            StationRef("1", "Eins", "http://one"),
            StationRef("2", "Zwei", "http://two"),
            StationRef("3", "Drei", "http://three"),
        )
        assertEquals(stations, StationJson.decodeList(StationJson.encodeList(stations)))
    }

    @Test
    fun `kaputtes oder leeres JSON ergibt leere Liste`() {
        assertEquals(emptyList<StationRef>(), StationJson.decodeList(null))
        assertEquals(emptyList<StationRef>(), StationJson.decodeList(""))
        assertEquals(emptyList<StationRef>(), StationJson.decodeList("{kein json"))
        assertEquals(emptyList<StationRef>(), StationJson.decodeList("""[{"name":"ohne url"}]"""))
        assertNull(StationJson.decode(""))
    }
}
