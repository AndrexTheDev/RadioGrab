package app.radiograb.android

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.File
import java.io.IOException

/**
 * Export in einen **vom Nutzer gewählten Ordner** (Storage Access Framework, `docs/07` § 3).
 *
 * Der Trick „Cloud ohne Cloud“: Der Nutzer zeigt einmal auf `Syncthing/RadioGrab`,
 * `Nextcloud/auto-upload` oder einen SD-Karten-Ordner. Danach schreibt die App jede Aufnahme
 * dorthin — die Sync-App des Nutzers erledigt den Rest. Kein OAuth, kein Server, kein Konto.
 *
 * Warum `DocumentsContract` und nicht `DocumentFile`: `DocumentFile` ist eine dünne Hülle um genau
 * diese Aufrufe; wir brauchen nur „Ordner finden/anlegen“ und „Datei schreiben“. Der Verzicht spart
 * eine Abhängigkeit und macht das Verhalten (Duplikate, Fehler) explizit.
 *
 * Regeln:
 *  * Die Freigabe wird **persistiert** (`takePersistableUriPermission`) — sonst ist sie nach dem
 *    nächsten Start weg.
 *  * Struktur im Zielordner: `<Tag>/<Dateiname>.mp3`, also derselbe Tagesordner wie im MediaStore.
 *  * **Idempotent:** liegt die Datei schon da (gleicher Name), wird nichts geschrieben und nichts
 *    überschrieben.
 *  * Fehler (entzogene Freigabe, voller Speicher) führen zu `null` bzw. `IOException` — der Aufrufer
 *    entscheidet, ob er es dem Nutzer zeigt.
 */
object SafExport {

    private const val PREFS = "radiograb_saf"
    private const val KEY_TREE = "tree_uri"

    /** Gewählter Zielordner, wenn die Freigabe noch gilt. */
    fun treeUri(context: Context): Uri? {
        val stored = prefs(context).getString(KEY_TREE, null) ?: return null
        val uri = runCatching { Uri.parse(stored) }.getOrNull() ?: return null
        val held = context.contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isWritePermission
        }
        return if (held) uri else null
    }

    /** Merkt sich die Freigabe aus dem Ordner-Dialog. */
    fun remember(context: Context, uri: Uri) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        prefs(context).edit().putString(KEY_TREE, uri.toString()).apply()
    }

    /** Freigabe wieder abgeben (Einstellungen → „Ordner entfernen“). */
    fun forget(context: Context) {
        val uri = treeUri(context)
        if (uri != null) {
            runCatching {
                context.contentResolver.releasePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
        }
        prefs(context).edit().remove(KEY_TREE).apply()
    }

    /** Anzeigename des Ordners (letztes Pfadsegment) für die Einstellungen. */
    fun folderLabel(context: Context): String? {
        val tree = treeUri(context) ?: return null
        val docId = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: return null
        val name = runCatching {
            context.contentResolver.query(
                DocumentsContract.buildDocumentUriUsingTree(tree, docId),
                arrayOf(Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        }.getOrNull()
        // Fallback: `primary:Syncthing/RadioGrab` → „RadioGrab“.
        return name?.takeIf { it.isNotBlank() }
            ?: docId.substringAfterLast('/').takeIf { it.isNotBlank() }
    }

    /**
     * Kopiert [source] als `<Tag>/<Name>` in den gewählten Ordner.
     *
     * @return Dokument-URI oder `null`, wenn kein Ordner freigegeben ist bzw. nicht geschrieben
     *   werden konnte. `skipped`-Fälle liefern die vorhandene URI.
     */
    fun export(context: Context, source: File, day: String): Result? {
        val tree = treeUri(context) ?: return null
        val resolver = context.contentResolver
        return try {
            val rootId = DocumentsContract.getTreeDocumentId(tree)
            val dayId = findChild(resolver, tree, rootId, day)
                ?: createDirectory(resolver, tree, rootId, day)
                ?: return null
            val existing = findChild(resolver, tree, dayId, source.name)
            if (existing != null) {
                return Result(DocumentsContract.buildDocumentUriUsingTree(tree, existing), skipped = true)
            }
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, dayId)
            val docUri = DocumentsContract.createDocument(resolver, parent, MIME_MP3, source.name)
                ?: throw IOException("Zielordner nimmt keine Datei an")
            val out = resolver.openOutputStream(docUri)
                ?: throw IOException("Kein Schreibkanal für ${source.name}")
            out.use { sink -> source.inputStream().use { it.copyTo(sink, BUFFER) } }
            Result(docUri, skipped = false)
        } catch (ignored: SecurityException) {
            // Freigabe entzogen (Neuinstallation, Nutzer hat den Ordner gelöscht) → aufräumen.
            forget(context)
            null
        } catch (ignored: IOException) {
            null // Der Aufrufer meldet den Fehlschlag; hier gibt es nichts zu retten.
        } catch (ignored: IllegalArgumentException) {
            null
        }
    }

    data class Result(val uri: Uri, val skipped: Boolean)

    // ------------------------------------------------------------------ DocumentsContract-Hilfen

    private fun findChild(
        resolver: ContentResolver,
        tree: Uri,
        parentDocId: String,
        displayName: String,
    ): String? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentDocId)
        return runCatching {
            resolver.query(
                childrenUri,
                arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    if (cursor.getString(1) == displayName) return@use cursor.getString(0)
                }
                null
            }
        }.getOrNull()
    }

    private fun createDirectory(
        resolver: ContentResolver,
        tree: Uri,
        parentDocId: String,
        displayName: String,
    ): String? = runCatching {
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, parentDocId)
        val created = DocumentsContract.createDocument(
            resolver,
            parent,
            Document.MIME_TYPE_DIR,
            displayName,
        ) ?: return null
        DocumentsContract.getDocumentId(created)
    }.getOrNull()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private const val MIME_MP3 = "audio/mpeg"
    private const val BUFFER = 64 * 1024
}
