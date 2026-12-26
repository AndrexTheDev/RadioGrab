# 04 — MP3: Kopieren, Remuxen, Transkodieren

## 1. Entscheidungsbaum

```
Stream-Codec?
├── MP3               → BYTE-COPY                     (0 % Encoder-CPU, verlustfrei)   ← Default
├── AAC/HE-AAC (ADTS) → ADTS sammeln → M4A-Remux        (verlustfrei, ~1-2 % CPU)
│                       └─ Setting "always MP3" → LAME-Transcode (nachgelagert)
├── HLS (AAC in TS)   → Segmente → AAC-Frames → M4A-Remux
└── Ogg/Opus/FLAC     → Ogg-Copy + Cue   oder Transcode (MediaCodec-Decoder + LAME)
```

Begründung: MP3-Streams sind bereits MP3. Jede Umkodierung würde Qualität vernichten und Akku
verbrennen, ohne irgendeinen Vorteil. Das ist der Hauptgrund, warum die App „leichter“ sein kann
als vergleichbare Produkte.

## 2. Warum LAME und nicht MediaCodec?

* **Android hat keinen MP3-Encoder.** Die Plattform liefert MP3-*Decoder* auf jedem Gerät, aber
  `MediaCodec` listet keinen MP3-Encoder, und `MediaMuxer` kann MP3 gar nicht schreiben.
  Siehe [Analyse](https://hackernoon.com/androids-missing-mp3-encoder-the-problem-and-four-workarounds).
* **LAME 3.100** ist der Standard: LGPL-2.1, MP3-Patente 2017 abgelaufen, exzellente Qualität,
  grob 90–150× Echtzeit auf Desktop-CPUs ([Vergleichsmessungen](https://github.com/marcoarment/flame)).
* **Shine** (fixed-point, LGPL) ist eine schnellere, aber qualitativ schwächere Alternative —
  als Fallback für sehr schwache Geräte denkbar, nicht als Default.

### 2.1 LGPL-konforme Einbindung

1. LAME-Quellen **unverändert** unter `native/mp3lame/` (oder als Submodule) mitführen.
2. Als **eigene Shared Library** `libmp3lame.so` je ABI bauen (CMake/NDK, `build-lame-android.sh`
   als Vorlage) und aus Kotlin per `System.loadLibrary("mp3lame")` + JNI ansprechen.
3. **Dynamisches Linken** ist der Punkt: Die LGPL verlangt, dass der Nutzer die Bibliothek
   austauschen kann. Eine separate `.so` im APK erfüllt das (sie kann per Repackaging ersetzt
   werden); zusätzlich Quellen + Build-Skript ausliefern und den Lizenztext in „About → Licenses“
   zeigen. So machen es andere Apps auch
   ([Beispiel](https://github.com/bmartensen/my-audio/issues/42)).
4. Keine LAME-Datei verändern (sonst müssten die Änderungen offengelegt werden) — Wrapper-Code
   gehört in unser Modul, nicht in LAME.

### 2.2 JNI-Minimal-API

```c
// native/mp3lame/lame_bridge.c
JNIEXPORT jlong JNICALL Java_app_radiograb_mp3lame_Lame_init(
    JNIEnv* e, jclass c, jint channels, jint sampleRate, jint bitrate, jint quality) {
  lame_t g = lame_init();
  lame_set_in_samplerate(g, sampleRate);
  lame_set_num_channels(g, channels);
  lame_set_mode(g, channels == 1 ? MONO : JOINT_STEREO);
  lame_set_brate(g, bitrate);
  lame_set_quality(g, quality);            // 2 = hoch, 7 = schnell
  lame_set_VBR(g, vbr_off);                // CBR für Radio-Mitschnitte
  lame_init_params(g);
  return (jlong) g;
}
```

```kotlin
object Lame {
    init { System.loadLibrary("mp3lame") }
    external fun init(channels: Int, sampleRate: Int, bitrate: Int, quality: Int): Long
    external fun encode(handle: Long, pcm: ShortArray, nSamples: Int, out: ByteArray): Int
    external fun flush(handle: Long, out: ByteArray): Int
    external fun close(handle: Long)
}
```

Richtwerte: 44,1 kHz Stereo → 128 kbit/s CBR, `quality=2`. Für Sprache/Mono-Sender 64–96 kbit/s.

## 3. Transcode-Pipeline (AAC → PCM → MP3)

```
Socket ──► AdtsReader ──► MediaCodec("audio/mp4a-latm") ──► PCM 16-bit ──► Lame ──► .mp3
                                     (hardwarebeschleunigt)         (resample: lame_set_out_samplerate)
```

Details:

* **Decoder-Setup:** `MediaFormat.createAudioFormat(MIMETypes.AAC, sampleRate, channels)`,
  `csd-0` = AudioSpecificConfig aus ADTS (bei `MediaCodec` als `ByteBuffer`).
  Alternativ Decoder aus einer `.aac`-Datei via `MediaExtractor` initialisieren (robuster).
* **HE-AAC:** Ausgabe-Samplerate ist doppelt so hoch wie im Header (SBR). LAME bekommt die
  tatsächliche PCM-Rate; `lame_set_out_samplerate` auf 44,1/32 kHz begrenzen, um Bandbreite zu
  sparen.
* **Puffer:** 8–16 kB PCM-Blöcke; ein Ringpuffer von 2 s reicht, damit das Schreiben auf Disk
  nicht blockiert.
* **CPU-Realität:** AAC-Dekodierung ist auf modernen SoCs hardwarebeschleunigt (< 1 % eines
  Kerns); LAME läuft auf einem ARM-Kern grob 10–30× Echtzeit (Herstellerangaben: 148× auf
  Apple-Silicon, 1,8× auf Raspberry Pi 1). Für 1× Echtzeit heißt das **~3–10 % eines Kerns**,
  also einige 10 mW. Trotzdem: **nur nachgelagert** und bevorzugt bei Ladung/WLAN.
* **Reihenfolge:** Erst aufnehmen (billig), dann transkodieren (`mediaProcessing`-FGS, 6-h-Budget
  reicht für ~30 h Audio bei 10× Echtzeit).

## 4. Warum der Transcode nachgelagert ist (Design-Regel)

1. Aufnahme darf **nie** an Encoder-Problemen scheitern (unterschiedliche Geräte, NDK-Abstürze).
2. Ein 8-h-Mitschnitt nachts = ~460 MB AAC; Transcode läuft danach 40–60 min am Ladegerät.
3. Der Nutzer kann wählen: „sofort MP3“ (mehr Akku) oder „MP3 über Nacht“ (Default).

## 5. M4A-Remux im Detail (verlustfrei)

```kotlin
fun remuxAdtsToM4a(adts: File, out: File) {
    val extractor = MediaExtractor().apply { setDataSource(adts.path) }
    val track = (0 until extractor.trackCount).first {
        extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/")
    }
    val format = extractor.getTrackFormat(track)
    extractor.selectTrack(track)
    val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    val outTrack = muxer.addTrack(format)
    muxer.start()
    val buf = ByteBuffer.allocateDirect(64 * 1024)
    val info = MediaCodec.BufferInfo()
    while (true) {
        val size = extractor.readSampleData(buf, 0)
        if (size < 0) break
        info.set(0, size, extractor.sampleTime, extractor.sampleFlags)
        muxer.writeSampleData(outTrack, buf, info)
        extractor.advance()
    }
    muxer.stop(); muxer.release(); extractor.release()
}
```

Für MP4-Tags (M4A) gibt es zwei Wege: (a) `MediaStore`-Metadaten beim Export setzen
(Artist/Album/Titel im MediaStore, nicht im Container), (b) einen kleinen MP4-`ilst`-Writer
später ergänzen. Für v1 genügt (a) plus Dateiname — MP3 ist das primäre Zielformat.

## 6. Bitraten- und Speicherrechnung

| Stream | 1 h | 8 h | 24 h |
|---|---|---|---|
| 96 kbit/s MP3 | 43 MB | 345 MB | 1,04 GB |
| 128 kbit/s MP3 | 58 MB | 460 MB | 1,38 GB |
| 160 kbit/s MP3 | 72 MB | 576 MB | 1,73 GB |
| 192 kbit/s MP3 | 86 MB | 691 MB | 2,07 GB |
| 320 kbit/s MP3 | 144 MB | 1,15 GB | 3,45 GB |
| 128 kbit/s AAC (M4A) | 58 MB | 460 MB | 1,38 GB |

Faustformel: **MB/h = kbit/s × 0,45**. ID3-Tag + 600-px-Cover kosten ~50–80 kB pro Datei —
bei 15 Titeln/h also ~1 MB/h (vernachlässigbar, aber bei 45-s-Jingles relevant → keine Cover für
geflaggte Ads).

## 7. Qualitätsregeln

* **Nicht hochskalieren:** Ein 96-kbit/s-Stream wird nicht mit 320 kbit/s transkodiert.
  Regel: `target_bitrate = min(source_bitrate, cap)`; Standard-Cap 128.
* **Mono bleibt Mono** (Talk-Sender): halbiert die Datei, klingt korrekt.
* **Kein Loudness-Normalisieren** in v1 (ReplayGain später optional, per `TXXX`-Frame).
* **Gapless-Frames:** Der Xing/Info-Frame des Streams landet nur in der **ersten** Datei einer
  Session; Folgedateien starten mit einem reinen Audio-Frame (sonst zeigen Player falsche
  Längen).
* **Encoder-Delay:** Bei Copy-Pfad irrelevant (kein neuer Encode). Bei Transcode erste 20 ms
  verwerfen? Nein — stattdessen LAME-`flush` korrekt nutzen; für Mitschnitte ist Delay ohnehin
  unhörbar.

## 8. Alternative Encoder (nur falls LAME nicht in Frage kommt)

| Option | Lizenz | Bewertung |
|---|---|---|
| Shine | LGPL-2.1 | 2–3× schneller, hörbar schwächer, winzige Größe |
| Fraunhofer/FDK-AAC → MP3? | – | FDK ist AAC, kein MP3 |
| FFmpeg (`libmp3lame`) | GPL (mit LAME) bzw. LGPL (nur native Codecs) | +8–15 MB, Pflege, FFmpegKit tot |
| Cloud-Transcode | – | widerspricht „alles lokal“, Datenschutz, Kosten |

**Entscheidung:** LAME, dynamisch gelinkt, nur im Transcode-Pfad (siehe [ADR-04](adr.md)).
