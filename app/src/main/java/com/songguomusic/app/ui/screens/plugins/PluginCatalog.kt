package com.songguomusic.app.ui.screens.plugins

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

internal fun JsonObject.pluginText(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
internal fun JsonObject.pluginFlag(key: String): Boolean = (get(key) as? JsonPrimitive)?.booleanOrNull == true
internal fun JsonObject.pluginObjects(key: String): List<JsonObject> =
    (get(key) as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()

internal data class PluginCatalogRow(
    val kind: String,
    val value: JsonObject,
    val title: String,
    val subtitle: String = "",
    val image: String = "",
)

/** Keeps each source's actual object and ID so actions go back to the same provider. */
internal fun pluginCatalogRows(payload: JsonElement, method: String): List<PluginCatalogRow> = buildList {
    fun addObjects(objects: List<JsonObject>, kind: String) {
        objects.forEach { value ->
            val title = value.pluginText("name").ifBlank { value.pluginText("title") }
            val artists = value.pluginObjects("artists").joinToString(" / ") { it.pluginText("name") }
            val album = value["album"] as? JsonObject
            val subtitle = when (kind) {
                "track" -> listOf(artists, album?.pluginText("name").orEmpty()).filter(String::isNotBlank).joinToString(" · ")
                "comment" -> value.pluginText("text")
                else -> value.pluginText("subtitle").ifBlank {
                    value.pluginText("owner").ifBlank {
                        value.pluginText("publisher").ifBlank { artists.ifBlank { value.pluginText("description") } }
                    }
                }
            }
            add(PluginCatalogRow(kind, value,
                if (kind == "comment") value.pluginText("author") else title,
                subtitle,
                value.pluginText("imageUrl").ifBlank { album?.pluginText("imageUrl").orEmpty() }))
        }
    }

    fun addSection(section: JsonObject) {
        addObjects(section.pluginObjects("tracks") + section.pluginObjects("episodes"), "track")
        for ((field, kind) in listOf("albums" to "album", "artists" to "artist", "playlists" to "playlist",
            "shows" to "show", "stations" to "station", "links" to "link", "comments" to "comment")) {
            addObjects(section.pluginObjects(field), kind)
        }
        if (section.pluginText("morePage").isNotBlank()) {
            add(PluginCatalogRow("link", JsonObject(mapOf("page" to JsonPrimitive(section.pluginText("morePage")))), "查看全部"))
        }
    }

    if (payload is JsonArray) {
        val kind = when (method) {
            "playlists" -> "playlist"
            "savedAlbums" -> "album"
            "shows" -> "show"
            "stations" -> "station"
            else -> "track"
        }
        addObjects(payload.mapNotNull { it as? JsonObject }, kind)
    } else if (payload is JsonObject) {
        addSection(payload)
        payload.pluginObjects("sections").forEach { section ->
            if (section.pluginText("title").isNotBlank()) {
                add(PluginCatalogRow("heading", section, section.pluginText("title"), section.pluginText("subtitle")))
            }
            val before = size
            addSection(section)
            if (size == before && section.pluginText("empty").isNotBlank()) {
                add(PluginCatalogRow("empty", section, section.pluginText("empty")))
            }
        }
    }
}
