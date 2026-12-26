package app.radiograb.capture

/**
 * Erkennt, ob ein Sender gerade **einzelne Titel** oder eine **durchgehende Sendung** spielt —
 * also ein DJ-Set, eine Mix-Show, ein Podcast, eine Live-Übertragung aus dem Club.
 *
 * Warum das ein eigener Baustein ist: Ein DJ-Set besteht aus 20–40 Titeln, die *ineinander* laufen.
 * Wer jede angekündigte Nummer als eigenen Track schneidet, zerlegt die Kunstform in Schnipsel mit
 * Crossfade-Resten am Anfang und Ende — und der Nutzer bekommt 40 unbrauchbare Dateien statt eines
 * 2-Stunden-Mixes. Umgekehrt darf ein normaler Musiksender nicht plötzlich zu einer Riesendatei
 * werden, nur weil zwei Titel zufällig 7 Minuten lang sind.
 *
 * Der Detektor arbeitet **nur auf Beobachtungen**, die im Aufnahme-Kern ohnehin anfallen
 * (Titelansagen, Abstände, ob an einem Übergang Stille war), und ist damit ohne Netz, ohne
 * ML-Modell und ohne Stations-API reproduzierbar. Ergebnis ist ein [ShowVerdict] mit Konfidenz
 * und einer nachvollziehbaren Begründung — die Engine entscheidet daraus, ob sie schneidet.
 *
 * ```kotlin
 * val detector = MixDetector()
 * detector.onTitle("Essential Mix - Pete Tong", parsed, atMs = 0)
 * detector.onTransition(silenceFound = false, atMs = 3_600_000)
 * val verdict = detector.verdict(nowMs = 4_000_000)   // kind=MIX, confidence≈1.0
 * ```
 */
enum class ShowKind {
    /** Einzelne Titel — Standardfall. */
    SONGS,

    /** DJ-Set / Mix-Show / durchgehender Musikblock (Crossfades, lange Übergänge). */
    MIX,

    /** Wort-/Magazin-/Podcast-Sendung: eine Datei, aber ohne Musik-Crossfades. */
    SHOW,
}

/** Ergebnis der Erkennung: Art, Konfidenz und die Signale, die dazu geführt haben. */
data class ShowVerdict(
    val kind: ShowKind,
    /** Konfidenz in [kind], immer ≥ 0,5. */
    val confidence: Double,
    /** Kurze, UI-taugliche Begründung („show-keyword“, „crossfades“, …). */
    val signals: List<String> = emptyList(),
) {
    val isShow: Boolean get() = kind != ShowKind.SONGS

    override fun toString(): String = "ShowVerdict(${kind.name.lowercase()} %.2f %s)".format(confidence, signals)
}

/**
 * Schwellen und Zeitfenster der Erkennung. Defaults sind auf reale Sender abgestimmt:
 * ein Titel, der 6 Minuten ohne Ansage läuft, ist bei Musiksendern normal; ein Titel, der
 * 20 Minuten unverändert gemeldet wird, ist praktisch immer eine Sendung.
 */
data class MixDetectorConfig(
    /** Beobachtungen älter als das zählen nicht mehr (Sendungen wechseln, Titel auch). */
    val windowMs: Long = 30 * 60_000,
    /** Ab hier gilt ein Abstand zwischen Ansagen als „Sendungs-Track“. */
    val longGapMs: Long = 6 * 60_000,
    /** So lange unveränderter Titel ⇒ sichere Sendung. */
    val staticTitleMs: Long = 20 * 60_000,
    /** Fenster und Anzahl für die Gegenprobe „normaler Musiksender“. */
    val fastChangeWindowMs: Long = 20 * 60_000,
    val fastChangeCount: Int = 6,
    /** Ab dieser Punktzahl gilt es als Sendung. */
    val threshold: Double = 0.6,
)

/**
 * Sammelt Beobachtungen und bewertet sie gewichtet. Alle Signale sind additiv; die Summe wird auf
 * 0…1 begrenzt. Bewusst **erklärbar**: [ShowVerdict.signals] nennt jedes Signal, damit die App es
 * im UI zeigen und der Nutzer die Automatik überstimmen kann.
 */
class MixDetector(
    private val config: MixDetectorConfig = MixDetectorConfig(),
) {

    private data class Announcement(val raw: String?, val parsed: ParsedTitle?, val atMs: Long)

    private data class Transition(val atMs: Long, val silenceFound: Boolean, val gapMs: Long)

    private val announcements = ArrayDeque<Announcement>()
    private val transitions = ArrayDeque<Transition>()
    private var lastTransitionMs: Long = 0

    /** Anzahl der bisherigen Titelansagen (auch innerhalb einer Sendung). */
    var announcementCount: Int = 0
        private set

    fun onTitle(raw: String?, parsed: ParsedTitle?, atMs: Long) {
        announcementCount++
        announcements.addLast(Announcement(raw, parsed, atMs))
        trim(atMs)
    }

    /**
     * Übergang zwischen zwei Titeln: gab es an der Schnittstelle Stille?
     * Bei einem DJ-Set wird durchgehend gemischt — es gibt keine Stille (Signal *für* Mix).
     * Bei einem normalen Sender steht zwischen zwei Titeln fast immer ein kurzer Moment Ruhe.
     *
     * Der Abstand zum vorherigen Titel wird aus den Ansagen abgeleitet, [atMs] ist die Audio-Zeit
     * der Schnittstelle.
     */
    fun onTransition(silenceFound: Boolean, atMs: Long) {
        // Abstand zum **vorigen** Titel: die letzte Ansage, die älter ist als dieser Übergang.
        // Die Reihenfolge der Aufrufe (onTitle/onTransition) darf dabei keine Rolle spielen.
        val reference = announcements.filter { it.atMs < atMs }.lastOrNull()?.atMs
            ?: announcements.firstOrNull()?.atMs
            ?: atMs
        val gapMs = atMs - reference
        transitions.addLast(Transition(atMs, silenceFound, gapMs))
        lastTransitionMs = atMs
        trim(atMs)
    }

    /** Aktueller Stand. [nowMs] ist die Audio-Zeit seit Sitzungsbeginn. */
    fun verdict(nowMs: Long): ShowVerdict {
        trim(nowMs)
        var score = 0.0
        val signals = mutableListOf<String>()

        // 1) Titel selbst: Sendungsname oder Track-Version?
        val latest = announcements.lastOrNull()
        if (latest != null) {
            val text = (latest.raw ?: "").lowercase()
            val trackVersion = MixKeywords.trackVersion.firstOrNull { text.contains(it) }
            val showKeyword = MixKeywords.strong.firstOrNull { text.contains(it) }
            val liveKeyword = if (showKeyword == null) MixKeywords.live.firstOrNull { text.contains(it) } else null
            if (showKeyword != null && trackVersion == null) {
                // „Essential Mix“, „DJ Set“, „Podcast“ … — allein schon entscheidend.
                score += 0.60
                signals += "show-keyword:$showKeyword"
            } else if (liveKeyword != null && trackVersion == null) {
                // „Live at …“ kann auch ein Songtitel sein → nur starkes Indiz, keine Entscheidung.
                score += 0.40
                signals += "live-keyword:$liveKeyword"
            }
            if (trackVersion != null) {
                score -= 0.35
                signals += "track-version:$trackVersion"
            }
            if (trackVersion == null && looksLikeTracklist(latest.raw)) {
                score += 0.30
                signals += "tracklist-format"
            }
        }

        // 2) Übergänge: Crossfades (Set) oder Stille (Musiksender)?
        //
        // Entscheidend ist der **letzte** Übergang: endet eine Sendung, steht ab dann wieder eine
        // Pause zwischen den Titeln — auch wenn davor 20 Übergänge gemischt waren.
        if (transitions.isNotEmpty()) {
            val recent = transitions.takeLast(3)
            val recentSilent = recent.count { it.silenceFound }
            val withoutSilence = transitions.count { !it.silenceFound }
            val ratio = withoutSilence.toDouble() / transitions.size
            if (recentSilent >= 1) {
                score -= 0.30
                signals += "silence-between-tracks"
                if (recentSilent >= 2) {
                    score -= 0.20
                    signals += "silent-transitions($recentSilent)"
                }
            } else if (transitions.size >= 2 && ratio >= 0.7) {
                score += 0.35
                signals += "crossfades"
            }
        }

        // 3) Abstände: lange Titel sind ein Sendungsindiz …
        val gaps = transitions.map { it.gapMs }.filter { it > 0 }.sorted()
        if (gaps.isNotEmpty()) {
            val median = gaps[gaps.size / 2]
            if (median >= config.longGapMs) {
                score += 0.25
                signals += "long-tracks"
            }
        }

        // … und aufeinanderfolgende Übergänge **mit** Stille sind das sicherste Gegenzeichen:
        // ein Musiksender legt zwischen zwei Titeln eine Pause ein, ein DJ-Set nicht.
        var consecutiveSilent = 0
        for (transition in transitions.reversed()) {
            if (!transition.silenceFound) break
            consecutiveSilent++
        }
        if (consecutiveSilent >= 2) {
            score -= 0.50
            signals += "silent-transitions($consecutiveSilent)"
        }

        // … viele Ansagen in kurzer Zeit sind die Gegenprobe (normaler Musiksender).
        val fastWindowStart = nowMs - config.fastChangeWindowMs
        val recentAnnouncements = announcements.count { it.atMs >= fastWindowStart }
        if (recentAnnouncements >= config.fastChangeCount) {
            score -= 0.35
            signals += "fast-title-changes($recentAnnouncements)"
        }

        // 4) Läuft der gemeldete Titel unverändert? Dann ist es die Sendung selbst.
        val lastAnnouncement = latest?.atMs
        if (lastAnnouncement != null) {
            val unchangedMs = nowMs - lastAnnouncement
            if (unchangedMs >= config.staticTitleMs) {
                score += 0.30
                signals += "static-title"
                // Wenn es in dieser Zeit **keinen** einzigen Übergang gab, verhält sich der Sender
                // nicht wie ein Musiksender mit Einzeltiteln — das ist der entscheidende Hinweis.
                if (transitions.isEmpty()) {
                    score += 0.30
                    signals += "no-title-changes"
                }
            }
        }

        score = score.coerceIn(0.0, 1.0)
        val isShow = score >= config.threshold
        val confidence = if (isShow) score.coerceAtLeast(0.5) else (1.0 - score).coerceAtLeast(0.5)
        val kind = when {
            !isShow -> ShowKind.SONGS
            isTalk(latest?.raw) -> ShowKind.SHOW
            else -> ShowKind.MIX
        }
        return ShowVerdict(kind = kind, confidence = confidence, signals = signals)
    }

    /** Vergisst Beobachtungen, die älter als das Fenster sind. */
    private fun trim(nowMs: Long) {
        val oldest = nowMs - config.windowMs
        while (announcements.isNotEmpty() && announcements.first().atMs < oldest) announcements.removeFirst()
        while (transitions.isNotEmpty() && transitions.first().atMs < oldest) transitions.removeFirst()
    }

    /** `12:34 Artist - Track`, `[03] Artist - Track`, `01. Artist - Track` … */
    private fun looksLikeTracklist(raw: String?): Boolean {
        if (raw == null) return false
        val text = raw.trim()
        val timestamped = Regex("""^\d{1,2}:\d{2}(:\d{2})?\s+\S""").containsMatchIn(text)
        val numbered = Regex("""^[\[(]\d{1,3}[\])]\s+\S""").containsMatchIn(text) ||
            Regex("""^\d{1,3}[.)]\s+\S""").containsMatchIn(text)
        return timestamped || numbered
    }

    private fun isTalk(raw: String?): Boolean {
        val text = (raw ?: "").lowercase()
        return MixKeywords.talk.any { text.contains(it) }
    }
}

/** Schlüsselwörter, getrennt nach „Sendung“ und „nur eine Track-Version“. */
object MixKeywords {

    /**
     * Sendungs-/Set-Indikatoren. Bewusst mehrwortig, damit ein Songtitel wie „Mix“ oder
     * „Set“ allein nichts auslöst.
     */
    val strong: List<String> = listOf(
        "dj set", "live set", "essential mix", "guest mix", "in the mix", "mix show",
        "mix session", "radio show", "radioshow", "podcast", "residency", "takeover",
        "back to back", "b2b", "all night long", "club night", "club set", "album playback",
        "the album", "hour 1", "hour 2", "part 1", "part 2", "set of the day", "exclusive mix",
        "afterhour", "recorded live",
    )

    /**
     * „Live at/from …“ ist ein starker Hinweis auf ein Set — aber auch ein plausibler **Songtitel**
     * („Live at Leeds“). Deshalb nur ein halbes Signal, das allein nicht reicht.
     */
    val live: List<String> = listOf("live at", "live from", "live @", "live set at")

    /**
     * Gegenprobe: Diese Zusätze gehören zu **einzelnen** Titeln, nicht zu Sendungen.
     * Ohne diese Liste würde „So What (Extended Mix)“ jede Menge Fehlalarme auslösen.
     */
    val trackVersion: List<String> = listOf(
        "extended mix", "club mix", "original mix", "radio edit", "remix", " rmx", "dub mix",
        "instrumental", "vocal mix", "acoustic version", "remaster", "bootleg", "mashup",
        "radio version", "single version", "live version",
    )

    /** Wortlastige Sendungen (für die Unterscheidung MIX vs. SHOW). */
    val talk: List<String> = listOf(
        "podcast", "radio show", "radioshow", "talk", "interview", "magazine", "news",
        "wortsendung", "feature", "reportage",
    )
}
