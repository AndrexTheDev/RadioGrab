package app.radiograb.capture

// TEMPORÄR — Selbsttest der detekt-Schranke, wird im nächsten Commit wieder entfernt.
internal fun detektProbe(): Int {
    return try {
        1
    } catch (error: IllegalStateException) {
    }
}
