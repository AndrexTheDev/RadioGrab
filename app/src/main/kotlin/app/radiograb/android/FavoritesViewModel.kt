package app.radiograb.android

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import app.radiograb.capture.StationRef
import app.radiograb.json.Json
import app.radiograb.json.JsonValue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Lieblingssender (M2): eine kurze Liste, die **ohne Netz** da ist.
 *
 * Warum nicht Room: Favoriten sind ein Dutzend bis ein paar hundert Zeilen ohne Beziehungen und
 * ohne Abfragen — dafür eine Datenbank samt Codegenerator in den Build zu holen wäre Aufwand ohne
 * Nutzen. Gespeichert wird ein kleines JSON im `SharedPreferences` (dieselbe Ablage wie die
 * Einstellungen); sobald die Bibliothek ihre Room-Datenbank bekommt (Verlauf, Dedup, „Needs
 * review“), ziehen die Favoriten als Tabelle mit — das Format hier ist schon eine Liste von
 * Sender-Objekten.
 *
 * Der Zustand liegt in einem `ViewModel`, damit Aufnahme- und Live-Tab **dieselbe** Instanz sehen
 * (beide hängen am `ViewModelStore` der Activity): Stern im einen Tab, sofort sichtbar im anderen.
 */
class FavoritesViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = application.applicationContext
        .getSharedPreferences(NAME, Context.MODE_PRIVATE)

    private val _favorites = MutableStateFlow(load())
    val favorites: StateFlow<List<StationRef>> = _favorites.asStateFlow()

    /** Kennzeichen für die Stern-Anzeige in Listen. */
    fun isFavorite(streamUrl: String): Boolean =
        _favorites.value.any { it.streamUrl == streamUrl }

    /** Stern an/aus; die Liste bleibt in der Reihenfolge des Hinzufügens (max. [MAX_ENTRIES]). */
    fun toggle(station: StationRef) {
        val current = _favorites.value
        val next = if (current.any { it.streamUrl == station.streamUrl }) {
            current.filterNot { it.streamUrl == station.streamUrl }
        } else {
            (current + station).takeLast(MAX_ENTRIES)
        }
        _favorites.value = next
        prefs.edit().putString(KEY, encode(next)).apply()
    }

    private fun load(): List<StationRef> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        val root = Json.parseOrNull(raw) as? JsonValue.Arr ?: return emptyList()
        return root.items.mapNotNull { item ->
            val fields = item.asObject() ?: return@mapNotNull null
            val url = (fields["url"] as? JsonValue.Str)?.value ?: return@mapNotNull null
            if (url.isBlank()) return@mapNotNull null
            val name = (fields["name"] as? JsonValue.Str)?.value ?: url
            val uuid = (fields["uuid"] as? JsonValue.Str)?.value ?: url
            StationRef(uuid = uuid, name = name, streamUrl = url)
        }
    }

    companion object {
        private const val NAME = "radiograb_favorites"
        private const val KEY = "stations"
        private const val MAX_ENTRIES = 200

        /** JSON von Hand — drei Felder brauchen keinen Serialisierer. */
        internal fun encode(stations: List<StationRef>): String =
            stations.joinToString(prefix = "[", postfix = "]") { station ->
                """{"uuid":${quote(station.uuid)},"name":${quote(station.name)},"url":${quote(station.streamUrl)}}"""
            }

        private fun quote(value: String): String {
            val escaped = value
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", " ")
                .replace("\r", " ")
                .replace("\t", " ")
            return "\"$escaped\""
        }
    }
}
