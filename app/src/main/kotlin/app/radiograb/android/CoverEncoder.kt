package app.radiograb.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream

/**
 * Cover auf „Tag-Größe“ bringen, bevor es in die MP3 geht.
 *
 * Warum das nötig ist: Der ID3-Bereich wird beim Anlegen der Datei mit 64 kB **reserviert** und
 * kann später nicht wachsen, ohne die ganze Datei zu verschieben. Ein Cover aus Cover Art Archive
 * ist aber gern 200–400 kB groß. Also: auf höchstens [MAX_SIDE] px skalieren, JPEG-Qualität
 * stufenweise senken, bis das Bild in [MAX_EMBED_BYTES] passt. Passt es gar nicht, gibt es `null`
 * — der Kern schreibt dann ohne Bild weiter (siehe `FileTrackWriter`), die Aufnahme ist wichtiger
 * als das Cover.
 *
 * Alles hier ist reine Bitmap-Arbeit (kein Netz, kein Dateizugriff) und läuft auf dem
 * Hintergrund-Thread des Dienstes bzw. — beim Anzeigen — im UI-Thread auf einem bereits kleinen
 * Bild.
 */
object CoverEncoder {

    /** Obergrenze für das eingebettete Bild; der Rest der 64 kB gehört den Textframes. */
    const val MAX_EMBED_BYTES = 48 * 1024

    /** Längste Kante; 500 px reichen für Benachrichtigung, Lockscreen und Bibliothek. */
    const val MAX_SIDE = 500

    private val QUALITIES = intArrayOf(85, 75, 65, 55, 45)

    /** Verkleinert und komprimiert; `null`, wenn die Bytes kein Bild sind oder nicht klein werden. */
    fun shrink(
        bytes: ByteArray,
        maxBytes: Int = MAX_EMBED_BYTES,
        maxSide: Int = MAX_SIDE,
    ): ByteArray? {
        if (bytes.isEmpty()) return null
        val bitmap = decode(bytes, maxSide) ?: return null
        return encode(bitmap, maxBytes)
    }

    /** Nur dekodieren — für die Bibliotheksliste (kein Recycle, Aufrufer behält das Bitmap). */
    fun thumbnail(bytes: ByteArray?, maxSide: Int = 160): Bitmap? {
        if (bytes == null || bytes.isEmpty()) return null
        return runCatching { decode(bytes, maxSide) }.getOrNull()
    }

    private fun decode(bytes: ByteArray, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxSide && bounds.outHeight / (sample * 2) >= maxSide) {
            sample *= 2
        }
        val decoded = BitmapFactory.decodeByteArray(
            bytes,
            0,
            bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample },
        ) ?: return null

        val longest = maxOf(decoded.width, decoded.height)
        if (longest <= maxSide) return decoded
        val scale = maxSide.toFloat() / longest
        val width = (decoded.width * scale).toInt().coerceAtLeast(1)
        val height = (decoded.height * scale).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(decoded, width, height, true)
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }

    private fun encode(bitmap: Bitmap, maxBytes: Int): ByteArray? {
        try {
            for (quality in QUALITIES) {
                val out = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
                val bytes = out.toByteArray()
                if (bytes.size <= maxBytes) return bytes
            }
            // Letzter Versuch: halbe Kantenlänge, feste Qualität.
            val half = Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width / 2).coerceAtLeast(1),
                (bitmap.height / 2).coerceAtLeast(1),
                true,
            )
            val out = ByteArrayOutputStream()
            half.compress(Bitmap.CompressFormat.JPEG, 70, out)
            if (half !== bitmap) half.recycle()
            val bytes = out.toByteArray()
            return bytes.takeIf { it.size <= maxBytes }
        } finally {
            bitmap.recycle()
        }
    }
}
