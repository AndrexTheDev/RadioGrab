# 13 — Quellen (Primär- und Sekundärliteratur)

Alle Links wurden im Dezember 2026 geprüft. Primärquellen (Hersteller/Gesetz/Urteil) sind bevorzugt.

## Android-Plattform

* Foreground-Service-Timeouts (6 h/24 h, `onTimeout`, `mediaProcessing`):
  https://developer.android.com/develop/background-work/services/fgs/timeout
* Foreground-Service-Typen (Tabelle, Permissions, Runtime-Voraussetzungen):
  https://developer.android.com/develop/background-work/services/fgs/service-types
* Android 15 – Änderungen an FGS-Typen: https://developer.android.com/about/versions/15/changes/foreground-service-types
* Android 15 – Behavior Changes: https://developer.android.com/about/versions/15/behavior-changes-15
* Android 16 – Änderungen an FGS/Jobs: https://developer.android.com/develop/background-work/services/fgs/changes
* Android 17 – Background-Audio-Hardening: https://developer.android.com/about/versions/17/changes/bg-audio
* Android 17 – Behavior Changes (alle Apps): https://developer.android.com/about/versions/17/behavior-changes-all
* User-initiated data transfer (UIDT): https://developer.android.com/develop/background-work/background-tasks/uidt
* UIDT-Ankündigung (Google Maps, 10 % weniger Fehlschläge):
  https://android-developers.googleblog.com/2024/09/google-maps-improved-download-reliability-user-initiated-data-transfer-api.html
* Alarme planen (`setAlarmClock`, `SCHEDULE_EXACT_ALARM`): https://developer.android.com/develop/background-work/services/alarms
* Exakte Alarme standardmäßig verweigert (Android 14): https://developer.android.com/about/versions/14/changes/schedule-exact-alarms
* Doze und App Standby: https://developer.android.com/training/monitoring-device-state/doze-standby
* Plattform-Powermanagement (AOSP): https://source.android.com/docs/core/power/platform_mgmt
* FGS-Deklaration/Play Console: https://support.google.com/googleplay/android-developer/answer/13392821
* Play-Policy „Permissions and APIs that Access Sensitive Information“ (u. a. `USE_EXACT_ALARM`):
  https://support.google.com/googleplay/android-developer/answer/16558241
* Google Play Developer Program Policy (Device and Network Abuse): https://support.google.com/googleplay/android-developer/answer/16559646

## Media3 / Wiedergabe

* Media3-Übersicht und Versionen (1.11.2, 12/2026): https://developer.android.com/jetpack/androidx/releases/media3
* Release Notes: https://raw.githubusercontent.com/androidx/media/master/RELEASENOTES.md
* Media3 1.11 Blogpost: https://android-developers.googleblog.com/2026/08/media3-1-11-whats-new.html
* ExoPlayer 2.10 – ICY-Metadaten (`IcyDataSource`, `IcyInfo`, `MetadataOutput`):
  https://medium.com/google-exoplayer/exoplayer-2-10-whats-new-15d344eaa8b9
* Quellcode ICY-Handling (Media3): `libraries/exoplayer/src/main/java/androidx/media3/exoplayer/source/IcyDataSource.java`,
  `libraries/extractor/src/main/java/androidx/media3/extractor/metadata/icy/IcyDecoder.java`
* Praxisbeispiel ICY-Header-Passthrough (DSub2000, PR #208): https://github.com/paroj/DSub2000/pull/208
* FPcalc/Chromaprint für Android (Referenz): https://github.com/QuickLyric/fpcalc-android

## ICY/SHOUTcast/Streamripper

* Streamripper FAQ (metaint, StreamTitle, Bogus-Metadata): https://streamripper.sourceforge.net/faq.php
* Streamripper „How it works“ (Puffer 10–30 s, Stille-Suche): https://streamripper.sourceforge.net/howitworks.php
* Streamripper Manpage (`--xs_silence_length`, `--xs_search_window`, `--xs_padding`):
  https://github.com/streamripper/streamripper/blob/master/streamripper.1
* SHOUTcast-ICY-Erklärung (Meta-Länge/16, Nullen):
  https://stackoverflow.com/questions/28004716/extract-streamtitle-from-network-audio-stream-using-wireshark

## Encoder / MP3

* Kein MP3-Encoder auf Android, FFmpegKit-Einstellung, Alternativen:
  https://hackernoon.com/androids-missing-mp3-encoder-the-problem-and-four-workarounds
* LAME 3.100 + Android-Build-Skript (LGPL-Praxis): https://github.com/mongdaewon/audiojoin-lame
* LGPL-Pflichten beim Einbetten von LAME (dynamisches Linken, Quellen):
  https://github.com/bmartensen/my-audio/issues/42
* Shine (fixed-point MP3, Benchmarks): https://github.com/toots/shine
* LAME-Geschwindigkeitsvergleich (FLAME-Repo): https://github.com/marcoarment/flame

## Tagging

* mp3agic (MIT, ID3v1/v2.2–2.4, APIC, Maven `com.mpatric:mp3agic:0.9.1`):
  https://github.com/mpatric/mp3agic · https://central.sonatype.com/artifact/com.mpatric/mp3agic
* Hinweis `java.nio.file` in 0.9.1 (Android < API 26): https://github.com/mpatric/mp3agic/issues/141
* jaudiotagger-Android-Fork (LGPL): https://github.com/AdrienPoupa/jaudiotagger
* ID3-Implementierungsliste (Überblick): https://id3.org/Implementations

## Katalog- und Metadaten-APIs

* radio-browser.info API (kein Key, User-Agent, ~50 000 Sender): https://api.radio-browser.info/
* MusicBrainz-API (Rate Limit 1 req/s, User-Agent): https://musicbrainz.org/doc/MusicBrainz_API/Rate_Limiting
* Cover Art Archive: https://coverartarchive.org/
* Deezer API (Keyless-Suche, Limits): https://developers.deezer.com/api
* iTunes Search API (Limits + „promotional use“):
  https://developer.apple.com/library/archive/documentation/AudioVideo/Conceptual/iTuneSearchAPI/Searching.html
* Freie-Musik-APIs im Vergleich 2026 (Limits, CORS): https://cors.dev/guides/free-music-api
* AcoustID Web Service (3 req/s, nicht-kommerziell, User-Key ab 01/2027): https://acoustid.org/webservice
* AcoustID-Projektseite (Chromaprint, 2,5 kB/2 min): https://acoustid.org/
* AudD (Preise, Endpunkte, Stream-Monitoring): https://audd.io/
* AzuraCast Now-Playing-APIs: https://www.azuracast.com/docs/developers/now-playing-data/
* Icecast `status-json.xsl` / SHOUTcast `stats?json=1` (Praxisüberblick):
  https://www.radiositemaker.com/guides/radio-player-troubleshooting/

## Recht

* § 53 UrhG (Privatkopie): https://www.gesetze-im-internet.de/urhg/__53.html
* BGH, 05.03.2020 – I ZR 32/19 (Internet-Radiorecorder I):
  https://www.online-und-recht.de/urteile/urheberrechtsverletzung-bei-herstellung-einer-privatkopie-bei-nutzung-einer-vollstaendig-automatisierten-vorrichtung-internet-radiorecorder-bundesgerichtshof-20200305/
* BGH, 27.06.2024 – I ZR 14/21 (Internet-Radiorecorder II):
  https://juris.bundesgerichtshof.de/cgi-bin/bgh_notp/document.py?Gericht=bgh&Art=en&Datum=2024-6-27&nr=87150
* Überblick Vervielfältigung zum privaten Gebrauch (ipwiki):
  https://www.ipwiki.de/urheberrecht:vervielfaeltigungen_zum_privaten_und_sonstigen_eigenen_gebrauch

## Vergleichsprojekte (Referenzimplementierungen)

* RadioDroid (GPL-3.0, aktiv, Release 0.86.905 09/2026): https://github.com/morckx/RadioDroid
* RadioDroid-Fork mit Recognition/Schedules/119 Connectoren (GPL-3.0):
  https://github.com/dazzlejacket/RadioDroid-Slop-Edition
* xueshi86/RadioDroid (offline-Katalog, Recording-UI, HLS/ICY):
  https://github.com/xueshi86/RadioDroid
* DK1MI/radio-recorder (Selfhosted, ffmpeg, Ordner-/Dedup-/Tag-Referenz):
  https://github.com/DK1MI/radio-recorder
* Streamripper (Algorithmus-Referenz): https://streamripper.sourceforge.net/
