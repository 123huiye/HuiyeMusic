package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.PLAYBACK_AVAILABLE_QUALITIES_KEY
import com.songguomusic.app.data.model.PLAYBACK_UNAVAILABLE_QUALITIES_KEY
import com.songguomusic.app.data.model.availablePlaybackQualities
import com.songguomusic.app.data.model.hasPlaybackQualityAvailability
import com.songguomusic.app.data.model.unavailablePlaybackQualities
import com.songguomusic.app.data.model.withPlaybackQualityAvailability
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.contentOrNull

private const val CatalogVersionKey = "netease_quality_catalog_version"
private const val CatalogCheckedAtKey = "netease_quality_catalog_checked_at"
private const val CatalogVersion = "1"
private const val CatalogLifetimeMillis = 6 * 60 * 60 * 1000L

private val CatalogFields = linkedMapOf(
    PlaybackQuality.SKY to listOf("sk", "sks"),
    PlaybackQuality.JYMASTER to listOf("jm"),
    PlaybackQuality.VIVID to listOf("vi"),
    PlaybackQuality.JYEFFECT to listOf("je"),
    PlaybackQuality.HI_RES to listOf("hr"),
    PlaybackQuality.LOSSLESS to listOf("sq"),
    PlaybackQuality.HIGH to listOf("h"),
    PlaybackQuality.STANDARD to listOf("l", "m"),
)

/** An explicit null proves absence; an omitted/malformed field does not. Never infer special tiers. */
internal fun neteaseQualityCatalogAvailability(
    data: JsonObject,
    expectedSongId: Long,
): NeteasePlaybackAvailability? {
    if ((data["songId"] as? JsonPrimitive)?.longOrNull != expectedSongId) return null
    val available = linkedSetOf<PlaybackQuality>()
    val unavailable = linkedSetOf<PlaybackQuality>()
    CatalogFields.forEach { (quality, keys) ->
        if (quality == PlaybackQuality.SKY) {
            // This player requests sky/c51, not the default stereo surround rendition.
            when (surroundCatalogAvailable(data)) {
                true -> available += quality
                false -> unavailable += quality
                null -> Unit
            }
            return@forEach
        }
        val files = keys.map { data[it] }
        when {
            files.any(::isCatalogAudioFile) -> available += quality
            keys.all(data::containsKey) && files.all { it == JsonNull } -> unavailable += quality
        }
    }
    return NeteasePlaybackAvailability(available, unavailable, available.isNotEmpty() || unavailable.isNotEmpty())
        .takeIf { it.known }
}

private fun isCatalogAudioFile(file: JsonElement?): Boolean = file is JsonObject && (
    ((file["br"] as? JsonPrimitive)?.longOrNull ?: 0L) > 0L ||
        ((file["size"] as? JsonPrimitive)?.longOrNull ?: 0L) > 0L
    )

private fun surroundCatalogAvailable(data: JsonObject): Boolean? {
    val defaultVariant = data["sk"]
    val alternatives = data["sks"]
    val variants = listOfNotNull(defaultVariant?.takeUnless { it == JsonNull }) +
        (alternatives as? JsonArray).orEmpty()
    if (variants.any { isCatalogAudioFile(it) &&
            ((it as JsonObject)["it"] as? JsonPrimitive)?.contentOrNull == "c51" }) return true
    val complete = data.containsKey("sk") && data.containsKey("sks") &&
        (alternatives == JsonNull || alternatives is JsonArray) && variants.all {
            isCatalogAudioFile(it) && !((it as JsonObject)["it"] as? JsonPrimitive)?.contentOrNull.isNullOrBlank()
        }
    return if (complete) false else null
}

internal fun Song.hasFreshNeteaseQualityCatalog(nowMillis: Long = System.currentTimeMillis()): Boolean {
    val checkedAt = platformData[CatalogCheckedAtKey]?.toLongOrNull() ?: return false
    return platformData[CatalogVersionKey] == CatalogVersion &&
        nowMillis - checkedAt in 0 until CatalogLifetimeMillis
}

internal suspend fun inspectNeteaseQualityCatalog(
    song: Song,
    loadDetails: suspend () -> Song,
    loadCatalog: suspend () -> NeteasePlaybackAvailability?,
): Song {
    if (song.hasFreshNeteaseQualityCatalog()) return song
    return coroutineScope {
        val catalog = async { loadCatalog() }
        val detailed = if (song.hasPlaybackQualityAvailability) song else loadDetails()
        catalog.await()?.let { detailed.withNeteaseQualityCatalog(it) } ?: detailed
    }
}

internal fun Song.withNeteaseQualityCatalog(
    availability: NeteasePlaybackAvailability,
    nowMillis: Long = System.currentTimeMillis(),
): Song {
    // Fresh explicit absence must remove a former positive observation, rather than losing to a union.
    val enriched = withPlaybackQualityAvailability(
        available = availablePlaybackQualities.orEmpty() - availability.unavailable + availability.available,
        unavailable = unavailablePlaybackQualities.orEmpty() - availability.available + availability.unavailable,
    )
    val specialTiers = setOf(PlaybackQuality.SKY, PlaybackQuality.JYMASTER, PlaybackQuality.VIVID, PlaybackQuality.JYEFFECT)
    val fullyInspected = (availability.available + availability.unavailable).containsAll(specialTiers)
    val metadata = enriched.platformData - setOf(CatalogVersionKey, CatalogCheckedAtKey)
    return enriched.copy(platformData = metadata + if (fullyInspected) mapOf(
        CatalogVersionKey to CatalogVersion,
        CatalogCheckedAtKey to nowMillis.toString(),
    ) else emptyMap())
}

/** Replace only catalog metadata; retain the latest stream, playback label, progress and account data. */
internal fun Song.withNeteaseAvailabilityFrom(observed: Song): Song {
    if (source != MusicSource.NETEASE || stableKey != observed.stableKey) return this
    val keys = setOf(
        PLAYBACK_AVAILABLE_QUALITIES_KEY, PLAYBACK_UNAVAILABLE_QUALITIES_KEY,
        CatalogVersionKey, CatalogCheckedAtKey,
    )
    return copy(platformData = platformData + observed.platformData.filterKeys(keys::contains))
}
