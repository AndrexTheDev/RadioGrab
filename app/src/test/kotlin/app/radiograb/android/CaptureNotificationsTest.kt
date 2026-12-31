package app.radiograb.android

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * Ebene **L1** (`docs/12`): die Aufnahme-Benachrichtigung auf der JVM.
 *
 * Sie ist der einzige Ort, an dem der Nutzer eine laufende Aufnahme **sieht und stoppen** kann
 * (G1). Ein falscher Kanal, ein fehlender `ongoing`-Flag oder ein „Stop“-Knopf, der ins Leere zeigt,
 * fällt auf einem Gerät erst nach 20 Minuten auf — hier in Millisekunden.
 */
@RunWith(RobolectricTestRunner::class)
class CaptureNotificationsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val manager: NotificationManager =
        context.getSystemService(NotificationManager::class.java)

    @Before
    fun kanal_anlegen() {
        CaptureNotifications.ensureChannel(context)
    }

    @Test
    fun kanal_ist_leise_und_ohne_punkt() {
        val kanal = manager.getNotificationChannel(CaptureNotifications.CHANNEL_ID)

        assertNotNull("Kanal fehlt — ab Android 8 wird die Benachrichtigung sonst verworfen", kanal)
        assertEquals(NotificationManager.IMPORTANCE_LOW, kanal.importance)
        assertTrue("kein Badge-Punkt für eine Dauerbenachrichtigung", !kanal.canShowBadge())
        assertEquals(context.getString(R.string.capture_channel_description), kanal.description)
    }

    @Test
    fun benachrichtigung_bleibt_stehen_und_zeigt_titel_und_text() {
        val notification = CaptureNotifications.build(context, "DRS 3", "läuft seit 12 min")

        assertEquals("DRS 3", notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("läuft seit 12 min", notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertTrue(
            "ohne ongoing dürfte der Nutzer sie wegwischen — die Aufnahme liefe unsichtbar weiter",
            notification.flags and Notification.FLAG_ONGOING_EVENT != 0,
        )
        assertTrue("nur einmal klingeln", notification.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
    }

    @Test
    fun stop_knopf_schickt_den_richtigen_broadcast() {
        val notification = CaptureNotifications.build(context, "DRS 3", "läuft")
        val aktion = notification.actions.single()

        assertEquals("Stop", aktion.title.toString())
        val ziel = shadowOf(aktion.actionIntent).savedIntent
        assertEquals(StopCaptureReceiver::class.java.name, ziel.component?.className)
        assertEquals(StopCaptureReceiver.ACTION_STOP, ziel.action)
    }

    @Test
    fun antippen_oeffnet_die_app() {
        val notification = CaptureNotifications.build(context, "DRS 3", "läuft")
        val ziel = shadowOf(notification.contentIntent).savedIntent

        assertEquals(MainActivity::class.java.name, ziel.component?.className)
    }

    @Test
    fun abbrechen_entfernt_die_benachrichtigung() {
        manager.notify(CaptureNotifications.NOTIFICATION_ID, CaptureNotifications.build(context, "a", "b"))
        assertNotNull(shadowOf(manager).getNotification(CaptureNotifications.NOTIFICATION_ID))

        CaptureNotifications.cancel(context)

        assertEquals(null, shadowOf(manager).getNotification(CaptureNotifications.NOTIFICATION_ID))
    }
}
