package app.radiograb.android

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * Ebene **L1** (`docs/12`): Freigabe des Zielordners für den SAF-Export.
 *
 * Der Export selbst braucht einen echten Ordner-Anbieter (der Emulator läuft ohne) — aber der Teil,
 * der im Alltag schiefgeht, ist die **Freigabe**: Sie wird beim nächsten Start nicht mehr gefunden
 * (dann exportiert die App stillschweigend nie) oder sie wird fälschlich als gültig angenommen
 * (dann scheitert jede Aufnahme am Schreiben). Beides wird hier geprüft.
 */
@RunWith(RobolectricTestRunner::class)
class SafExportTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val ordner: Uri = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ASyncthing%2FRadioGrab")

    @Test
    fun ohne_gewaehlten_ordner_gibt_es_keinen_export() {
        assertNull(SafExport.treeUri(context))
        assertNull(SafExport.folderLabel(context))
        assertNull(
            "ohne Ordner darf der Export nicht einmal anfangen",
            SafExport.export(context, File(context.cacheDir, "x.mp3"), "2026-12-26"),
        )
    }

    @Test
    fun eine_gemerkte_freigabe_gilt_und_hat_einen_namen() {
        SafExport.remember(context, ordner)

        assertEquals(ordner, SafExport.treeUri(context))
        // Der Schatten liefert keinen Anbieter-Namen — dann muss der Pfadanteil herhalten:
        // `primary:Syncthing/RadioGrab` → „RadioGrab“.
        assertEquals("RadioGrab", SafExport.folderLabel(context))
    }

    @Test
    fun eine_entzogene_freigabe_zaehlt_nicht_mehr() {
        SafExport.remember(context, ordner)
        assertNotNull(SafExport.treeUri(context))

        // So sieht es aus, wenn der Nutzer den Ordner in den Systemeinstellungen entfernt hat:
        // Die URI steht noch in den Einstellungen, die Freigabe ist weg.
        context.contentResolver.releasePersistableUriPermission(
            ordner,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )

        assertNull("ohne Freigabe darf die App nicht so tun als ob", SafExport.treeUri(context))
        assertNull(SafExport.folderLabel(context))
    }

    @Test
    fun vergessen_loescht_die_freigabe() {
        SafExport.remember(context, ordner)
        SafExport.forget(context)

        assertNull(SafExport.treeUri(context))
        assertNull(SafExport.folderLabel(context))
    }

    @Test
    fun ein_kaputter_eintrag_wird_ignoriert() {
        context.getSharedPreferences("radiograb_saf", Context.MODE_PRIVATE)
            .edit()
            .putString("tree_uri", "keine uri")
            .commit()

        // `Uri.parse` akzeptiert fast alles — wichtig ist, dass ohne passende Freigabe `null` kommt
        // und die App nicht bei jedem Export eine Ausnahme wirft.
        assertNull(SafExport.treeUri(context))
    }
}
