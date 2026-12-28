package app.radiograb.android

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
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

    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    @Test
    fun app_startet_und_zeigt_alle_vier_bereiche() {
        // Der Start-Tab ist „Aufnehmen“; die Navigationsleiste trägt alle vier Beschriftungen.
        rule.onNodeWithText("Aufnehmen").assertIsDisplayed()
        rule.onNodeWithText("Live").assertIsDisplayed()
        rule.onNodeWithText("Bibliothek").assertIsDisplayed()
        rule.onNodeWithText("Einstellungen").assertIsDisplayed()
    }

    @Test
    fun einstellungen_lassen_sich_oeffnen() {
        rule.onNodeWithText("Einstellungen").performClick()
        // Ein Abschnittstitel, der nur in den Einstellungen existiert (`SectionTitle`).
        rule.onNodeWithText("Zeitpläne").assertIsDisplayed()
    }

    @Test
    fun bibliothek_zeigt_ihre_filterleiste() {
        rule.onNodeWithText("Bibliothek").performClick()
        rule.onNodeWithText("Aktualisieren").assertIsDisplayed()
    }
}
