package app.radiograb.android

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.radiograb.capture.StationRef
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ebene **L2** (`docs/12`): die Wiederaufnahme-Karte nach einem Abbruch (`docs/06` § 6, G4).
 *
 * Sie ist die einzige Stelle, an der der Nutzer nach einem Prozess-Tod erfährt, dass eine Aufnahme
 * abgebrochen ist. Fällt sie aus, ist die halbe Datei einfach weg — ohne Hinweis. Auf der JVM ist
 * nur der Marker geprüft (`SessionMarkerTest`); hier hängt die ganze Kette dran: Marker →
 * `RecoveryViewModel.onAppStart` → Oberfläche → „Verwerfen“ räumt den Marker ab.
 *
 * „Fortsetzen“ wird **nicht** angetippt: Das würde eine echte Aufnahme starten und einen Stream
 * verlangen, den es im Emulator nicht gibt.
 */
@RunWith(AndroidJUnit4::class)
class RecoveryDeviceTest {

    @get:Rule(order = 0)
    val permissions: GrantPermissionRule =
        GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS)

    @get:Rule(order = 1)
    val rule = createEmptyComposeRule()

    private lateinit var scenario: ActivityScenario<MainActivity>

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun unterbrochene_sitzung_vortaeuschen() {
        SessionMarker.markStarted(
            context,
            StationRef(uuid = "drs3", name = "DRS 3", streamUrl = "https://example.invalid/drs3.mp3"),
        )
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun aufraeumen() {
        scenario.close()
        SessionMarker.markStopped(context)
    }

    private fun waitFor(text: String, substring: Boolean = false) {
        rule.waitUntil(timeoutMillis = 15_000) {
            runCatching {
                rule.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()
            }.getOrDefault(false)
        }
    }

    private fun waitUntilGone(text: String) {
        rule.waitUntil(timeoutMillis = 15_000) {
            runCatching { rule.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty() }
                .getOrDefault(false)
        }
    }

    @Test
    fun nach_einem_abbruch_erscheint_die_karte_mit_sender_und_zeitpunkt() {
        waitFor("Aufnahme unterbrochen")

        val karte = rule.onAllNodesWithText("Aufnahme unterbrochen")[0]
        karte.fetchSemanticsNode()
        assertTrue(
            "Die Karte muss den Sender und den Zeitpunkt nennen",
            rule.onAllNodesWithText("DRS 3 · seit ", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "ohne „Fortsetzen“ ist die Karte nutzlos",
            rule.onAllNodesWithText("Fortsetzen").fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "der Nutzer muss sie auch loswerden können",
            rule.onAllNodesWithText("Verwerfen").fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    fun verwerfen_raeumt_die_karte_und_den_marker_ab() {
        waitFor("Aufnahme unterbrochen")

        rule.onAllNodesWithText("Verwerfen")[0].performClick()

        waitUntilGone("Aufnahme unterbrochen")
        assertNull("nach „Verwerfen“ darf der nächste Start nichts mehr anbieten", SessionMarker.interrupted(context))
    }
}
