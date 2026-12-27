# 01 — Recht, Datenschutz und Distribution

> Keine Rechtsberatung. Dieses Kapitel strukturiert die Fragen, die vor dem Release mit einem
> Anwalt für Urheberrecht / IT-Recht geklärt werden sollten.

## 1. Urheberrecht: Ist die Aufnahme in Deutschland erlaubt?

### 1.1 Die Schranke

§ 53 Abs. 1 S. 1 UrhG erlaubt **einzelne Vervielfältigungen** eines Werkes **durch eine
natürliche Person zum privaten Gebrauch** auf beliebigen Trägern, sofern sie weder unmittelbar
noch mittelbar Erwerbszwecken dienen und **keine offensichtlich rechtswidrig hergestellte oder
öffentlich zugänglich gemachte Vorlage** benutzt wird
([Gesetzestext](https://www.gesetze-im-internet.de/urhg/__53.html)).
§ 53 Abs. 6 S. 1 verbietet **Verbreitung und öffentliche Wiedergabe** der Kopien.

Zwei Konsequenzen für das Produkt:

1. **Die App darf die Kopien nicht verwerten** — kein Teilen-Feature „in die Cloud“, kein
   öffentlicher Feed, keine Werbung mit „lade Musik kostenlos“.
2. **Die Quelle muss sauber sein.** Ein frei zugänglicher Webradio-Stream, den der Sender selbst
   öffentlich anbietet, ist keine „offensichtlich rechtswidrige“ Vorlage; ein Sender, der
   erkennbar ohne Lizenz sendet, ist es. → Ein **Sender-Blocklist-/Meldeweg** und eine
   Dokumentation („wir umgehen keine Geoblocking-/Login-Sperren“) sind sinnvoll.

### 1.2 Die Rechtsprechung, die den Fall entschieden hat

* **BGH, Urteil vom 05.03.2020 – I ZR 32/19 („Internet-Radiorecorder I“):** Wer eine vollständig
  automatisierte Vorrichtung bedient, ist **Hersteller der Vervielfältigung**; der Kunde kann sich
  auf § 53 Abs. 1 S. 1 UrhG berufen.
* **BGH, Urteil vom 27.06.2024 – I ZR 14/21 („Internet-Radiorecorder II“):** Das gilt auch, wenn
  der Nutzer nur Titel auf eine Wunschliste setzt und der Dienst automatisch mitschneidet, sobald
  der Titel im angeschlossenen Radio läuft
  ([Pressemitteilung/Urteil](https://juris.bundesgerichtshof.de/cgi-bin/bgh_notp/document.py?Gericht=bgh&Art=en&Datum=2024-6-27&nr=87150)).

Damit ist die **On-Device-Aufnahme** durch den Nutzer der klar privilegierte Fall (der Nutzer
bleibt Herr des Geräts, kein Dritter speichert). Genau das ist unser Design: Aufnahme ausschließlich
lokal, kein Server, kein Account.

### 1.3 Was in der EU zusätzlich gilt

* **Privatkopie-Vergütung** (§§ 54 ff. UrhG): Der Ausgleich läuft über Geräte-/Speichermedien-
  abgaben, nicht über die App. Eine App, die selbst speichert (Cloud), wäre ein anderer Fall —
  deshalb: keine Cloud.
* **Nutzungsbedingungen der Sender** können das Aufnehmen untersagen (z. B. Pay-Radio). Das ist
  vertraglich, nicht strafrechtlich — die App sollte das in den Settings/FAQ klarstellen und
  Sender mit erkennbarem DRM/Token nicht unterstützen.
* **Keine Umgehung technischer Schutzmaßnahmen** (§ 95a UrhG): keine Token-Hacks, kein
  Header-Spoofing gegen Geo-Gates.

### 1.4 Produkt-Fußnoten (Textbausteine, englisch, für Onboarding/About)

```
RadioGrab records radio broadcasts for your own private use. Keep them private: do not share,
upload or publicly play the recordings. Radio stations and their terms of use may prohibit
recording — check before you record. RadioGrab does not bypass logins, paywalls or geo-blocks.
```

## 2. Google-Play-Konformität

Die App ist prinzipiell store-fähig, aber es gibt vier Prüfsteine:

| Thema | Regel | Konsequenz für uns |
|---|---|---|
| Foreground-Service-Typen (targetSdk ≥ 34) | Typ + passende Permission + **Erklärung im Play Console** (Beschreibung, Nutzerauswirkung, **Demo-Video**, Use-Case) ([Play Console Help](https://support.google.com/googleplay/android-developer/answer/13392821)) | `mediaPlayback` (Player) und `dataSync` (Aufnahme) erklären; Video: „Nutzer tippt Record → Notification → App im Hintergrund → Datei wächst“ |
| `dataSync`-Eignung | nur für nutzerinitiierte, wahrnehmbare, nicht aufschiebbare Vorgänge | Aufnahme = Datenübertragung + lokale Datei; Aufnahme **muss** vom Nutzer gestartet werden (kein Autostart ohne Interaktion) |
| Exakte Alarme | `USE_EXACT_ALARM` **nur** für Wecker/Kalender; sonst Ablehnung ([Policy](https://support.google.com/googleplay/android-developer/answer/16558241)) | `SCHEDULE_EXACT_ALARM` deklarieren, per `ACTION_REQUEST_SCHEDULE_EXACT_ALARM` vom Nutzer holen, Fallback auf `setAndAllowWhileIdle()` |
| IP / Device-and-Network-Abuse | keine Anleitung zu Rechtsverstößen, kein Missbrauch von Netzressourcen | Disclaimer (s. o.), Rate-Limits, kein Scraping von Katalogen, kein Umgehen von Schutzmaßnahmen |

Zusätzlich: **`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`** ist policy-restringiert („nur wenn Doze die
Kernfunktion bricht“) — bei einer Aufnahme-App ist das argumentierbar, sollte aber erklärend
begleitet werden („Recording stops when Android suspends the app“).

**Einschätzung:** Die Freigabe ist realistisch, kostet aber Review-Schleifen. Deshalb:

## 3. Distributionsstrategie (empfohlen)

1. **F-Droid + signierte APK (GitHub Releases)** — schnellster Weg, keine FGS-Erklärung, keine
   Play-IP-Reviews, passt zur freien Lizenz. Viele Radio-Apps (RadioDroid) leben genau so.
2. **Google Play** als zweiter Kanal, sobald die FGS-Erklärung + Demo-Video stehen.
3. **Kein** Play-„Internal App Sharing“-Workaround für Endnutzer.

Wichtig für F-Droid: reproduzierbare Builds, keine proprietären Blobs, **kein** Google-Cast
(optional als „play“-Flavor, wie RadioDroid es macht), keine Analytics-SDKs.

## 4. Datenschutz (DSGVO)

| Datenfluss | Bewertung | Maßnahme |
|---|---|---|
| Sender-Katalog (radio-browser.info) | IP-Übertragung an Community-Server, kein Personenbezug | User-Agent mit App-Name/Version, kein Geräte-ID, optionaler Proxy in Settings |
| Metadaten-Lookups (MusicBrainz, Deezer, AcoustID) | IP + Suchbegriffe | nur Artist/Titel senden (keine Datei), Rate-Limits, Cache, in Settings abschaltbar |
| Fingerprint-Upload (AcoustID) | Fingerprint, **nicht** Audio | Opt-in, klar benannt |
| Aufnahmen | personenbezogen möglich (Moderation, Anrufer) | Rein lokal, App-interner Speicher, keine Cloud, „Delete all recordings“-Funktion |
| Crash-Reports | – | Standard: aus; wenn an, ohne Aufnahmeinhalte/URLs |

Keine Werbung, kein Tracking, keine Account-Pflicht → Datenschutzerklärung bleibt einseitig.

## 5. Marke und Namen

„RadioGrab“ ist als Produktname unkritisch, solange keine Senderlogos als App-Icon/Store-Grafik
verwendet werden. **Sender-Favicons** in der App sind faktische Nutzung von Marken; zulässig als
vergleichende/kennzeichnende Nutzung, aber im Impressum/Disclaimer benennen
(„Station names and logos are trademarks of their owners“).

## 6. Offene Punkte für die juristische Prüfung

1. Zulässigkeit eines **Auto-Recorders mit Wunschliste** (also: „nimm jeden Titel von Sender X
   auf, den ich noch nicht habe“) — nach BGH 2024 nah dran am privilegierten Fall, aber die
   Vorselektion durch die App könnte die Zurechnung verschieben.
2. Umgang mit Sendern, deren ToS Aufnahmen ausdrücklich verbieten — Blockliste pflegen?
3. Veröffentlichung eines optionalen **LAN-Servers**: reine Privatnutzung im Heimnetz vs.
   „öffentliche Zugänglichmachung“ — technisch aufs lokale Netz begrenzen, Auth optional.
