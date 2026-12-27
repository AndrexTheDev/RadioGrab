package app.radiograb.capture

import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Export der Titelliste einer Sendung — als **Cue-Sheet** (jeder Player und jedes Brennprogramm
 * versteht es) und als **JSON** (für die eigene App/DB).
 *
 * Warum beides: Ein Cue-Sheet ist der einzige plattformübergreifende Weg, einem DJ-Set Kapitel
 * beizubringen — es landet neben der MP3 und funktioniert in foobar2000, VLC, Rekordbox, Traktor,
 * aber auch in Android-Playern, die `.cue` lesen. JSON ist für uns selbst gedacht (Kapitel im
 * Player, Tracklist-Anzeige, spätere Nachbearbeitung wie das Abtrennen des Nachlaufs).
 *
 * Beide Dateien heißen wie die Aufnahme, nur mit anderer Endung:
 * ```
 * 20-00 Radio Example - Essential Mix - Pete Tong.mp3
 * 20-00 Radio Example - Essential Mix - Pete Tong.cue
 * 20-00 Radio Example - Essential Mix - Pete Tong.tracklist.json
 * ```
 */
object CueSheetWriter {

    private val DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT)

    /**
     * Baut den Cue-Sheet-Text.
     *
     * @param audioFileName Dateiname der MP3 **ohne** Verzeichnis (das Sheet liegt daneben)
     * @param zone Zeitzone für `REM DATE` (lokal, wie der Tagesordner)
     */
    fun build(
        info: TrackInfo,
        tracklist: List<TracklistEntry>,
        audioFileName: String,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val entries = visibleEntries(info, tracklist)
        val station = info.station.name
        val showTitle = info.rawTitle ?: info.parsed?.title ?: TrackNaming.UNKNOWN
        // Bei „Essential Mix - Pete Tong“ ist der DJ der *Titel* des Parsings, die Sendung der Artist.
        val host = info.parsed?.takeIf { it.artist != null }?.title ?: station
        val date = Instant.ofEpochMilli(info.startEpochMs).atZone(zone).toLocalDate().format(DATE)
        val genre = if (info.kind == ShowKind.SHOW) "Spoken Word" else "DJ Mix"

        val out = StringBuilder(512)
        out.append("REM GENRE \"").append(genre).append("\"\r\n")
        out.append("REM DATE ").append(date).append("\r\n")
        out.append("REM COMMENT \"Recorded from ").append(quote(station)).append(" with RadioGrab\"\r\n")
        out.append("PERFORMER \"").append(quote(host)).append("\"\r\n")
        out.append("TITLE \"").append(quote(showTitle)).append("\"\r\n")
        out.append("FILE \"").append(quote(audioFileName)).append("\" MP3\r\n")

        entries.forEachIndexed { index, entry ->
            val number = (index + 1).toString().padStart(2, '0')
            val (artist, title) = splitEntry(entry)
            out.append("  TRACK ").append(number).append(" AUDIO\r\n")
            out.append("    TITLE \"").append(quote(title)).append("\"\r\n")
            if (artist != null) out.append("    PERFORMER \"").append(quote(artist)).append("\"\r\n")
            out.append("    INDEX 01 ").append(timecode(entry.offsetMs)).append("\r\n")
        }
        return out.toString()
    }

    /** Schreibt das Sheet neben die Aufnahme. @return die geschriebene Datei. */
    fun write(
        audioFile: File,
        info: TrackInfo,
        tracklist: List<TracklistEntry>,
        zone: ZoneId = ZoneId.systemDefault(),
    ): File {
        val target = cueFileFor(audioFile)
        target.writeText(build(info, tracklist, audioFile.name, zone), Charsets.ISO_8859_1)
        return target
    }

    /** `…​.mp3` → `…​.cue` (auch bei anderen Endungen). */
    fun cueFileFor(audioFile: File): File {
        val name = audioFile.name
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        return File(audioFile.parentFile, "$stem.cue")
    }

    /**
     * Der erste Eintrag ist bei den meisten Sendern die Sendung selbst („Essential Mix - Pete Tong“
     * bei 0 ms). Im Cue-Sheet steht sie schon als `TITLE` — als Kapitel wäre sie nur Rauschen.
     */
    internal fun visibleEntries(info: TrackInfo, tracklist: List<TracklistEntry>): List<TracklistEntry> {
        val first = tracklist.firstOrNull() ?: return emptyList()
        val isSelfTitled = first.offsetMs == 0L && first.rawTitle != null && first.rawTitle == info.rawTitle
        return if (isSelfTitled) tracklist.drop(1) else tracklist
    }

    /**
     * MS → `MM:SS:FF` (75 Frames pro Sekunde, wie im Cue-Sheet-Standard).
     * 10 501 ms ⇒ `00:10:37`.
     */
    fun timecode(offsetMs: Long): String {
        val safe = offsetMs.coerceAtLeast(0)
        val totalSeconds = safe / 1000
        val minutes = totalSeconds / 60
        val seconds = totalSeconds % 60
        val frames = ((safe % 1000) * 75) / 1000
        return String.format(Locale.ROOT, "%02d:%02d:%02d", minutes, seconds, frames)
    }

    private fun splitEntry(entry: TracklistEntry): Pair<String?, String> {
        val artist = entry.parsed?.artist?.takeIf { it.isNotBlank() }
        val title = entry.parsed?.title?.takeIf { it.isNotBlank() }
        if (artist != null && title != null) return artist to title
        return null to (entry.rawTitle ?: title ?: TrackNaming.UNKNOWN)
    }

    /** Cue-Sheets sind ISO-8859-1: Anführungszeichen und Zeilenumbrüche müssen entschärft werden. */
    private fun quote(value: String): String =
        value.replace("\"", "'").replace("\r", " ").replace("\n", " ").trim()
}

/**
 * Maschinenlesbare Titelliste (`…​.tracklist.json`) — bewusst ohne JSON-Bibliothek:
 * Die Struktur ist flach und stabil, und der Kern soll abhängigkeitsfrei bleiben.
 */
object TracklistJson {

    fun build(
        info: TrackInfo,
        durationMs: Long,
        tracklist: List<TracklistEntry>,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val startedAt = Instant.ofEpochMilli(info.startEpochMs).atZone(zone)
            .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
        val out = StringBuilder(512)
        out.append("{\n")
        out.append("  \"station\": ").append(str(info.station.name)).append(",\n")
        out.append("  \"streamUrl\": ").append(str(info.station.streamUrl)).append(",\n")
        out.append("  \"kind\": ").append(str(kindOf(info.kind))).append(",\n")
        out.append("  \"show\": ").append(str(info.rawTitle)).append(",\n")
        out.append("  \"startedAt\": ").append(str(startedAt)).append(",\n")
        out.append("  \"durationMs\": ").append(durationMs).append(",\n")
        out.append("  \"tracks\": [\n")
        val entries = CueSheetWriter.visibleEntries(info, tracklist)
        entries.forEachIndexed { index, entry ->
            out.append("    {")
            out.append("\"index\": ").append(index + 1).append(", ")
            out.append("\"offsetMs\": ").append(entry.offsetMs).append(", ")
            out.append("\"timecode\": ").append(str(CueSheetWriter.timecode(entry.offsetMs))).append(", ")
            out.append("\"artist\": ").append(str(entry.parsed?.artist)).append(", ")
            out.append("\"title\": ").append(str(entry.parsed?.title)).append(", ")
            out.append("\"raw\": ").append(str(entry.rawTitle))
            out.append("}").append(if (index == entries.lastIndex) "" else ",").append("\n")
        }
        out.append("  ]\n")
        out.append("}\n")
        return out.toString()
    }

    fun write(
        audioFile: File,
        info: TrackInfo,
        durationMs: Long,
        tracklist: List<TracklistEntry>,
        zone: ZoneId = ZoneId.systemDefault(),
    ): File {
        val name = audioFile.name
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val target = File(audioFile.parentFile, "$stem.tracklist.json")
        target.writeText(build(info, durationMs, tracklist, zone), Charsets.UTF_8)
        return target
    }

    private fun kindOf(kind: ShowKind): String = when (kind) {
        ShowKind.MIX -> "mix"
        ShowKind.SHOW -> "show"
        ShowKind.SONGS -> "songs"
    }

    /** Minimales JSON-String-Escaping (Anführungszeichen, Backslash, Steuerzeichen). */
    private fun str(value: String?): String {
        if (value == null) return "null"
        val out = StringBuilder(value.length + 2)
        out.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> if (ch.code < 0x20) {
                    out.append(String.format(Locale.ROOT, "\\u%04x", ch.code))
                } else {
                    out.append(ch)
                }
            }
        }
        out.append('"')
        return out.toString()
    }
}
