package app.radiograb.capture

import java.io.IOException
import java.io.InputStream
import java.time.Instant
import java.time.ZoneId

/**
 * Der Kern der App: liest einen ICY-Strom, schneidet ihn frame-genau in Tracks und übergibt sie
 * an eine [TrackWriterFactory].
 *
 * Bewusste Eigenschaften:
 *  * **synchron & single-threaded** — Aufruf blockiert bis zum Stream-Ende. Der Android-Dienst
 *    startet dafür einen eigenen Thread; dadurch ist die Klasse ohne Robolectric/Instrumentation
 *    vollständig testbar.
 *  * **keine Android-Abhängigkeit** — nur `java.io`/`java.time`.
 *  * **Schreiben mit Verzögerung, wenn verfeinert wird** — im Modus `METADATA_AND_SILENCE`
 *    werden Frames bis zu `silenceSearchMs` zurückgehalten, weil der Schnittpunkt erst nach
 *    Kenntnis der *folgenden* Sekunden feststeht. Der Preis ist eine Verzögerung von ~2 s auf der
 *    Festplatte, nicht im Player.
 *
 * Zeitbasen:
 *  * `elapsedUs` = reine Audio-Zeit (Summe der Frame-Dauern), driftet nicht mit dem Netz.
 *  * `sessionStartEpochMs + elapsed` = Wanduhr-Zeit für Tag/Mitternacht/Dateinamen.
 */
class CaptureEngine(
    private val audio: InputStream,
    private val head: IcyResponseHead,
    private val station: StationRef,
    private val writerFactory: TrackWriterFactory,
    private val policy: SplitPolicy = SplitPolicy(),
    private val sessionStartEpochMs: Long = System.currentTimeMillis(),
    private val pcmDecoder: PcmDecoder? = null,
    private val events: (CaptureEvent) -> Unit = {},
    /** Laufende Nummer des ersten Titels — erlaubt fortlaufende Nummern über Reconnects hinweg. */
    private val firstTrackIndex: Int = 0,
) {

    private class BufferedFrame(
        val bytes: ByteArray,
        val header: Mp3FrameHeader,
        val startUs: Long,
        val endUs: Long,
    )

    private val pending = ArrayDeque<BufferedFrame>()
    private val results = mutableListOf<TrackResult>()

    private var elapsedUs = 0L
    private var trackStartUs = 0L
    private var trackIndex = firstTrackIndex
    private var currentFrames = 0
    private var currentFlags = TrackFlags.NONE
    private var currentInfo: TrackInfo? = null
    private var writer: TrackWriter? = null

    private var trackedRaw: String? = null

    /**
     * Titel des **geplanten** Schnitts. Bewusst getrennt von der aktuellen Ansage: zwischen
     * Planung und Ausführung können bis zu `silenceSearchMs` vergehen, in denen weitere Ansagen
     * eintreffen. Ohne diese Trennung bekäme die neue Datei den Titel des *übernächsten* Stücks.
     */
    private var cutRaw: String? = null
    private var cutParsed: ParsedTitle? = null
    private var nominalCutUs: Long? = null

    private var scheduledCutUs: Long? = null
    private var scheduledReason: CutReason? = null

    private var finished = false
    private var skippedVbrFrames = 0

    // ---- Sendungs-/Mix-Erkennung (docs/05 § 12) ----
    private val mixDetector = MixDetector()
    private var showActive = false
    private val showTracklist = mutableListOf<TracklistEntry>()

    @Volatile
    private var stopRequested = false
    private var demuxerRef: IcyDemuxer? = null

    /**
     * Bittet die Aufnahme zu beenden. Der laufende Track wird abgeschlossen (Flag
     * [TrackFlags.STOPPED_BY_USER]), [run] kehrt zurück.
     *
     * Der Aufruf blockiert nicht. Steckt der Thread gerade in einem lesenden Socket-Aufruf,
     * wirkt der Stopp, sobald dieser zurückkehrt — deshalb setzt der Aufrufer zusätzlich das
     * Socket-Read-Timeout (bzw. schließt die Verbindung).
     */
    fun stop() {
        stopRequested = true
        demuxerRef?.stop()
    }
    private val zone: ZoneId get() = policy.zone

    /** Wie viel Audio zurückgehalten wird, weil der Schnittpunkt noch offen ist. */
    private val lookaheadUs: Long
        get() = if (policy.mode == SplitMode.METADATA_AND_SILENCE && pcmDecoder != null) {
            policy.silenceSearchMs * 1000
        } else {
            0L
        }

    /** Blockiert bis der Stream endet (oder ein I/O-Fehler auftritt). */
    fun run(): SessionSummary {
        var error: String? = null
        emit(CaptureEvent.SessionStarted(head.metaInt, head.stationName ?: station.name))
        openTrack(0L, raw = null, parsed = null, reason = CutReason.SESSION_START)
        scheduleNextCut(0L)

        val assembler = Mp3FrameAssembler(object : Mp3FrameAssembler.Listener {
            override fun onFrame(header: Mp3FrameHeader, frame: ByteArray) {
                this@CaptureEngine.onFrame(header, frame)
            }
        })
        val demuxer = IcyDemuxer(audio, head.metaInt)
        demuxerRef = demuxer
        try {
            demuxer.pump(
                onAudio = { bytes, offset, length -> assembler.feed(bytes, offset, length) },
                onMetadata = { meta -> onMetadata(meta) },
            )
        } catch (e: IOException) {
            // Ein selbst ausgelöster Stopp ist kein Fehler — auch wenn der Socket dabei schließt.
            error = if (stopRequested) null else (e.message ?: "I/O error")
        } finally {
            runCatching { assembler.finish() }
            val flags = when {
                stopRequested -> TrackFlags.STOPPED_BY_USER
                error != null -> TrackFlags.TRUNCATED
                else -> TrackFlags.NONE
            }
            finishSession(flags)
        }

        return SessionSummary(
            station = station,
            metaInt = head.metaInt,
            tracks = results.toList(),
            audioBytes = demuxer.audioBytes,
            frameCount = assembler.frameCount,
            durationMs = elapsedUs / 1000,
            error = error,
            skippedVbrFrames = skippedVbrFrames,
        )
    }

    // ---------------------------------------------------------------- Frames

    private fun onFrame(header: Mp3FrameHeader, frame: ByteArray) {
        if (finished) return

        // Der erste Frame eines Streams ist manchmal ein Xing-/Info-Kopfsatz (VBR-Seek-Tabelle)
        // ohne Audiodaten. Er würde jede Dauerangabe verfälschen → verwerfen, nicht mitschreiben.
        if (trackIndex == 0 && currentFrames == 0 && Mp3FrameHeader.isVbrInfoFrame(frame)) {
            skippedVbrFrames++
            return
        }

        val startUs = elapsedUs
        val endUs = startUs + header.durationUs
        elapsedUs = endUs
        pending.addLast(BufferedFrame(frame, header, startUs, endUs))
        pump()
    }

    private fun pump() {
        var guard = 0
        while (guard++ < 32) {
            val deterministic = nextDeterministicCutUs()
            if (deterministic != null) {
                doCut(deterministic, scheduledReason ?: CutReason.FIXED_INTERVAL, continueTitle = true, refined = false)
                continue
            }
            val nominal = nominalCutUs
            if (nominal != null && elapsedUs >= nominal + lookaheadUs) {
                val snappedNominal = snapToFrameBoundary(nominal)
                val refined = refineCut(nominal) ?: snappedNominal
                doCut(refined, CutReason.TITLE_CHANGE, continueTitle = false, refined = refined != snappedNominal)
                nominalCutUs = null
                continue
            }
            break
        }
        writeThrough()
    }

    private fun nextDeterministicCutUs(): Long? {
        val scheduled = scheduledCutUs ?: return null
        if (scheduled <= trackStartUs) return null
        val boundary = pending.firstOrNull { it.startUs >= scheduled } ?: return null
        return boundary.startUs
    }

    private fun writeThrough() {
        val nominalLimit = nominalCutUs?.let { it - lookaheadUs } ?: Long.MAX_VALUE
        val limit = minOf(elapsedUs - lookaheadUs, nominalLimit)
        if (limit <= trackStartUs) return
        drainUntil(limit)
    }

    private fun drainUntil(limitUs: Long) {
        val sink = writer ?: return
        while (pending.isNotEmpty()) {
            val frame = pending.first()
            if (frame.endUs > limitUs) break
            sink.write(frame.bytes)
            currentFrames++
            pending.removeFirst()
        }
    }

    /** Rundet einen beliebigen Zeitpunkt auf den Beginn des Frames, in dem er liegt. */
    private fun snapToFrameBoundary(timeUs: Long): Long {
        if (pending.isEmpty()) return timeUs.coerceAtLeast(trackStartUs)
        var best = pending.first().startUs
        for (frame in pending) {
            if (frame.startUs <= timeUs) best = frame.startUs else break
        }
        return best.coerceAtLeast(trackStartUs)
    }

    private fun refineCut(nominalUs: Long): Long? {
        val decoder = pcmDecoder ?: return snapToFrameBoundary(nominalUs)
        val searchUs = policy.silenceSearchMs * 1000
        val from = nominalUs - searchUs
        val to = nominalUs + searchUs
        val window = pending.filter { it.endUs > from && it.startUs < to }
        if (window.isEmpty()) return snapToFrameBoundary(nominalUs)
        val windowStartUs = window.first().startUs
        val windowEndUs = window.last().endUs
        val refinedUs = SilenceRefiner(
            decoder = decoder,
            windowMs = policy.silenceWindowMs,
            prepadMs = policy.silencePrepadMs,
            postpadMs = policy.silencePostpadMs,
        )
            .refine(window.map { it.bytes }, windowStartUs, windowEndUs, policy.silenceThresholdDbfs)
            ?: return snapToFrameBoundary(nominalUs)
        return snapToFrameBoundary(refinedUs)
    }

    // ---------------------------------------------------------------- Metadaten

    private fun onMetadata(metadata: String) {
        val raw = IcyDemuxer.streamTitle(metadata)?.takeIf { it.isNotEmpty() } ?: return
        if (raw == trackedRaw) return
        val parsed = StreamTitleParser.parse(raw, head.stationName ?: station.name)
        emit(CaptureEvent.TitleChanged(raw, parsed))
        trackedRaw = raw

        if (policy.mode == SplitMode.FIXED_INTERVAL) return

        // 1) Der erste Titel nach dem Verbinden gehört zum *laufenden* Stück: übernehmen statt
        //    schneiden. (Der Rückgabewert steuert nur, ob danach noch ein Schnitt geplant wird.)
        val info = currentInfo
        var adopted = false
        if (info != null && info.rawTitle == null && nominalCutUs == null) {
            currentInfo = info.copy(rawTitle = raw, parsed = parsed)
            currentFlags = currentFlags and TrackFlags.NO_METADATA.inv()
            adopted = true
        }

        // 2) Sendung? Dann sind Titelansagen Inhalt einer Datei, nicht ihr Ende.
        if (policy.detectShows) {
            // Übergang bewerten: gab es vor dieser Ansage Stille (Musiksender) oder wurde
            // gemischt (DJ-Set)? Nur im Silence-Modus messbar, dort aber an jeder Ansage.
            // Eine Messung, zwei Verwender: der Detektor bewertet den Übergang, die Titelliste
            // merkt sich die Stille (daraus trennt [MixTailSplitter] später einen Nachlauf ab).
            val silentBefore = if (pcmDecoder != null && policy.mode == SplitMode.METADATA_AND_SILENCE) {
                silenceBefore(elapsedUs)
            } else {
                false
            }
            if (pcmDecoder != null && policy.mode == SplitMode.METADATA_AND_SILENCE && mixDetector.announcementCount > 0) {
                mixDetector.onTransition(silenceFound = silentBefore, atMs = elapsedUs / 1000)
            }
            mixDetector.onTitle(raw, parsed, elapsedUs / 1000)
            val verdict = mixDetector.verdict(elapsedUs / 1000)

            if (showActive) {
                addTracklistEntry(raw, parsed, silentBefore)
                val durationMs = (elapsedUs - trackStartUs) / 1000
                // Aufhören nur mit **positivem** Gegenbeweis (Stille zwischen Titeln, viele
                // schnelle Wechsel) — nicht schon, weil ein Sendungs-Schlüsselwort fehlt.
                val songsEvidence = verdict.signals.any {
                    it.startsWith("silent-transitions") ||
                        it.startsWith("fast-title-changes") ||
                        it.startsWith("silence-between-tracks") ||
                        it.startsWith("gap-between-titles") ||
                        it.startsWith("track-version")
                }
                val backToSongs = !verdict.isShow && songsEvidence &&
                    verdict.confidence >= policy.showMinConfidence &&
                    durationMs >= policy.showMinDurationMs
                if (backToSongs || durationMs >= policy.showMaxTrackMs) {
                    // Sendung zu Ende: jetzt (mit Verfeinerung) schneiden.
                    showActive = false
                    if (nominalCutUs == null) {
                        cutRaw = raw
                        cutParsed = parsed
                        nominalCutUs = elapsedUs
                    }
                    pump()
                }
                return
            }

            if (verdict.isShow && verdict.confidence >= policy.showMinConfidence) {
                startShow(verdict, raw, parsed, silentBefore)
                if (!adopted) pump()
                return
            }
        }

        if (adopted) return

        if (nominalCutUs == null) {
            cutRaw = raw
            cutParsed = parsed
            nominalCutUs = elapsedUs
        }
        pump()
    }

    // ---------------------------------------------------------------- Sendungen

    /** Liegt direkt vor der aktuellen Position eine Stille (Titeltrenner statt Crossfade)? */
    private fun silenceBefore(nowUs: Long): Boolean {
        if (pcmDecoder == null || pending.isEmpty()) return false
        val snapped = snapToFrameBoundary(nowUs)
        val refined = refineCut(nowUs)
        return refined != null && refined != snapped
    }

    /**
     * Übernimmt den laufenden Track als **Sendung**: keine Schnitte mehr auf Titelansagen,
     * stattdessen Zeitmarken in [showTracklist], und statt `maxTrackMs` gilt `showMaxTrackMs`.
     */
    private fun startShow(verdict: ShowVerdict, raw: String?, parsed: ParsedTitle?, silentBefore: Boolean = false) {
        showActive = true
        currentFlags = currentFlags or TrackFlags.SHOW
        val info = currentInfo
        if (info != null) {
            currentInfo = info.copy(
                kind = verdict.kind,
                rawTitle = info.rawTitle ?: raw,
                parsed = info.parsed ?: parsed,
            )
        }
        currentFlags = currentFlags and TrackFlags.NO_METADATA.inv()
        if (showTracklist.isEmpty()) {
            showTracklist += TracklistEntry(0L, currentInfo?.rawTitle, currentInfo?.parsed)
        }
        addTracklistEntry(raw, parsed, silentBefore)
        emit(CaptureEvent.ShowDetected(verdict.kind, verdict.confidence, verdict.signals))
        // Sendungsgrenze (3 h) statt Titellänge (6 min) planen.
        scheduleNextCut(trackStartUs)
    }

    private fun addTracklistEntry(raw: String?, parsed: ParsedTitle?, silentBefore: Boolean = false) {
        if (raw == null) return
        if (showTracklist.lastOrNull()?.rawTitle == raw) return
        val entry = TracklistEntry(
            offsetMs = (elapsedUs - trackStartUs) / 1000,
            rawTitle = raw,
            parsed = parsed,
            silentBefore = silentBefore,
        )
        showTracklist += entry
        emit(CaptureEvent.TracklistEntryAdded(entry))
    }

    // ---------------------------------------------------------------- Schnitte

    private fun doCut(cutUs: Long, reason: CutReason, continueTitle: Boolean, refined: Boolean) {
        val effective = cutUs.coerceAtLeast(trackStartUs)
        if (effective <= trackStartUs && currentFrames == 0) return
        drainUntil(effective)

        var extraFlags = reasonFlag(reason)
        if (refined) extraFlags = extraFlags or TrackFlags.SILENCE_REFINED
        val previous = currentInfo
        finalizeCurrent(effective, extraFlags)

        trackIndex++
        val nextRaw = if (continueTitle) previous?.rawTitle else cutRaw
        val nextParsed = if (continueTitle) previous?.parsed else cutParsed
        cutRaw = null
        cutParsed = null
        openTrack(effective, nextRaw, nextParsed, reason)
        scheduleNextCut(effective)
    }

    private fun finalizeCurrent(endUs: Long, extraFlags: Int): TrackResult? {
        val info = currentInfo
        val sink = writer
        writer = null
        if (info == null || sink == null) return null
        if (currentFrames == 0) {
            sink.abort()
            return null
        }
        val durationUs = endUs - trackStartUs
        val durationMs = durationUs / 1000
        var flags = currentFlags or extraFlags
        if (durationUs < policy.minTrackMs * 1000) flags = flags or TrackFlags.JINGLE
        // Einträge hinter dem Dateiende gehören schon zum Folgetitel: Sie stehen zwar in der
        // Titelliste der Sendung, aber ihre Sekunden liegen nicht in dieser Datei.
        val tracklist = if (TrackFlags.has(flags, TrackFlags.SHOW)) {
            showTracklist.filter { it.offsetMs < durationMs }
        } else {
            emptyList()
        }
        val bytes = sink.finish(info, durationMs, tracklist)
        // Die Senke darf die Dauer korrigieren (Nachlauf einer Sendung abgetrennt).
        val writtenDurationMs = sink.effectiveDurationMs ?: durationMs
        val result = TrackResult(
            info = info,
            endElapsedMs = endUs / 1000,
            durationMs = writtenDurationMs,
            bytes = bytes,
            frameCount = currentFrames,
            flags = flags,
            fileName = sink.fileName,
            tracklist = tracklist,
            extraFiles = sink.extraFiles,
        )
        results += result
        emit(CaptureEvent.TrackFinished(result))
        return result
    }

    private fun openTrack(atUs: Long, raw: String?, parsed: ParsedTitle?, reason: CutReason) {
        trackStartUs = atUs
        currentFrames = 0
        showActive = false
        showTracklist.clear()
        currentFlags = if (raw == null) TrackFlags.NO_METADATA else TrackFlags.NONE
        val info = TrackInfo(
            index = trackIndex,
            startElapsedMs = atUs / 1000,
            startEpochMs = sessionStartEpochMs + atUs / 1000,
            station = station,
            rawTitle = raw,
            parsed = parsed,
            openedBy = reason,
            // `icy-genre` gilt für den ganzen Sender und damit für jeden Einzeltitel (docs/05).
            stationGenre = head.genre,
        )
        currentInfo = info
        writer = writerFactory.open(info)
        emit(CaptureEvent.TrackStarted(info))
    }

    /**
     * Nächster *deterministischer* Schnitt (im Voraus bekannt): festes Intervall, Sicherheitsgrenze,
     * Tagesgrenze. Titelwechsel laufen separat über [nominalCutUs], weil sie eine Verfeinerung
     * brauchen.
     */
    private fun scheduleNextCut(fromUs: Long) {
        var bestUs: Long? = null
        var bestReason: CutReason? = null

        fun consider(us: Long, reason: CutReason) {
            if (us <= fromUs) return
            val current = bestUs
            if (current == null || us < current) {
                bestUs = us
                bestReason = reason
            }
        }

        if (policy.mode == SplitMode.FIXED_INTERVAL) {
            consider(fromUs + policy.fixedIntervalMs * 1000, CutReason.FIXED_INTERVAL)
            if (policy.maxTrackMs > 0) consider(fromUs + policy.maxTrackMs * 1000, CutReason.MAX_DURATION)
        } else {
            // Maximale Trackdauer nur bei Modi mit Titelwechseln: sie verhindert, dass ein Sender,
            // der stundenlang denselben Titel meldet, eine Riesen-Datei erzeugt. In einer Sendung
            // gilt die deutlich größere Sendungsgrenze — sonst würde ein DJ-Set zerhackt.
            val maxMs = if (showActive) policy.showMaxTrackMs else policy.maxTrackMs
            if (maxMs > 0) consider(fromUs + maxMs * 1000, CutReason.MAX_DURATION)
        }

        if (policy.splitAtDayBoundary) {
            val startEpochMs = sessionStartEpochMs + fromUs / 1000
            val nextMidnight = nextMidnightEpochMs(startEpochMs, zone)
            consider((nextMidnight - sessionStartEpochMs) * 1000, CutReason.DAY_BOUNDARY)
        }

        scheduledCutUs = bestUs
        scheduledReason = bestReason
    }

    private fun finishSession(extraFlags: Int) {
        if (finished) return
        finished = true

        // Ein noch offener Titelwechsel (im Silence-Modus wird er bis zu `silenceSearchMs`
        // zurückgehalten) muss am Stream-Ende ausgewertet werden — sonst ginge der letzte
        // Titelwechsel verloren.
        val openCut = nominalCutUs
        if (openCut != null) {
            val snapped = snapToFrameBoundary(openCut)
            val refined = refineCut(openCut) ?: snapped
            if (refined > trackStartUs) {
                doCut(refined, CutReason.TITLE_CHANGE, continueTitle = false, refined = refined != snapped)
            }
            nominalCutUs = null
            cutRaw = null
            cutParsed = null
        }

        drainUntil(Long.MAX_VALUE)
        finalizeCurrent(elapsedUs, extraFlags)
        writer = null
    }

    private fun reasonFlag(reason: CutReason): Int = when (reason) {
        CutReason.SESSION_START, CutReason.TITLE_CHANGE -> TrackFlags.NONE
        CutReason.FIXED_INTERVAL -> TrackFlags.FIXED_INTERVAL
        CutReason.MAX_DURATION -> TrackFlags.MAX_DURATION
        CutReason.DAY_BOUNDARY -> TrackFlags.DAY_BOUNDARY
    }

    private fun emit(event: CaptureEvent) {
        runCatching { events(event) }
    }

    companion object {
        /** Nächste lokale Mitternacht **nach** [epochMs] (DST-sicher über `atStartOfDay`). */
        @JvmStatic
        fun nextMidnightEpochMs(epochMs: Long, zone: ZoneId): Long {
            val date = Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate()
            return date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        }
    }
}
