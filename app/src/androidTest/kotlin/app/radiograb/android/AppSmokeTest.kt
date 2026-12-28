package app.radiograb.android

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Rauchtest der App auf einem echten Gerät/Emulator (`docs/11` § 2).
 *
 * Warum es diese Tests gibt, obwohl sie hier nie gelaufen sind: Alles, was nur mit laufendem
 * Android prüfbar ist (Theme-Auflösung, Room-Initialisierung, Compose-Navigation, echte Sockets),
 * kann sonst **nur** durch Hinsehen geprüft werden. Dieser Test ist bewusst klein und stabil
 * gehalten — Start, vier Tabs, Einstellungen erreichbar — und wächst erst, wenn er auf Hardware
 * grün war. In der CI wird er **kompiliert** (damit er nicht unbemerkt verrottet), nicht ausgeführt.
 */
@RunWith(AndroidJUnit4::class)
class AppSmokeTest {

    /**
     * Berechtigung **vor** dem Start erteilen. `MainActivity` fragt beim ersten Start nach
     * `POST_NOTIFICATIONS`; der System-Dialog legt sich über die Oberfläche, und ein Test, der
     * sofort sucht, findet dann keinen Compose-Baum („No compose hierarchies found“) — genau das
     * ist beim ersten Emulator-Lauf passiert.
     */
    @get:Rule(order = 0)
    val permissions: GrantPermissionRule =
        GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS)

    @get:Rule(order = 1)
    val rule = createAndroidComposeRule<MainActivity>()

    /**
     * Wartet, bis ein Knoten mit [label] da ist (kalter Start im Emulator: mehrere Sekunden).
     *
     * `runCatching`: Solange der erste Frame fehlt, wirft die Suche — das ist hier kein Fehler,
     * sondern der Zustand, auf den gewartet wird.
     */
    private fun waitFor(label: String) {
        rule.waitUntil(timeoutMillis = 15_000) {
            runCatching { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
                .getOrDefault(false)
        }
    }

    @Test
    fun app_startet_und_zeigt_alle_vier_bereiche() {
        // Der Start-Tab ist „Aufnehmen“; die Navigationsleiste trägt alle vier Beschriftungen.
        //
        // `onAllNodesWithText(...).onFirst()`: Wörter wie „Aufnehmen“ stehen mehrfach auf dem
        // Schirm (Tab, Knopf, Überschrift) — `onNodeWithText` würde an der Mehrdeutigkeit scheitern.
        waitFor("Aufnehmen")
        rule.onAllNodesWithText("Aufnehmen").onFirst().assertIsDisplayed()
        rule.onAllNodesWithText("Live").onFirst().assertIsDisplayed()
        rule.onAllNodesWithText("Bibliothek").onFirst().assertIsDisplayed()
        rule.onAllNodesWithText("Einstellungen").onFirst().assertIsDisplayed()
    }

    @Test
    fun einstellungen_lassen_sich_oeffnen() {
        waitFor("Einstellungen")
        rule.onAllNodesWithText("Einstellungen").onFirst().performClick()
        // Ein Abschnittstitel, der nur in den Einstellungen existiert (`SectionTitle`) — die Liste
        // ist scrollbar, deshalb `assertExists` statt `assertIsDisplayed`.
        waitFor("Zeitpläne")
        rule.onAllNodesWithText("Zeitpläne").onFirst().assertExists()
        // Ganz oben steht „Schnitt“ — sichtbar ohne Scrollen.
        rule.onNodeWithText("Schnitt").assertIsDisplayed()
    }

    @Test
    fun bibliothek_zeigt_ihre_filterleiste() {
        waitFor("Bibliothek")
        rule.onAllNodesWithText("Bibliothek").onFirst().performClick()
        waitFor("Aktualisieren")
        rule.onAllNodesWithText("Aktualisieren").onFirst().assertIsDisplayed()
    }
}
