package app.radiograb.android

import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.Locale

/**
 * Kleiner HTTP-Server fürs Heimnetz (`docs/07` § 5, „Open on computer“).
 *
 * Zweck: Aufnahmen am PC anhören, ohne Kabel und ohne Cloud. Der Nutzer startet den Server in der
 * Bibliothek, öffnet die angezeigte Adresse im Browser und bekommt eine Dateiliste; jeder Player
 * kann die MP3s direkt streamen.
 *
 * Warum selbst geschrieben statt NanoHTTPD: Wir brauchen **eine** Route (Dateien aus einem Ordner)
 * und `Range`-Requests — dafür sind ~200 Zeilen überschaubarer als eine Fremdbibliothek mit eigener
 * Thread-Verwaltung, und der Server bleibt ohne Android-Abhängigkeiten testbar.
 *
 * Regeln, die hier festgenagelt sind:
 *  * **Nur lesen.** Keine Uploads, keine Löschoperationen, keine Verzeichnis-Listings außerhalb von
 *    [root] (`..` wird aufgelöst und abgewiesen).
 *  * **`Range` wird unterstützt** (206 + `Content-Range`), sonst springt kein Player im Browser.
 *  * **Ein Thread pro Verbindung, Verbindung danach zu.** Handys haben wenige Clients; Keep-Alive
 *    wäre nur mehr Zustand.
 *  * **Zugriffsschutz optional** ([token]): ohne passenden Code antwortet der Server `401`, und zwar
 *    **vor** der Pfadauflösung — sonst verrät die Statuszeile (403/404), welche Dateien es gibt
 *    (`docs/07` § 2b).
 */
class LanServer(
    private val root: File,
    private val port: Int = DEFAULT_PORT,
    /** Ablage für das ZIP (wird nach dem Senden gelöscht) — Default neben dem Aufnahmeordner. */
    private val workDir: File = File(root.parentFile ?: root, "zip"),
    /**
     * Zugriffsschutz (`docs/07` § 5): Ist ein Code gesetzt, beantwortet der Server jede Anfrage
     * ohne passenden Code mit `401`. Der Code darf in der Adresse stehen (`…?t=CODE`) oder als
     * Kopfzeile `X-RadioGrab-Token` kommen — so kommen Browser **und** Player mit der Adresse
     * allein zurecht. Leer oder `null` heißt: offen (nur im eigenen WLAN vertretbar).
     */
    token: String? = null,
) {
    /** Getrimmt; ein leerer Code zählt als „kein Schutz“ und darf nie versehentlich sperren. */
    private val accessToken: String? = token?.trim()?.takeIf { it.isNotEmpty() }

    @Volatile
    private var serverSocket: ServerSocket? = null

    private var acceptThread: Thread? = null

    val isRunning: Boolean get() = serverSocket?.isClosed == false

    /** Startet den Server (bindet auf allen Interfaces) und gibt die URL fürs Heimnetz zurück. */
    fun start(): String {
        if (isRunning) return url()
        val socket = ServerSocket(port)
        serverSocket = socket
        acceptThread = Thread({
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (ignored: IOException) {
                    break // Socket geschlossen → Schleife beenden
                }
                Thread({ handle(client) }, "radiograb-http-client").apply {
                    isDaemon = true
                    start()
                }
            }
        }, "radiograb-http").apply {
            isDaemon = true
            start()
        }
        return url()
    }

    fun stop() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptThread = null
    }

    /**
     * `http://192.168.0.42:8080/` — erste nicht-lokale IPv4-Adresse des Geräts. Ist ein Code
     * gesetzt, steht er **in** der Adresse: dann funktioniert das Abtippen im Browser sofort, ohne
     * dass der Nutzer zwei Dinge zusammensetzen muss.
     */
    fun url(): String = baseUrl() + "/" + (accessToken?.let { "?t=$it" } ?: "")

    /**
     * Adresse **ohne** Code — Grundlage für Playlist-Einträge: Der Code wird dort einzeln angehängt,
     * sonst stünde er mitten in der Adresse und die Links wären kaputt.
     */
    private fun baseUrl(): String = "http://${localAddress()}:$port"

    // ------------------------------------------------------------------ HTTP

    private fun handle(client: Socket) {
        try {
            client.use { socket ->
                socket.soTimeout = CLIENT_TIMEOUT_MS
                val input = socket.getInputStream().buffered()
                val output = BufferedOutputStream(socket.getOutputStream())

                val requestLine = readLine(input) ?: return
                val parts = requestLine.split(' ')
                // Kopfzeilen lesen bis zur Leerzeile (Inhalt brauchen wir nicht, außer Range).
                var rangeHeader: String? = null
                var tokenHeader: String? = null
                while (true) {
                    val line = readLine(input) ?: break
                    if (line.isEmpty()) break
                    if (line.startsWith("Range:", ignoreCase = true)) rangeHeader = line.substringAfter(':').trim()
                    if (line.startsWith("X-RadioGrab-Token:", ignoreCase = true)) {
                        tokenHeader = line.substringAfter(':').trim()
                    }
                }

                if (parts.size < 2) {
                    respondText(output, 400, "Bad Request", "Ungültige Anfrage.")
                    return
                }
                val method = parts[0].uppercase(Locale.ROOT)
                if (method != "GET" && method != "HEAD") {
                    respondText(output, 405, "Method Not Allowed", "Nur GET/HEAD.")
                    return
                }

                // Erst der Code, dann der Pfad: ohne Freigabe erfährt der Client nicht einmal, ob
                // eine Datei existiert.
                val query = parts[1].substringAfter('?', "")
                if (!isAuthorized(query, tokenHeader)) {
                    respondText(
                        output, 401, "Unauthorized",
                        "Zugriffsschutz aktiv: Bitte die Adresse aus der App verwenden (sie enthält " +
                            "den Code).",
                    )
                    return
                }

                val rawPath = URLDecoder.decode(parts[1].substringBefore('?'), "UTF-8")
                if (rawPath == "/zip") {
                    sendZip(
                        output,
                        headOnly = method == "HEAD",
                        files = ZipExport.candidates(root),
                        dayLabel = null,
                    )
                    return
                }
                if (rawPath == "/" + DayExport.MANIFEST_NAME) {
                    respondText(
                        output, 200, "OK", DayExport.manifest(root),
                        contentType = "application/json; charset=utf-8",
                    )
                    return
                }
                if (rawPath.startsWith("/zip/")) {
                    // ZIP je Tag: die Tagesordner sind schon da, es fehlt nur der Einstiegspunkt.
                    val day = DayExport.day(root, rawPath.removePrefix("/zip/").trimEnd('/'))
                    if (day == null) {
                        respondText(output, 404, "Not Found", "Diesen Tag gibt es nicht.")
                    } else {
                        sendZip(
                            output,
                            headOnly = method == "HEAD",
                            files = day.files,
                            dayLabel = day.date,
                        )
                    }
                    return
                }
                if (rawPath.startsWith("/day/") && rawPath.endsWith(".m3u")) {
                    // Playlist für einen Tag — absolute Adressen, sonst findet ein PC-Player nichts.
                    val date = rawPath.removePrefix("/day/").removeSuffix(".m3u")
                    val day = DayExport.day(root, date)
                    if (day == null) {
                        respondText(output, 404, "Not Found", "Diesen Tag gibt es nicht.")
                    } else {
                        respondText(
                            output, 200, "OK",
                            DayExport.m3u(root, day, baseUrl = baseUrl(), token = accessToken),
                            contentType = "audio/x-mpegurl; charset=utf-8",
                        )
                    }
                    return
                }
                val target = resolve(rawPath)
                if (rawPath == "/" || rawPath.isEmpty()) {
                    respondText(output, 200, "OK", indexHtml(), contentType = "text/html; charset=utf-8")
                } else if (target == null) {
                    respondText(output, 403, "Forbidden", "Pfad außerhalb des Aufnahmeordners.")
                } else if (!target.isFile) {
                    respondText(output, 404, "Not Found", "Datei gibt es nicht (mehr).")
                } else {
                    sendFile(output, target, rangeHeader, headOnly = method == "HEAD")
                }
            }
        } catch (ignored: IOException) {
            // Verbindung abgebrochen — normal, wenn der Nutzer den Tab schließt.
        }
    }

    /**
     * Code-Prüfung, getrennt von der Leitung: `?t=CODE` **oder** Kopfzeile `X-RadioGrab-Token`.
     *
     * Ohne gesetzten Code ist alles erlaubt. Verglichen wird über [java.security.MessageDigest.isEqual]
     * — bei einem Geheimnis vergleicht man nicht mit `==`, weil ein früher Abbruch bei falschem
     * Präfix die Länge des richtigen Codes verrät.
     */
    fun isAuthorized(query: String, headerToken: String?): Boolean {
        val expected = accessToken ?: return true
        val fromQuery = query.split('&')
            .firstOrNull { it.startsWith("t=") }
            ?.substringAfter("t=")
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }
        return matches(expected, fromQuery) || matches(expected, headerToken)
    }

    private fun matches(expected: String, provided: String?): Boolean {
        if (provided.isNullOrEmpty()) return false
        return java.security.MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            provided.toByteArray(Charsets.UTF_8),
        )
    }

    /** Hängt den Code an einen Pfad, wenn einer gesetzt ist (`/zip` → `/zip?t=…`). */
    private fun withToken(path: String): String {
        val code = accessToken ?: return path
        return path + (if (path.contains('?')) "&" else "?") + "t=" + code
    }

    /** Löst `/tag/datei.mp3` innerhalb von [root] auf; `null`, wenn der Pfad ausbrechen will. */
    fun resolve(rawPath: String): File? {
        val clean = rawPath.removePrefix("/")
        if (clean.isEmpty()) return root
        val candidate = File(root, clean).canonicalFile
        val base = root.canonicalFile
        return when {
            candidate == base -> base
            candidate.path.startsWith(base.path + File.separator) -> candidate
            else -> null
        }
    }

    /**
     * Alle Aufnahmen als ZIP. Wird **auf die Platte** gebaut (nie in den Heap) und nach dem Senden
     * gelöscht; zu große Sammlungen beantworten wir mit `413` statt mit einem Abbruch mitten im
     * Download.
     */
    private fun sendZip(output: OutputStream, headOnly: Boolean, files: List<File>, dayLabel: String?) {
        val candidates = files
        if (candidates.isEmpty()) {
            respondText(output, 404, "Not Found", "Keine Aufnahmen vorhanden.")
            return
        }
        workDir.mkdirs()
        // Alte Archive aufräumen (abgebrochene Downloads).
        val cutoff = System.currentTimeMillis() - 60 * 60 * 1000L
        workDir.listFiles()?.forEach { if (it.isFile && it.lastModified() < cutoff) it.delete() }

        val dest = File(workDir, "radiograb-${System.currentTimeMillis()}.zip")
        try {
            try {
                ZipExport.build(candidates, root, dest)
            } catch (e: ZipExport.TooLargeException) {
                dest.delete()
                respondText(output, 413, "Payload Too Large", e.message ?: "Zu groß für ein ZIP.")
                return
            }
            val fileName = "RadioGrab-${dayLabel ?: java.time.LocalDate.now()}.zip"
            val header = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: application/zip\r\n" +
                "Content-Length: ${dest.length()}\r\n" +
                "Content-Disposition: attachment; filename=\"$fileName\"\r\n" +
                "Connection: close\r\n\r\n"
            output.write(header.toByteArray(Charsets.ISO_8859_1))
            if (!headOnly) {
                dest.inputStream().use { input -> input.copyTo(output, 64 * 1024) }
            }
            output.flush()
        } finally {
            dest.delete()
        }
    }

    private fun sendFile(
        output: OutputStream,
        file: File,
        rangeHeader: String?,
        headOnly: Boolean,
    ) {
        val length = file.length()
        val range = parseRange(rangeHeader, length)
        val (start, endInclusive) = range ?: (0L to (length - 1).coerceAtLeast(0L))
        val partial = range != null
        val bytes = if (length == 0L) 0L else endInclusive - start + 1

        val header = buildString {
            append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
            append("Content-Type: ").append(contentTypeOf(file.name)).append("\r\n")
            append("Content-Length: ").append(bytes).append("\r\n")
            append("Accept-Ranges: bytes\r\n")
            if (partial) {
                append("Content-Range: bytes ").append(start).append('-')
                    .append(endInclusive).append('/').append(length).append("\r\n")
            }
            append("Connection: close\r\n\r\n")
        }
        output.write(header.toByteArray(Charsets.ISO_8859_1))
        if (headOnly || bytes == 0L) {
            output.flush()
            return
        }
        file.inputStream().use { input ->
            var skipped = 0L
            while (skipped < start) {
                val step = input.skip(start - skipped)
                if (step <= 0) break
                skipped += step
            }
            var remaining = bytes
            val buffer = ByteArray(COPY_BUFFER)
            while (remaining > 0) {
                val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (read < 0) break
                output.write(buffer, 0, read)
                remaining -= read
            }
        }
        output.flush()
    }

    private fun respondText(
        output: OutputStream,
        status: Int,
        reason: String,
        body: String,
        contentType: String = "text/plain; charset=utf-8",
    ) {
        val payload = body.toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 $status $reason\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${payload.size}\r\n" +
            "Connection: close\r\n\r\n"
        output.write(header.toByteArray(Charsets.ISO_8859_1))
        output.write(payload)
        output.flush()
    }

    /** Tagesübersicht für die Startseite: pro Tag ZIP und M3U (`DayExport`). */
    private fun daySectionHtml(): String {
        val days = DayExport.days(root)
        if (days.isEmpty()) return ""
        val out = StringBuilder(256)
        out.append("<h2>Nach Tag</h2><ul>")
        for (day in days) {
            val size = "%.1f MB".format(day.bytes / 1024.0 / 1024.0)
            out.append("<li>").append(escape(day.date)).append(" — ")
                .append(day.files.size).append(" Dateien, ").append(size).append(": ")
                .append("<a href=\"").append(withToken("/zip/" + day.date)).append("\">ZIP</a>, ")
                .append("<a href=\"").append(withToken("/day/" + day.date + ".m3u")).append("\">M3U</a>")
                .append("</li>")
        }
        return out.append("</ul>").toString()
    }

    /** Dateiliste mit Größe und Datum; neueste zuerst. */
    private fun indexHtml(): String {
        val files = root.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".mp3", ignoreCase = true) }
            .sortedByDescending { it.lastModified() }
            .toList()
        val out = StringBuilder(1024)
        out.append(
            "<!doctype html><meta charset=\"utf-8\"><title>RadioGrab</title>" +
                "<h1>RadioGrab — Aufnahmen</h1>" +
                "<p>${files.size} Dateien in ${escape(root.name)}. Direkt im Browser abspielbar — " +
                "oder <a href=\"${withToken("/zip")}\">alles als ZIP</a> herunterladen " +
                "(<a href=\"${withToken("/" + DayExport.MANIFEST_NAME)}\">Manifest</a>).</p>" +
                // Die Links tragen den Code mit, sonst wäre jeder Klick auf dieser Seite ein 401.
                (if (accessToken != null) "<p><small>Zugriffsschutz aktiv.</small></p>" else "") +
                daySectionHtml(),
        )
        for (file in files) {
            val relative = file.relativeTo(root).path.replace(File.separatorChar, '/')
            val size = "%.1f MB".format(file.length() / 1024.0 / 1024.0)
            out.append("<li><a href=\"").append(withToken("/" + urlEncode(relative))).append("\">")
                .append(escape(relative)).append("</a> — ").append(size).append("</li>")
        }
        out.append("</ul>")
        return out.toString()
    }

    private fun contentTypeOf(name: String): String = when {
        name.endsWith(".mp3", true) -> "audio/mpeg"
        name.endsWith(".json", true) -> "application/json; charset=utf-8"
        name.endsWith(".cue", true) -> "text/plain; charset=iso-8859-1"
        else -> "application/octet-stream"
    }

    /**
     * `Range: bytes=start-end` (nur die einfache Form, wie sie Player schicken).
     * `null` = vollständige Datei ausliefern.
     */
    fun parseRange(header: String?, length: Long): Pair<Long, Long>? {
        if (header == null || !header.startsWith("bytes=")) return null
        if (length <= 0) return null
        val spec = header.removePrefix("bytes=").substringBefore(',').trim()
        if (spec.isEmpty()) return null
        val fromText = spec.substringBefore('-').trim()
        val toText = spec.substringAfter('-', "").trim()
        val start = if (fromText.isEmpty()) {
            // Suffix-Range: die letzten N Bytes.
            val suffix = toText.toLongOrNull() ?: return null
            (length - suffix).coerceAtLeast(0)
        } else {
            fromText.toLongOrNull() ?: return null
        }
        val end = if (toText.isEmpty() || fromText.isEmpty()) {
            length - 1
        } else {
            (toText.toLongOrNull() ?: return null).coerceAtMost(length - 1)
        }
        if (start > end || start >= length) return null
        return start to end
    }

    private fun readLine(input: InputStream): String? {
        val out = StringBuilder(128)
        while (true) {
            val byte = input.read()
            if (byte < 0) return if (out.isEmpty()) null else out.toString()
            if (byte == '\n'.code) return out.toString().trimEnd('\r')
            out.append(byte.toChar())
            if (out.length > MAX_LINE) return null
        }
    }

    private fun escape(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private fun urlEncode(path: String): String = path.split('/').joinToString("/") { segment ->
        java.net.URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
    }

    companion object {
        const val DEFAULT_PORT = 8080
        private const val COPY_BUFFER = 64 * 1024
        private const val CLIENT_TIMEOUT_MS = 15_000
        private const val MAX_LINE = 8 * 1024

        /** Erste nicht-lokale IPv4-Adresse; Fallback `127.0.0.1` (nur zur Anzeige). */
        fun localAddress(): String = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { it.isSiteLocalAddress }
                ?.hostAddress
        }.getOrNull() ?: "127.0.0.1"
    }
}
