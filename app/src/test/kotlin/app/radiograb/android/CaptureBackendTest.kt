package app.radiograb.android

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Die Host-Wahl der Aufnahme — die einzige Stelle, an der sie entschieden wird.
 *
 * Der Test ersetzt keinen Gerätetest (der Job-Pfad selbst bleibt ungeprüft, siehe `docs/11`), aber
 * er hält die Grenze fest: **Android 14** und ein eingeschalteter Schalter, sonst Vordergrunddienst.
 * Ein Fehler hier würde auf älteren Geräten einen `NoSuchMethodError` auslösen.
 */
class CaptureBackendTest {

    @Test
    fun `unter Android 14 immer Vordergrunddienst`() {
        for (sdk in listOf(26, 28, 30, 31, 32, 33)) {
            assertEquals(
                "SDK $sdk",
                CaptureBackend.FOREGROUND_SERVICE,
                CaptureBackend.choose(sdk, longCaptureEnabled = true),
            )
        }
    }

    @Test
    fun `ab Android 14 entscheidet der Schalter`() {
        assertEquals(
            CaptureBackend.USER_INITIATED_JOB,
            CaptureBackend.choose(34, longCaptureEnabled = true),
        )
        assertEquals(
            CaptureBackend.FOREGROUND_SERVICE,
            CaptureBackend.choose(34, longCaptureEnabled = false),
        )
        // Zukünftige Versionen bleiben bei derselben Regel.
        assertEquals(
            CaptureBackend.USER_INITIATED_JOB,
            CaptureBackend.choose(36, longCaptureEnabled = true),
        )
    }

    @Test
    fun `die Job-Grenze ist Android 14`() {
        assertEquals(34, CaptureBackend.JOB_MIN_SDK)
    }
}
