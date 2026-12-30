package app.radiograb.android

import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ebene **L2** (`docs/12`): die Pfade, die nur mit laufendem Android prüfbar sind und die der
 * Rauchtest in [AppSmokeTest] bewusst nicht anfasst — Live-Tab mit Player, Suchfeld der Bibliothek
 * und das Verhalten über einen Activity-Neuaufbau (Drehen, „Aktivität zerstören“, dunkles Theme).
 *
 * Der Neuaufbau ist der interessante Teil: Er prüft `rememberSaveable` in der Navigation und dass
 * ViewModels/Datenbank einen Neustart der Activity überstehen. Genau hier fallen Dinge auf, die im
 * JVM-Test unsichtbar sind und auf einem echten Gerät als „Bin ich wieder im Aufnehmen-Tab?“ nerven.
 *
 * Bewusst ohne Netz: Kein Test startet eine echte Wiedergabe oder Aufnahme (kein Stream im
 * Emulator) — das bleibt bei `tools/device-acceptance.sh` (G1–G15).
 */
@RunWith(AndroidJUnit4::class)
class AppNavigationDeviceTest {

    @get:Rule(order = 0)
    val permissions: GrantPermissionRule =
        GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS)

    @get:Rule(order = 1)
    val rule = createAndroidComposeRule<MainActivity>()

    /** Wartet auf einen Knoten (kalter Start im Emulator dauert Sekunden). */
    private fun waitFor(label: String) {
        rule.waitUntil(timeoutMillis = 15_000) {
            runCatching { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
                .getOrDefault(false)
        }
    }

    /** Tippt einen Tab an — die Beschriftungen stehen auch anderswo, deshalb der erste Treffer. */
    private fun openTab(label: String) {
        waitFor(label)
        rule.onAllNodesWithText(label)[0].performClick()
    }

    @Test
    fun live_tab_zeigt_player_und_sendersuche() {
        openTab("Live")
        waitFor("Live-Radio")

        rule.onAllNodesWithText("Live-Radio")[0].assertIsDisplayed()
        // Suchfeld und Wiedergabeknopf sind da, ohne dass ein Sender laufen muss.
        rule.onAllNodesWithText("Sender suchen")[0].assertExists()
        rule.onAllNodesWithText("Abspielen")[0].assertExists()
    }

    @Test
    fun bibliothek_hat_ein_suchfeld() {
        openTab("Bibliothek")
        waitFor("Aktualisieren")

        rule.onAllNodesWithText("Suchen (Titel, Künstler, Sender)")[0].assertExists()
        // Der LAN-Zugang gehört zur Bibliothek (G9) — hier zählt nur, dass der Abschnitt existiert.
        rule.onAllNodesWithText("Im WLAN am PC")[0].assertExists()
    }

    @Test
    fun gewaehlter_tab_ueberlebt_den_neuaufbau_der_activity() {
        openTab("Einstellungen")
        waitFor("Schnitt")

        // Drehen/Theme-Wechsel/„Activity neu erzeugen“: Der Tab muss erhalten bleiben
        // (`rememberSaveable` in `RadioGrabApp`), nicht auf „Aufnehmen“ zurückspringen.
        rule.activityRule.scenario.recreate()

        waitFor("Schnitt")
        rule.onAllNodesWithText("Schnitt")[0].assertIsDisplayed()
    }
}
