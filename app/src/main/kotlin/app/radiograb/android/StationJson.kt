package app.radiograb.android

import app.radiograb.capture.StationRef
import app.radiograb.json.Json
import app.radiograb.json.JsonValue

/**
 * Sender als JSON — drei Felder, handgeschrieben statt mit Serialisierer.
 *
 * Gelesen wird mit dem Parser des Kerns (`app.radiograb.json`), damit App und Kern dasselbe
 * Verständnis von JSON haben. Genutzt von [FavoritesViewModel] (Liste) und [SessionMarker]
 * (ein Sender).
 */
internal object StationJson {

    fun encode(station: StationRef): String =
        """{"uuid":${quote(station.uuid)},"name":${quote(station.name)},"url":${quote(station.streamUrl)}}"""

    fun encodeList(stations: List<StationRef>): String =
        stations.joinToString(prefix = "[", postfix = "]") { encode(it) }

    fun decode(text: String?): StationRef? {
        if (text.isNullOrBlank()) return null
        val fields = Json.parseOrNull(text)?.asObject() ?: return null
        val url = (fields["url"] as? JsonValue.Str)?.value ?: return null
        if (url.isBlank()) return null
        val name = (fields["name"] as? JsonValue.Str)?.value ?: url
        val uuid = (fields["uuid"] as? JsonValue.Str)?.value ?: url
        return StationRef(uuid = uuid, name = name, streamUrl = url)
    }

    fun decodeList(text: String?): List<StationRef> {
        if (text.isNullOrBlank()) return emptyList()
        val root = Json.parseOrNull(text) as? JsonValue.Arr ?: return emptyList()
        return root.items.mapNotNull { item ->
            val fields = item.asObject() ?: return@mapNotNull null
            val url = (fields["url"] as? JsonValue.Str)?.value ?: return@mapNotNull null
            if (url.isBlank()) return@mapNotNull null
            val name = (fields["name"] as? JsonValue.Str)?.value ?: url
            val uuid = (fields["uuid"] as? JsonValue.Str)?.value ?: url
            StationRef(uuid = uuid, name = name, streamUrl = url)
        }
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
