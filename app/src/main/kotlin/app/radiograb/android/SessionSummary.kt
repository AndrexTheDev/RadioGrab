package app.radiograb.android

/**
 * Der Detailtext einer Verlaufszeile („Letzte Sitzungen“) — bewusst als reine Funktion.
 *
 * Warum ausgelagert: Der Text ist die einzige Stelle, an der ein **Zeitplan** im Verlauf sichtbar
 * wird. Er entsteht aus vier Feldern (`sessions.scheduleLabel`, Dateien, Bytes, Grund) und muss
 * deshalb ohne Android prüfbar sein — die Zeile selbst ist Compose, der Inhalt ist Logik.
 */
object SessionSummary {

    /**
     * @param scheduleLabel Kurzform des Zeitplans („Mo–Fr 07:30, 90 min“) oder `null`, wenn von Hand
     *   gestartet — dann steht kein „Zeitplan:“ davor.
     * @param endReason Grund des Endes („Nutzer hat gestoppt“ …), darf leer sein.
     */
    fun detail(files: Int, bytes: Long, endReason: String?, scheduleLabel: String?): String =
        buildString {
            scheduleLabel?.takeIf { it.isNotBlank() }?.let { append("Zeitplan: ").append(it).append(" · ") }
            append(files).append(" Dateien")
            if (bytes > 0) append(" · ").append("%.1f".format(bytes / 1024.0 / 1024.0)).append(" MB")
            endReason?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
        }
}
