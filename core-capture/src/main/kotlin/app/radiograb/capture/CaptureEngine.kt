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
    private var pendingRaw: String? = null
    private var pendingParsed: ParsedTitle? = null
    private var nominalCutUs: Long? = null

    private var scheduledCutUs: Long? = null
    private var scheduledReason: CutReason? = null

    private var finished = false
    private var skippedVbrFrames = 0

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
                pendingRaw = null
                pendingParsed = null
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
        val refinedUs = SilenceRefiner(decoder, policy.silenceWindowMs)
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

        val info = currentInfo
        // Der erste Titel nach dem Verbinden gehört zum *laufenden* Stück: übernehmen statt schneiden.
        if (info != null && info.rawTitle == null && currentFrames >= 0 && nominalCutUs == null) {
            currentInfo = info.copy(rawTitle = raw, parsed = parsed)
            currentFlags = currentFlags and TrackFlags.NO_METADATA.inv()
            return
        }

        if (nominalCutUs == null) nominalCutUs = elapsedUs
        pendingRaw = raw
        pendingParsed = parsed
        pump()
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
        val nextRaw = if (continueTitle) previous?.rawTitle else pendingRaw
        val nextParsed = if (continueTitle) previous?.parsed else pendingParsed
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
        val bytes = sink.finish(info, durationUs / 1000)
        var flags = currentFlags or extraFlags
        if (durationUs < policy.minTrackMs * 1000) flags = flags or TrackFlags.JINGLE
        val result = TrackResult(
            info = info,
            endElapsedMs = endUs / 1000,
            durationMs = durationUs / 1000,
            bytes = bytes,
            frameCount = currentFrames,
            flags = flags,
            fileName = sink.fileName,
        )
        results += result
        emit(CaptureEvent.TrackFinished(result))
        return result
    }

    private fun openTrack(atUs: Long, raw: String?, parsed: ParsedTitle?, reason: CutReason) {
        trackStartUs = atUs
        currentFrames = 0
        currentFlags = if (raw == null) TrackFlags.NO_METADATA else TrackFlags.NONE
        val info = TrackInfo(
            index = trackIndex,
            startElapsedMs = atUs / 1000,
            startEpochMs = sessionStartEpochMs + atUs / 1000,
            station = station,
            rawTitle = raw,
            parsed = parsed,
            openedBy = reason,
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
            // der stundenlang denselben Titel meldet, eine Riesen-Datei erzeugt.
            if (policy.maxTrackMs > 0) consider(fromUs + policy.maxTrackMs * 1000, CutReason.MAX_DURATION)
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
