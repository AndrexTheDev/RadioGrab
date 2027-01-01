package app.radiograb.capture

// TEMPORÄR — Selbsttest der detekt-Schranke, wird im nächsten Commit wieder entfernt.
internal fun detektProbe(): Int {
    try {
        return 1
    } catch (error: IllegalStateException) {
    }
    return 0
}
