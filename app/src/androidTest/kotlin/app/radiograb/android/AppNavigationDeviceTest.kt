package app.radiograb.android

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
    fun bibliothek_zeigt_leeren_zustand_und_lan_bereich() {
        openTab("Bibliothek")
        waitFor("Aktualisieren")

        // Im Emulator ist die Bibliothek leer: Der Kopf muss das sagen, statt eine leere Liste zu
        // zeigen. (Das Suchfeld erscheint bewusst erst, wenn es etwas zu durchsuchen gibt.)
        waitFor("Noch keine Aufnahmen")
        rule.onAllNodesWithText("Noch keine Aufnahmen")[0].assertExists()
        // Der LAN-Zugang (G9) gehört zur Bibliothek — hier zählt, dass der Abschnitt da ist.
        rule.onAllNodesWithText("Im WLAN am PC")[0].assertExists()
        rule.onAllNodesWithText("Server starten")[0].assertExists()
    }

    @Test
    fun zeitplaene_sagen_ohne_favoriten_was_zu_tun_ist() {
        openTab("Einstellungen")
        waitFor("Zeitplan hinzufügen")

        // Ohne Favoriten ist der Knopf gesperrt — dann muss die Zeile den Grund nennen (G6: der
        // Weg zum Zeitplan beginnt mit einem Stern im Aufnahme-Tab).
        rule.onAllNodesWithText("Zeitplan hinzufügen")[0].performScrollTo().assertIsNotEnabled()
        rule.onAllNodesWithText("Noch kein Zeitplan.")[0].assertExists()
        rule.onAllNodesWithText(
            "Zeitpläne nehmen Sender aus den Favoriten — im Aufnahme-Tab zuerst einen Stern vergeben.",
        )[0].assertExists()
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
