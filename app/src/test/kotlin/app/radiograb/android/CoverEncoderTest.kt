package app.radiograb.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

/**
 * Ebene **L1** (`docs/12`): Cover für die Datei verkleinern (`CoverEncoder`).
 *
 * Warum das zählt: Ein Cover landet im ID3-Tag (`APIC`). Ist es zu groß, wächst die Datei um
 * Megabyte, und manche Player verweigern den Tag ganz (G8). Zu klein/zu grob, und das Bild ist
 * Matsch. Beides prüft niemand von Hand — hier schon.
 *
 * `GraphicsMode.NATIVE`: Ohne echte Grafik-Implementierung liefert Robolectric Attrappen-Bitmaps,
 * und der Test würde nur die Attrappe messen.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CoverEncoderTest {

    /** Ein Bild, das sich schlecht komprimieren lässt (Farbverlauf + Rauschen). */
    private fun bild(breite: Int, hoehe: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(breite, hoehe, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint()
        for (y in 0 until hoehe step 4) {
            for (x in 0 until breite step 4) {
                paint.color = Color.rgb((x * 7) % 256, (y * 13) % 256, ((x + y) * 3) % 256)
                canvas.drawRect(x.toFloat(), y.toFloat(), (x + 4).toFloat(), (y + 4).toFloat(), paint)
            }
        }
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    private fun kantenlaenge(jpeg: ByteArray): Pair<Int, Int> {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)
        return options.outWidth to options.outHeight
    }

    @Test
    fun grosses_bild_wird_unter_die_grenze_gebracht() {
        val jpeg = CoverEncoder.shrink(bild(1600, 1600))

        assertNotNull("aus einem echten Bild muss ein Cover werden", jpeg)
        assertTrue(
            "Cover ist ${jpeg!!.size} Bytes, erlaubt sind ${CoverEncoder.MAX_EMBED_BYTES}",
            jpeg.size <= CoverEncoder.MAX_EMBED_BYTES,
        )
        val (breite, hoehe) = kantenlaenge(jpeg)
        assertTrue("längste Kante $breite > ${CoverEncoder.MAX_SIDE}", maxOf(breite, hoehe) <= CoverEncoder.MAX_SIDE)
    }

    @Test
    fun ein_kleines_bild_bleibt_klein() {
        val jpeg = CoverEncoder.shrink(bild(200, 120))

        assertNotNull(jpeg)
        val (breite, hoehe) = kantenlaenge(jpeg!!)
        // Kein Hochskalieren: Was schon klein ist, wird nicht künstlich aufgeblasen.
        assertTrue("Breite $breite", breite <= 200)
        assertTrue("Höhe $hoehe", hoehe <= 120)
    }

    @Test
    fun ein_sehr_strenges_limit_wird_entweder_erfuellt_oder_ehrlich_verneint() {
        // 2 KB sind für ein 800×800-Farbverlaufsbild kaum zu schaffen. Erlaubt ist beides —
        // wichtig ist, dass nie ein zu großes Bild als „passt schon“ zurückkommt.
        val ergebnis = CoverEncoder.shrink(bild(800, 800), maxBytes = 2 * 1024)
        if (ergebnis != null) {
            assertTrue("Cover mit ${ergebnis.size} Bytes überschreitet das Limit", ergebnis.size <= 2 * 1024)
        }
    }

    @Test
    fun keine_bilddaten_ergeben_null_statt_einer_ausnahme() {
        assertNull(CoverEncoder.shrink(ByteArray(0)))
        assertNull("zufällige Bytes sind kein Bild", CoverEncoder.shrink("kein JPEG".toByteArray()))
        assertNull(CoverEncoder.thumbnail(null))
        assertNull(CoverEncoder.thumbnail(ByteArray(0)))
    }

    @Test
    fun vorschaubild_haelt_die_kante_ein() {
        val klein = CoverEncoder.thumbnail(bild(900, 600), maxSide = 160)

        assertNotNull(klein)
        assertTrue("Vorschau ist ${klein!!.width}×${klein.height}", maxOf(klein.width, klein.height) <= 160)
    }
}
