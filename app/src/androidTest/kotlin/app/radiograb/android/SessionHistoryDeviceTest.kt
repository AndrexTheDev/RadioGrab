package app.radiograb.android

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import app.radiograb.android.data.RadioGrabDatabase
import app.radiograb.android.data.SessionEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

/**
 * Ebene **L2** (`docs/12`): der Verlauf („Letzte Sitzungen“) auf einem echten Android.
 *
 * Warum das nicht der JVM-Test abnimmt: Hier laufen Room, die Zeitzone des Geräts, die deutsche
 * Formatierung, der `LaunchedEffect`-Refresh und die Oberfläche **zusammen**. Genau diese Kette
 * beantwortet die Frage aus `docs/11` § 4b G6: „beginnt die Verlaufszeile mit ‚Zeitplan: …‘?“.
 *
 * Der Eintrag wird vor dem Start der Activity in die Datenbank gelegt — deshalb
 * `createEmptyComposeRule` statt `createAndroidComposeRule`: Die Regel startet die Activity **nach**
 * dem Seed, nicht davor.
 */
@RunWith(AndroidJUnit4::class)
class SessionHistoryDeviceTest {

    @get:Rule(order = 0)
    val permissions: GrantPermissionRule =
        GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS)

    @get:Rule(order = 1)
    val rule = createEmptyComposeRule()

    private lateinit var scenario: ActivityScenario<MainActivity>

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun sitzung_eintragen() = runBlocking {
        val sessions = RadioGrabDatabase.get(context).sessions()
        sessions.clear()
        val start = Instant.parse("2026-12-26T06:30:00Z").toEpochMilli()
        sessions.insert(
            SessionEntity(
                stationName = "DRS 3",
                streamUrl = "https://example.invalid/drs3.mp3",
                startedAtMs = start,
                endedAtMs = start + 90 * 60_000L,
                files = 3,
                bytes = 12_000_000,
                endReason = "Zeitbudget erschöpft",
                interrupted = false,
                scheduleLabel = "Mo–Fr 07:30, 1 h 30 min",
            ),
        )
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun aufraeumen() {
        scenario.close()
        runBlocking { RadioGrabDatabase.get(context).sessions().clear() }
    }

    private fun waitFor(text: String, substring: Boolean = false) {
        rule.waitUntil(timeoutMillis = 15_000) {
            runCatching {
                rule.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()
            }.getOrDefault(false)
        }
    }

    @Test
    fun verlauf_zeigt_den_ausloesenden_zeitplan() {
        // Der Start-Tab ist „Aufnehmen“ — dort steht der Verlauf.
        waitFor("Letzte Sitzungen")
        rule.onAllNodesWithText("Letzte Sitzungen")[0].fetchSemanticsNode()

        waitFor("Zeitplan:", substring = true)
        assertTrue(
            "Die Verlaufszeile muss mit dem Zeitplan beginnen (G6)",
            rule.onAllNodesWithText("Zeitplan: Mo–Fr 07:30", substring = true)
                .fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    fun verlauf_zeigt_sender_dauer_und_grund() {
        waitFor("DRS 3", substring = true)

        // Zeile 1: wann + Sender, Zeile 2: Dauer + Details (Dateien, Bytes, Grund).
        assertTrue(
            "Sender fehlt im Verlauf",
            rule.onAllNodesWithText("DRS 3", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "Dauer fehlt im Verlauf",
            rule.onAllNodesWithText("1 h 30 min", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "Grund fehlt im Verlauf",
            rule.onAllNodesWithText("Zeitbudget erschöpft", substring = true)
                .fetchSemanticsNodes().isNotEmpty(),
        )
    }
}
