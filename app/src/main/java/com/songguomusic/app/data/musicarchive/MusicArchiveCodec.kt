package com.songguomusic.app.data.musicarchive

import com.songguomusic.app.data.listening.ListeningRecordCodec
import com.songguomusic.app.data.listening.isOnlineListeningSource
import java.time.LocalDate
import java.time.DateTimeException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Portable memories contain no Song resolver data, credentials or copied activity segments. */
object MusicArchiveCodec {
    const val MAX_MEMORIES = 10_000
    const val MAX_STORY_LENGTH = 4_000
    private val json = Json { ignoreUnknownKeys = false; encodeDefaults = true }

    fun validateBackup(backup: MusicArchiveBackup) {
        require(backup.memories.size <= MAX_MEMORIES) { "记忆数量超出备份容量" }
        require(backup.memories.map { it.id }.toSet().size == backup.memories.size) { "重复音乐记忆" }
        backup.memories.forEach(::validateMemory)
    }

    fun validateMemory(memory: MusicArchiveMemory) {
        require(memory.id.length in 1..512 && memory.id.isNotBlank()) { "记忆身份不完整" }
        validateDate(memory.date)
        require(memory.story.length <= MAX_STORY_LENGTH) { "记忆文字最多4000字" }
        require(memory.mood == null || MusicArchiveMood.entries.any { it.name == memory.mood }) { "未知心情" }
        require(memory.story.isNotBlank() || memory.mood != null || memory.track != null) { "请写下文字或选择心情" }
        require(memory.createdAt >= 0 && memory.updatedAt >= memory.createdAt) { "记忆保存时间不完整" }
        memory.track?.let(::validateTrack)
    }

    private val isoDateRegex = Regex("\\d{4}-\\d{2}-\\d{2}")

    fun validateDate(value: String): LocalDate {
        require(isoDateRegex.matches(value)) { "请选择完整日期" }
        return try { LocalDate.parse(value).also { require(it.year in 1..9999 && it.toString() == value) } }
        catch (_: DateTimeException) { throw IllegalArgumentException("请选择有效日期") }
    }

    fun validateTrack(track: MusicArchiveTrackReference) {
        require(track.eventId.length in 1..512 && track.eventId.isNotBlank()) { "原记录身份不完整" }
        validateDate(track.activityDate)
        require(track.trackKey.length in 1..1536 && track.accountScopeKey.length in 1..1536)
        val kind = track.trackKey.substringBefore(':')
        when (kind) {
            "ONLINE", "FALLBACK" -> {
                val remaining = track.trackKey.substringAfter(':')
                val source = if (remaining.startsWith("PLUGIN:")) {
                    "PLUGIN:${remaining.removePrefix("PLUGIN:").substringBefore(':')}"
                } else remaining.substringBefore(':')
                require(isOnlineListeningSource(source) && remaining.removePrefix("$source:").isNotBlank() &&
                    remaining.startsWith("$source:")) { "歌曲原来源不完整" }
                require(track.accountScopeKey == "GUEST:$source" || track.accountScopeKey == "UNRESOLVED:$source" ||
                    track.accountScopeKey.startsWith("ONLINE:$source:") && track.accountScopeKey.removePrefix("ONLINE:$source:").isNotBlank()) { "歌曲账号作用域不一致" }
            }
            "LOCAL" -> {
                val remaining = track.trackKey.removePrefix("LOCAL:")
                val device = remaining.substringBeforeLast(':', "")
                require(device.isNotBlank() && remaining.substringAfterLast(':').toLongOrNull()?.let { it >= 0 } == true &&
                    track.accountScopeKey == "LOCAL:$device") { "本地歌曲设备作用域不一致" }
            }
            else -> error("未知歌曲身份")
        }
        require(ListeningRecordCodec.sanitizeMetadata(track.metadata) == track.metadata) { "记忆含不安全的封面地址" }
    }

    fun encodeTrack(track: MusicArchiveTrackReference): String = track.also(::validateTrack).let { json.encodeToString(it) }
    fun decodeTrack(value: String): MusicArchiveTrackReference {
        require(value.length <= 40_000) { "歌曲快照过大" }
        return json.decodeFromString<MusicArchiveTrackReference>(value).also(::validateTrack)
    }
}
