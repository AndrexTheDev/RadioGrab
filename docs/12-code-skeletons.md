# 12 — Code-Skelette (kopierfähig, Kotlin)

Diese Snippets sind bewusst kompakt und ohne Framework-Zwang. Sie sind als Startpunkt für
`:core:capture` gedacht und sollen von Tests begleitet werden, nicht als fertige Produktion gelten.

> **Aktueller Stand:** Der Aufnahme-Kern (ICY-Demuxer, Frame-Splitter, Stille-Verfeinerung,
> ID3v2.3-Writer, Dateibenennung, Engine) ist inzwischen **implementiert und getestet** — siehe
> [`core-capture/`](../core-capture/README.md). Die Skelette hier bleiben als Lehrfassung für die
> noch offenen Teile (Transport, Service, MediaStore, Player) erhalten; bei Widersprüchen gilt der
> Code in `core-capture/`.

## 1. Manifest (Auszug)

```xml
<manifest xmlns:android="http://schemas.android.com/apk/res/android">

    <uses-permission android:name="android.permission.INTERNET" />
    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
    <uses-permission android:name="android.permission.WAKE_LOCK" />
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PROCESSING" />
    <uses-permission android:name="android.permission.SCHEDULE_EXACT_ALARM" />
    <uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED" />
    <uses-permission android:name="android.permission.RUN_USER_INITIATED_JOBS" />
    <!-- Bewusst NICHT: USE_EXACT_ALARM, RECORD_AUDIO, WRITE_EXTERNAL_STORAGE -->

    <application
        android:name=".App"
        android:networkSecurityConfig="@xml/network_security_config"
        android:enableOnBackInvokedCallback="true">

        <service
            android:name=".playback.PlaybackService"
            android:exported="true"
            android:foregroundServiceType="mediaPlayback">
            <intent-filter>
                <action android:name="androidx.media3.session.MediaSessionService" />
            </intent-filter>
        </service>

        <service
            android:name=".record.RecordingService"
            android:exported="false"
            android:foregroundServiceType="dataSync" />

        <service
            android:name=".record.RecordJobService"
            android:exported="false"
            android:permission="android.permission.BIND_JOB_SERVICE" />

        <service
            android:name=".post.PostProcessService"
            android:exported="false"
            android:foregroundServiceType="mediaProcessing" />

        <receiver android:name=".schedule.ScheduleReceiver" android:exported="false">
            <intent-filter>
                <action android:name="android.intent.action.BOOT_COMPLETED" />
                <action android:name="android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED" />
            </intent-filter>
        </receiver>

        <meta-data android:name="com.google.android.gms.car.application"
                   android:resource="@xml/automotive_app_desc" />
    </application>
</manifest>
```

`res/xml/automotive_app_desc.xml`:
```xml
<automotiveApp><uses name="media"/></automotiveApp>
```

## 2. ICY-Verbindung (Statuszeile `ICY` inklusive)

```kotlin
class IcyConnection(
    private val host: String,
    private val port: Int,
    private val path: String,
    private val tls: Boolean,
    private val userAgent: String,
) : Closeable {

    lateinit var socket: Socket; private set
    val headers = linkedMapOf<String, String>()

    fun open(readTimeoutMs: Int = 30_000) {
        val raw = if (tls) {
            (SSLSocketFactory.getDefault() as SSLSocketFactory)
                .createSocket(host, port).also { s ->
                    (s as SSLSocket).startHandshake()
                    require(HttpsURLConnection.getDefaultHostnameVerifier().verify(host, s.session)) {
                        "TLS hostname mismatch for $host"
                    }
                }
        } else Socket()
        if (!tls) raw.connect(InetSocketAddress(host, port), 15_000)
        raw.soTimeout = readTimeoutMs
        raw.tcpNoDelay = true
        socket = raw

        raw.getOutputStream().bufferedWriter(Charsets.ISO_8859_1).use { w ->
            w.write("GET $path HTTP/1.1\r\n")
            w.write("Host: $host\r\n")
            w.write("User-Agent: $userAgent\r\n")
            w.write("Icy-MetaData: 1\r\n")
            w.write("Accept: */*\r\n")
            w.write("Connection: close\r\n\r\n")
            w.flush()
        }
        parseResponseHead(raw.getInputStream())
    }

    private fun parseResponseHead(input: InputStream) {
        // Statuszeile: entweder "HTTP/1.x 200 OK" oder "ICY 200 OK"
        var line = readLine(input) ?: error("empty response")
        val status = line.split(' ')
        require(status.size >= 2 && status[1] == "200") { "Bad status line: $line" }
        while (true) {
            line = readLine(input) ?: break
            if (line.isEmpty()) break
            val idx = line.indexOf(':')
            if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] =
                line.substring(idx + 1).trim()
        }
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c == -1) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
        }
    }

    val metaInt: Int get() = headers["icy-metaint"]?.toIntOrNull() ?: 0
    val name: String? get() = headers["icy-name"]
    val bitrateKbps: Int? get() = headers["icy-br"]?.toIntOrNull()
    val contentType: String? get() = headers["content-type"]
    val audio: InputStream get() = socket.getInputStream()

    override fun close() = runCatching { socket.close() }.let { }
}
```

## 3. ICY-Demuxer

```kotlin
class IcyDemuxer(
    private val input: InputStream,
    private val metaInt: Int,
    private val onAudio: (ByteArray, Int) -> Unit,
    private val onMeta: (String) -> Unit,
) {
    fun pump() {
        val buf = ByteArray(16 * 1024)
        var untilMeta = metaInt
        while (true) {
            val want = if (metaInt > 0) minOf(untilMeta, buf.size) else buf.size
            val n = input.read(buf, 0, want)
            if (n < 0) return
            if (n == 0) continue
            onAudio(buf, n)
            if (metaInt <= 0) continue

            untilMeta -= n
            if (untilMeta == 0) {
                val lenByte = input.read()
                if (lenByte < 0) return
                val len = (lenByte and 0xFF) * 16
                if (len > 0) {
                    val raw = ByteArray(len)
                    var off = 0
                    while (off < len) {
                        val r = input.read(raw, off, len - off)
                        if (r < 0) return
                        off += r
                    }
                    onMeta(decodeIcyString(raw))
                }
                untilMeta = metaInt
            }
        }
    }

    private fun decodeIcyString(raw: ByteArray): String {
        val end = raw.indexOf(0.toByte()).let { if (it < 0) raw.size else it }
        val slice = raw.copyOfRange(0, end)
        val utf8 = slice.toString(Charsets.UTF_8)
        return if (utf8.contains('\uFFFD')) slice.toString(Charsets.ISO_8859_1) else utf8
    }
}

fun parseStreamTitle(meta: String): String? =
    Regex("""StreamTitle='(.*?)';""").find(meta)?.groupValues?.get(1)?.trim()
```

## 4. MP3-Frame-Assembler + Datei-Sink

```kotlin
class Mp3FrameSplitter(
    private val onFrame: (frame: ByteArray) -> Unit,
) {
    private val pending = ArrayDeque<Byte>()
    fun feed(buf: ByteArray, len: Int) {
        for (i in 0 until len) pending.addLast(buf[i])
        while (pending.size >= 5) {
            val head = peekInt(4)
            val frameLen = Mp3Header.frameLength(head)
            if (!Mp3Header.isSync(head) || frameLen <= 0 || frameLen > 8192) {
                pending.removeFirst(); continue            // Junk verwerfen
            }
            if (pending.size < frameLen) return            // unvollständig -> warten
            val frame = ByteArray(frameLen) { pending.removeFirst() }
            onFrame(frame)
        }
    }
    private fun peekInt(n: Int): Int {
        var v = 0
        pending.take(n).forEach { v = (v shl 8) or (it.toInt() and 0xFF) }
        return v
    }
}
```

```kotlin
class TrackFileSink(
    private val dir: File,
    private val namer: (TrackStart) -> String,
) : Closeable {
    private var out: FileOutputStream? = null
    private var tmp: File? = null
    fun begin(start: TrackStart) {
        val name = namer(start)
        tmp = File(dir, "$name.part")
        out = FileOutputStream(tmp)
    }
    fun write(frame: ByteArray) { out!!.write(frame) }
    fun end(finalFile: File?) {
        out?.flush(); out?.fd?.sync(); out?.close(); out = null
        val t = tmp ?: return
        val target = finalFile ?: File(dir, t.name.removeSuffix(".part"))
        target.delete()
        check(t.renameTo(target)) { "rename failed: $t -> $target" }
    }
    override fun close() { out?.close(); out = null }
}
```

## 5. Stille-Suche (Refinement)

```kotlin
class SilenceRefiner(private val decoder: (ByteArray) -> ShortArray) { // frames -> PCM mono 16-bit

    fun refine(aroundFrames: List<ByteArray>, approxCutMs: Long, searchMs: Long = 2_000,
               thresholdDbfs: Double = -45.0): Long {
        val pcm = aroundFrames.flatMap { decoder(it).asIterable() }.toShortArray()
        val window = 20 // ms
        val samplesPerWindow = 44 * window / 2                       // 44.1 kHz mono
        var bestStart = -1; var bestLen = 0; var runStart = -1
        var i = 0
        while (i + samplesPerWindow <= pcm.size) {
            val rms = rms(pcm, i, samplesPerWindow)
            val db = 20 * log10(max(rms, 1e-6))
            if (db < thresholdDbfs) { if (runStart < 0) runStart = i } else if (runStart >= 0) {
                if (i - runStart > bestLen) { bestLen = i - runStart; bestStart = runStart }
                runStart = -1
            }
            i += samplesPerWindow
        }
        if (bestStart < 0) return approxCutMs
        val centerSample = bestStart + bestLen / 2
        return centerSample * 1000L / 44_100
    }
    private fun rms(s: ShortArray, off: Int, n: Int): Double {
        var acc = 0.0; for (k in off until off + n) { val v = s[k] / 32768.0; acc += v * v }
        return sqrt(acc / n)
    }
}
```

> Der Decoder-Callback nutzt `MediaCodec("audio/mpeg")` (Plattform) — siehe Kapitel 04.3 für das
> Setup; das Rendern in eine `ShortArray` ist ein reiner `MediaCodec` → PCM-Pfad ohne `AudioTrack`.

## 6. ID3v2.3-Writer (mit Padding, ohne Rewrite)

```kotlin
object Id3v23 {

    private fun synchsafe(n: Int) = byteArrayOf(
        ((n ushr 21) and 0x7F).toByte(), ((n ushr 14) and 0x7F).toByte(),
        ((n ushr 7) and 0x7F).toByte(), (n and 0x7F).toByte())

    private fun u32(n: Int) = byteArrayOf(
        ((n ushr 24) and 0xFF).toByte(), ((n ushr 16) and 0xFF).toByte(),
        ((n ushr 8) and 0xFF).toByte(), (n and 0xFF).toByte())

    private fun utf16(s: String) =
        byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + s.toByteArray(Charsets.UTF_16LE)

    private fun frame(id: String, body: ByteArray): ByteArray =
        id.toByteArray(Charsets.ISO_8859_1) + u32(body.size) + byteArrayOf(0, 0) + body

    fun text(id: String, value: String) = frame(id, byteArrayOf(0x01) + utf16(value) + byteArrayOf(0, 0))

    fun comment(text: String, lang: String = "eng", desc: String = "") =
        frame("COMM", byteArrayOf(0x01) + lang.toByteArray(Charsets.ISO_8859_1) +
            utf16(desc) + byteArrayOf(0, 0) + utf16(text) + byteArrayOf(0, 0))

    fun userText(desc: String, value: String) =
        frame("TXXX", byteArrayOf(0x01) + utf16(desc) + byteArrayOf(0, 0) + utf16(value) + byteArrayOf(0, 0))

    fun cover(jpeg: ByteArray, mime: String = "image/jpeg") =
        frame("APIC", byteArrayOf(0x00) + mime.toByteArray(Charsets.ISO_8859_1) + byteArrayOf(0) +
            byteArrayOf(0x03) + byteArrayOf(0) + jpeg)   // Typ 3 = Front Cover

    /** Schreibt Header + Frames + Padding. size umfasst Padding. */
    fun write(out: OutputStream, frames: List<ByteArray>, reserveBytes: Int = 64 * 1024) {
        val body = frames.fold(ByteArray(0)) { acc, f -> acc + f }
        val pad = maxOf(0, reserveBytes - body.size)
        val total = body.size + pad
        out.write("ID3".toByteArray(Charsets.ISO_8859_1))
        out.write(byteArrayOf(0x03, 0x00, 0x00))      // v2.3.0, keine Flags
        out.write(synchsafe(total))
        out.write(body)
        if (pad > 0) out.write(ByteArray(pad))
    }

    fun build(meta: TrackMeta, jpeg: ByteArray?): List<ByteArray> = buildList {
        add(text("TIT2", meta.title))
        meta.artist?.let { add(text("TPE1", it)) }
        meta.album?.let { add(text("TALB", it)) }
        add(text("TPE2", meta.albumArtist ?: meta.artist ?: "Various Artists"))
        meta.year?.let { add(text("TYER", it.toString())) }
        add(text("TRCK", meta.trackNo.toString()))
        meta.genre?.let { add(text("TCON", it)) }
        add(comment("Recorded from ${meta.stationName}, ${meta.recordedAt}"))
        add(userText("RADIO_STATION", meta.stationName))
        add(userText("STREAM_URL", meta.streamUrl))
        meta.rawTitle?.let { add(userText("RAW_STREAM_TITLE", it)) }
        jpeg?.let { add(cover(it)) }
    }
}
```

Nutzung im Recorder (Frame 1 = Tag, dann sofort Audio-Frames):

```kotlin
FileOutputStream(file).use { fos ->
    Id3v23.write(fos, Id3v23.build(meta, jpeg), reserveBytes = 64 * 1024)
    sink.copyFramesInto(fos)                    // MP3-Frames der Aufnahme
}
```

## 7. RecordingService (dataSync + onTimeout)

```kotlin
class RecordingService : Service() {

    private val engine by lazy { (application as App).captureEngine }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startInForeground()
        when (intent?.action) {
            ACTION_START -> scope.launch { engine.start(intent.getStringExtra(EXTRA_STATION)!!) }
            ACTION_STOP  -> { engine.stopAll(); stopSelfSafely() }
            ACTION_PAUSE -> engine.pauseAll()
        }
        return START_STICKY
    }

    private fun startInForeground() {
        val notification = Notifications.recording(this, engine.snapshot())
        ServiceCompat.startForeground(
            this, NOTIF_ID, notification,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        )
    }

    /** Android 15+ (targetSdk 35): System beendet uns nach 6 h/24 h. Sauber reagieren. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        engine.pauseBySystem()
        Notifications.postInterrupted(this)      // "Resume" / "Discard"
        stopSelfSafely()
    }

    private fun stopSelfSafely() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() { runCatching { engine.flushAll() }; scope.cancel(); super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val NOTIF_ID = 1001
        const val ACTION_START = "app.radiograb.START"
        const val ACTION_STOP = "app.radiograb.STOP"
        const val ACTION_PAUSE = "app.radiograb.PAUSE"
        const val EXTRA_STATION = "station"
    }
}
```

## 8. UIDT-Job (Android 14+, kein 6-h-FGS-Budget)

```kotlin
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
class RecordJobService : JobService() {

    override fun onStartJob(params: JobParameters): Boolean {
        engine.startQueuedSessions()
        // Notification ist Pflicht für user-initiated jobs
        setNotification(params, NOTIF_ID, Notifications.recording(this, engine.snapshot()))
        scope.launch {
            engine.awaitIdle()                       // bis Session-Ende/Stop
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        engine.pauseBySystem()
        return true                                  // vom System neu planen lassen
    }
}

fun scheduleRecordingJob(ctx: Context, sessionId: String) {
    if (Build.VERSION.SDK_INT < 34) return           // Fallback: RecordingService
    val job = JobInfo.Builder(JOB_RECORD, ComponentName(ctx, RecordJobService::class.java))
        .setUserInitiated(true)
        .setRequiredNetwork(NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build())
        .setEstimatedNetworkBytes(60L * 1024 * 1024, 60L * 1024 * 1024)
        .setPersisted(true)
        .build()
    ctx.getSystemService(JobScheduler::class.java).schedule(job)
}
```

## 9. Zeitplan (exakter Alarm)

```kotlin
fun scheduleOnce(ctx: Context, atMillis: Long, scheduleId: String) {
    val am = ctx.getSystemService(AlarmManager::class.java)
    val pi = PendingIntent.getBroadcast(
        ctx, scheduleId.hashCode(),
        Intent(ctx, ScheduleReceiver::class.java).putExtra("scheduleId", scheduleId),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    val exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
    if (exact) {
        am.setAlarmClock(AlarmManager.AlarmClockInfo(atMillis, null), pi)
    } else {
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi)
        ScheduleUi.warnInexact(ctx)                  // Banner: "Exact timing needs 'Alarms & reminders'"
    }
}
```

## 10. Ringpuffer + RelayDataSource (Hören und Aufnehmen über eine Verbindung)

```kotlin
class LiveRingBuffer(capacityBytes: Int = 8 * 1024 * 1024) {
    private val buf = ByteArray(capacityBytes)
    private var head = 0; private var size = 0
    private val lock = Object()

    fun write(src: ByteArray, len: Int) = synchronized(lock) {
        for (i in 0 until len) { buf[(head + size) % buf.size] = src[i]; if (size < buf.size) size++ else head = (head + 1) % buf.size }
        lock.notifyAll()
    }

    /** blockiert bis Daten verfügbar; ein `closed`-Flag (hier weggelassen) muss `wait()` bei Stop aufwecken */
    fun read(dst: ByteArray, off: Int, len: Int): Int = synchronized(lock) {
        while (size == 0) lock.wait()
        val n = minOf(len, size)
        for (i in 0 until n) dst[off + i] = buf[(head + i) % buf.size]
        head = (head + n) % buf.size; size -= n
        n
    }
}

@UnstableApi
class RelayDataSource(private val ring: LiveRingBuffer) : BaseDataSource(true) {
    private var uri: Uri? = null
    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec); uri = dataSpec.uri; transferStarted(dataSpec); return C.LENGTH_UNSET.toLong()
    }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        ring.read(buffer, offset, length).also { bytesTransferred(it) }
    override fun getUri(): Uri? = uri
    override fun close() { transferEnded() }
}
```

## 11. Room-Entities (Kurzform)

```kotlin
@Entity(tableName = "station")
data class StationEntity(
    @PrimaryKey val uuid: String,
    val name: String, val streamUrl: String, val resolvedUrl: String?,
    val codec: String?, val bitrate: Int?, val isHls: Boolean,
    val homepage: String?, val faviconUrl: String?,
    val country: String?, val language: String?, val tags: String?,
    val isFavorite: Boolean, val metaSource: String?, val metaUrl: String?,
)

@Entity(
    tableName = "track",
    foreignKeys = [ForeignKey(StationEntity::class, ["uuid"], ["stationUuid"], onDelete = CASCADE)],
    indices = [Index("localDay"), Index("artist", "title"), Index(value = ["stationUuid", "recordedAt"], unique = true)]
)
data class TrackEntity(
    @PrimaryKey val id: String,
    val sessionId: String, val stationUuid: String,
    val recordedAt: Long, val localDay: String,
    val durationMs: Long?, val rawTitle: String?,
    val title: String?, val artist: String?, val album: String?,
    val albumArtist: String?, val genre: String?, val year: Int?, val trackNo: Int?,
    val mbRecordingId: String?, val mbReleaseId: String?,
    val coverPath: String?, val confidence: Double, val flags: Int,
    val fileUri: String?, val fileName: String?, val fileSize: Long?,
    val bitrate: Int?, val sampleRate: Int?, val exportedAt: Long?,
)
```

## 12. MusicBrainz-Lookup (rate-limitiert)

```kotlin
class MusicBrainzClient(private val http: OkHttpClient, private val limiter: HostRateLimiter) {

    suspend fun findRelease(artist: String, title: String): MbMatch? = withContext(Dispatchers.IO) {
        limiter.acquire("musicbrainz.org")               // 1 req/s
        val q = """recording:"${title.esc()}" AND artist:"${artist.esc()}" """.trim()
        val url = "https://musicbrainz.org/ws/2/recording/?query=" +
                  URLEncoder.encode(q, "UTF-8") + "&fmt=json&limit=3"
        val req = Request.Builder().url(url)
            .header("User-Agent", "RadioGrab/1.0 ( https://example.org/radiograb )")
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@withContext null
            val body = resp.body!!.string()
            MbParser.bestMatch(body, artist, title)      // Score >= 80, Release wählen
        }
    }
}
```

## 13. Was diese Snippets bewusst offenlassen

* DI-Verdrahtung, Fehler-Taxonomie, Logging, Metriken.
* Vollständige `MediaCodec`-Schleife (siehe Kapitel 04.3 für die Struktur).
* UI: Compose-Screens sind in Kapitel 08 spezifiziert, nicht auscodiert.
* Alle Snippets gehören unter Tests (Fixture-Korpus) **bevor** sie in `main` landen.
