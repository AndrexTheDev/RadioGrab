package app.radiograb.catalog

import app.radiograb.capture.T

/** Die eine Zeile, die einen Sender technisch beschreibt. */
object StationQualityTests {

    fun register() {
        T.test("quality: Codec und Bitrate") {
            T.eq(StationQuality.describe("mp3", 128, hls = false), "MP3 · 128 kbit/s", "uebliche Kombination")
            T.eq(StationQuality.describe("AAC+", 96, hls = false), "AAC+ · 96 kbit/s", "Codec mit Plus")
            T.eq(StationQuality.describe("ogg", 0, hls = false), "OGG", "ohne Bitrate keine Zahl")
        }

        T.test("quality: HLS wird immer genannt") {
            T.eq(StationQuality.describe("aac", 64, hls = true), "AAC · 64 kbit/s · HLS", "mit Codec")
            T.eq(StationQuality.describe(null, 0, hls = true), "HLS", "nur HLS")
        }

        T.test("quality: Unbekanntes bleibt unbekannt") {
            T.eq(StationQuality.describe(null, 0, hls = false), "unbekannt", "nichts bekannt")
            T.eq(StationQuality.describe("", 0, hls = false), "unbekannt", "leerer Codec")
            T.eq(StationQuality.describe("unknown", 0, hls = false), "unbekannt", "Katalog sagt unknown")
        }

        T.test("quality: Aufnehmbar nur ohne HLS") {
            T.check(StationQuality.recordable("mp3", hls = false), "mp3 aufnehmbar")
            T.check(!StationQuality.recordable("aac", hls = true), "HLS nicht aufnehmbar")
            T.eq(StationQuality.recordingHint(hls = false), null, "kein Hinweis noetig")
            T.check(
                StationQuality.recordingHint(hls = true)?.contains("Aufnehmen nicht") == true,
                "Hinweis nennt die Grenze",
            )
        }
    }
}
