# Architektur-Entscheidungen (ADR-Kurzformat)

Jede Entscheidung: Kontext → Entscheidung → Konsequenzen → Alternativen.

---

## ADR-01 — Neuentwicklung (Apache-2.0) statt GPL-Fork

**Kontext:** RadioDroid (GPL-3.0) und dessen Fork „Slop Edition“ liefern bereits Katalog, Player,
Aufnahme, Metadaten-Connectoren und Recognition. Ein Fork spart 6–9 Wochen.
**Entscheidung:** Neuentwicklung in Kotlin/Compose; die genannten Projekte dienen als Referenz.
**Konsequenzen:** Volle Lizenzfreiheit (auch closed-source/Play), moderne Architektur, saubere
Tests. Kosten: längerer Weg, mehr Eigenverantwortung für Randfälle.
**Alternative:** GPL-Fork — sinnvoll, wenn Geschwindigkeit > Lizenzfreiheit.
**Revisionspunkt:** Wenn M1 nach 2 Wochen nicht steht, Fork evaluieren.

---

## ADR-02 — Aufnahme durch Byte-Copy, Transcode nur als Nachlauf

**Kontext:** MP3-Streams sind bereits fertig encodiert; AAC/HE-AAC ist verbreitet.
**Entscheidung:** MP3 = 1:1 kopieren; AAC = ADTS→M4A-Remux; MP3-Transcode nur optional und
nachgelagert (`mediaProcessing`-FGS/WorkManager).
**Konsequenzen:** Verlustfrei, minimale CPU/Akku, keine Encoder-Abhängigkeit im Hot Path.
**Alternative:** Immer transkodieren — verworfen (Qualitätsverlust, 3–10 % CPU pro Stream).

---

## ADR-03 — Eigener ICY-Client statt OkHttp/ExoPlayer für die Aufnahme

**Kontext:** SHOUTcast-v1 antwortet mit `ICY 200 OK`, was OkHttp als ungültige Statuszeile
ablehnt; ExoPlayer entfernt Metadaten (die wir brauchen) und puffert für Wiedergabe.
**Entscheidung:** Schlanker eigener HTTP-Client über `Socket`/`SSLSocket` + eigener Demuxer.
**Konsequenzen:** Volle Byte-Kontrolle, testbar ohne Android, ~600 LOC.
**Alternative:** `IcyDataSource` von Media3 für den Player (bleibt so), OkHttp für Metadaten.

---

## ADR-04 — LAME (LGPL) dynamisch gelinkt, nur im Transcode-Pfad

**Kontext:** Android hat keinen MP3-Encoder; FFmpegKit ist eingestellt; MP3-Patente abgelaufen.
**Entscheidung:** LAME 3.100 als separate `libmp3lame.so` je ABI, JNI-Wrapper in eigenem Modul,
Quellen + Build-Skript im Release.
**Konsequenzen:** Sauber lizenziert, ~0,3 MB pro ABI, austauschbar.
**Alternative:** Shine (schlechtere Qualität), FFmpeg (GPL/ Größe/ Pflege), kein MP3 (dann
AAC-only — widerspricht der Anforderung).

---

## ADR-05 — ID3v2.3 selbst schreiben

**Kontext:** mp3agic (MIT) schreibt die ganze Datei neu; jaudiotagger ist LGPL und alt.
**Entscheidung:** Eigener ID3v2.3-Writer mit reserviertem Padding, Tag beim Datei-Anlegen.
**Konsequenzen:** Kein Rewrite, keine Zusatz-Lizenz, volle Kontrolle; ~120 LOC + Tests.
**Alternative:** mp3agic als Fallback, wenn Sonderfälle (z. B. ID3v2.4) nötig werden.

---

## ADR-06 — Zwei Dienste, zwei FGS-Typen (Player vs. Aufnahme)

**Kontext:** `mediaPlayback` ist unbegrenzt, `dataSync`/`mediaProcessing` sind auf 6 h/24 h
begrenzt; Aufnahme ohne Ton darf keinen Fake-Player starten.
**Entscheidung:** `PlaybackService : MediaSessionService` (mediaPlayback) und
`RecordingService`/`RecordJobService` (dataSync bzw. UIDT).
**Konsequenzen:** Ehrliche Typen, Play-konform, klare Lebenszyklen; Aufnahme > 6 h braucht
UIDT/Session-Neustarts durch den Nutzer.
**Alternative:** Ein Dienst mit kombinierten Typen — erlaubt, aber fehleranfälliger und schlechter
erklärbar.

---

## ADR-07 — UIDT-Job als Standard für lange Aufnahmen (API 34+)

**Kontext:** Android 15 begrenzt `dataSync` auf 6 h/24 h; Aufnahmen sollen auch 8 h laufen.
**Entscheidung:** Aufnahme läuft als user-initiated data transfer job, wenn verfügbar; sonst
`dataSync`-FGS mit Timeout-Handling.
**Konsequenzen:** Kein 6-h-Crash, System-Restart bei Netzrückkehr; dafür Pflicht-Notification und
Session-Längen-Disziplin.
**Alternative:** Nur `dataSync` (Nutzung bricht nach 6 h ab), `specialUse` (Review-Risiko).

---

## ADR-08 — Metadaten: MusicBrainz/CAA als Default, iTunes nicht

**Kontext:** iTunes liefert die besten Cover, erlaubt aber nur „promotional use“ mit Badge;
Deezer ist keyless, aber Terms unklar.
**Entscheidung:** MusicBrainz + Cover Art Archive als Standard-Lookup; Deezer optional (Default
aus); iTunes nicht integriert.
**Konsequenzen:** Rechtssicher, offene Daten, 1 req/s ausreichend für Radio-Frequenz.
**Alternative:** iTunes für maximale Cover-Trefferquote — nur mit Badge-UI und ohne Einbetten.

---

## ADR-09 — Speicher: App-intern aufnehmen, dann exportieren

**Kontext:** Scoped Storage, SAF-Latenz, Rechte-Entzug, Deinstallation.
**Entscheidung:** Immer in `getExternalFilesDir()` aufnehmen, danach idempotenter Export nach
MediaStore und/oder SAF-Baum.
**Konsequenzen:** Robust gegen Rechte-Fehler, doppelte Ablage (bewusst), Aufräumlogik nötig.
**Alternative:** Direkt in MediaStore schreiben — riskiert `SecurityException` mitten in der Nacht.

---

## ADR-10 — PC-Transfer über MediaStore + LAN-HTTP, Cloud über SAF

**Kontext:** Nutzer will Dateien „auf dem Computer“; Cloud-SDKs bedeuten OAuth, Review, Kosten.
**Entscheidung:** MTP via MediaStore (gratis), LAN-Server mit QR + ZIP (v1), SAF-Auto-Export in
Syncthing-/Nextcloud-Ordner als „Cloud ohne Cloud“.
**Konsequenzen:** Keine Konten, keine Server, Datenschutz; der Nutzer braucht ein Heimnetz oder
USB.
**Alternative:** Google-Drive-Integration (v2, optional).

---

## ADR-11 — UI: Compose, Material 3, vier Ziele, Englisch als Default

**Kontext:** „extrem benutzerfreundlich, übersichtlich“, Zielgruppe international.
**Entscheidung:** Bottom-Navigation `Listen / Recorder / Library / Stations`, Settings im App-Bar,
Strings ausschließlich in `values/strings.xml` (Englisch), Paging 3 für große Bibliotheken.
**Konsequenzen:** Klare Informationsarchitektur, einfache Erweiterbarkeit um Sprachen.
**Alternative:** Fünf Ziele inkl. Settings — mehr Scrollen, kein Mehrwert.

---

## ADR-12 — Ziel-API: minSdk 26, targetSdk 37, Verzicht auf exotische Berechtigungen

**Kontext:** Android 17 (API 37) erzwingt Background-Audio-Hardening und Memory-Limits; ältere
Geräte (Android 8) sind noch relevant.
**Entscheidung:** `minSdk 26` (java.nio.file, moderne Media-APIs), `targetSdk 37`, bewusst **kein**
`RECORD_AUDIO`, `USE_EXACT_ALARM`, `WRITE_EXTERNAL_STORAGE`, `SYSTEM_ALERT_WINDOW`.
**Konsequenzen:** Wenige Berechtigungsdialoge, bessere Store-Chancen, keine Alt-API-Fallstricke.
**Alternative:** `minSdk 23` (wie RadioDroid) — kostet Kompatibilitätscode ohne echten Nutzen
(Android-8-Geräte sind < 3 % und für Daueraufnahmen ohnehin ungeeignet).

## ADR-13 — DJ-Mixe bleiben eine Datei, Einzeltitel werden geschnitten

**Kontext:** Viele Sender spielen komplette DJ-Sets, Mix-Shows und Podcasts (25–40 Titel, ineinander
gemischt). Ein Schnitt bei jedem `StreamTitle` zerlegt genau die Übergänge, die den Mix ausmachen, und
erzeugt Dutzende Dateien mit Crossfade-Resten. Ein normaler Musiksender darf aber nicht zur
Riesendatei werden.

**Entscheidung:** Ein `MixDetector` bewertet Signale aus dem Strom (Sendungs-Schlüsselwörter,
Crossfades = keine Stille am Übergang, Abstände, unverändert gemeldete Titel, Tracklist-Format).
Ab Konfidenz 0,6 gilt die Aufnahme als **Sendung**: eine Datei, Titelansagen werden zu Zeitmarken
(`TracklistEntry`), Sicherheitsgrenze 3 h statt 6 min, Tag = Sendungsname (`TIT2`), Genre
`DJ Mix`/`Spoken Word`, `TXXX:RADIOGRAB_KIND`. Verlassen wird der Modus nur bei **positivem**
Gegenbeweis (Stille zwischen Titeln) — nicht, wenn ein Schlüsselwort fehlt.

**Konsequenzen:** Der Nutzer bekommt den Mix als Ganzes und kann per Titelliste/Kapitel springen;
die Automatik ist erklärbar (Signale im UI) und abschaltbar. Kosten: ein zusätzlicher Klassifizierer
im Kern (kein ML, keine Cloud), Cue-Sheet-Export und eine Nachlauf-Trennung im Post-Processing.
**Alternative:** alles schneiden und den Mix nachträglich zusammenfügen — technisch aufwendiger,
verlustbehaftet (Crossfades fehlen) und für den Player schlechter.
