package app.radiograb.android

import kotlin.random.Random

/**
 * Der Code für den Zugriffsschutz des [LanServer] (`docs/07` § 5).
 *
 * Warum überhaupt: Der Server hört auf **allen** Interfaces. Im eigenen WLAN ist das gewollt, im
 * Café-WLAN oder im Firmennetz wäre eine offene Dateiliste dagegen ein Geschenk. Ein Code in der
 * Adresse löst das ohne Konto, ohne TLS und ohne Zertifikat — und weil die App die Adresse
 * inklusive Code anzeigt, kostet er den Nutzer keinen einzigen zusätzlichen Schritt.
 *
 * Warum kein Passwort: Es wird nicht getippt, sondern kopiert/geöffnet. Ein zufälliger Code ist
 * gegen Raten deutlich besser als eine vierstellige PIN und gegen Merken nicht schlimmer.
 */
object LanAccess {

    /** 16 Zeichen aus 31 möglichen ≈ 79 Bit — raten ist aussichtslos, tippen noch zumutbar. */
    const val LENGTH: Int = 16

    /**
     * Ohne `l`, `i`, `o`, `0` und `1`: Der Code steht in der Adresse, die man auch mal abliest oder
     * weiterreicht — `l`/`1` und `o`/`0` sind dabei die einzigen echten Verwechslungen.
     */
    const val ALPHABET: String = "abcdefghjkmnpqrstuvwxyz23456789"

    /**
     * Neuer Code. [random] ist injizierbar, damit der Test einen festen Code prüfen kann; in der App
     * kommt der Standard-Generator (kein `java.security.SecureRandom` nötig: der Code schützt ein
     * LAN, er ist kein Schlüssel für Verschwiegenheit über Jahre).
     */
    fun newToken(random: Random = Random.Default): String = buildString(LENGTH) {
        repeat(LENGTH) { append(ALPHABET[random.nextInt(ALPHABET.length)]) }
    }

    /** Gültig ist alles, was der Generator erzeugen kann — leer heißt „kein Schutz“. */
    fun isValid(token: String?): Boolean =
        token != null && token.isNotEmpty() && token.all { it in ALPHABET }
}
