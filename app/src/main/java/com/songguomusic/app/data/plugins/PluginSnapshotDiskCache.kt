package com.songguomusic.app.data.plugins

import android.content.Context
import com.songguomusic.app.data.cache.MetadataSnapshot
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

@Serializable
data class PluginSnapshotKey(
    val pluginId: String,
    val contentHash: String,
    val accountScope: String?,
    val method: String,
    val resourceId: String = "",
    val section: String = "",
    @Transient private val liveScope: String = "",
) {
    internal fun persistentKey(): PluginSnapshotKey = copy(liveScope = "")
    internal fun hasLiveScope(value: String?): Boolean = liveScope == value
    internal fun liveScopeForEvent(): String = liveScope
    internal fun canPersist(): Boolean = accountScope == "guest" ||
        accountScope?.let { it.startsWith("account:") && it.length > "account:".length } == true
    override fun toString(): String = "PluginSnapshotKey(pluginId=$pluginId, method=$method, resourceId=$resourceId)"
}

@Serializable
data class PluginStoredSnapshot(
    val key: PluginSnapshotKey,
    val storedAt: Long,
    val payload: JsonElement,
    val schema: Int = 1,
)

interface PluginSnapshotStorage {
    suspend fun read(key: PluginSnapshotKey): PluginStoredSnapshot?
    suspend fun write(value: PluginStoredSnapshot, commit: (() -> Unit) -> Boolean)
}

/** Only the fields consumed by PluginAppRepository enter this metadata snapshot. */
internal fun pluginSnapshotPayload(value: JsonElement): JsonElement = when (value) {
    is JsonArray -> JsonArray(value.map(::pluginSnapshotPayload))
    is JsonObject -> JsonObject(value.filterKeys { it in PLUGIN_SNAPSHOT_FIELDS }
        .mapValues { (_, child) -> pluginSnapshotPayload(child) })
    else -> value
}

private val PLUGIN_SNAPSHOT_FIELDS = setOf(
    "id", "name", "title", "imageUrl", "artist", "artists", "album", "show", "showId",
    "tracks", "episodes", "sections", "playlists", "albums", "stations", "shows",
    "duration", "durationMs", "trackCount", "episodeCount", "mine", "fixed", "owner",
    "unavailable", "more",
)

@Singleton
class PluginSnapshotDiskCache internal constructor(
    private val directory: File,
    private val json: Json,
    private val now: () -> Long = System::currentTimeMillis,
    private val atomicMove: (File, File) -> Unit = { from, to ->
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        Unit
    },
) : PluginSnapshotStorage {
    @Inject constructor(@ApplicationContext context: Context, json: Json) :
        this(File(context.filesDir, "plugin_business_snapshots_v1"), json)
    private val files = Mutex()

    override suspend fun read(key: PluginSnapshotKey): PluginStoredSnapshot? = withContext(Dispatchers.IO) {
        files.withLock { readStored(key) }
    }

    private fun readStored(key: PluginSnapshotKey): PluginStoredSnapshot? {
        if (!key.canPersist()) return null
        val file = file(key)
        if (!file.isFile || file.length() > MAX_SNAPSHOT_BYTES) return null
        return try {
            json.decodeFromString(PluginStoredSnapshot.serializer(), file.readText()).takeIf {
                it.schema == 1 && it.key == key.persistentKey() && MetadataSnapshot(it.payload, it.storedAt).isRetained(now())
            }?.let { it.copy(key = key, payload = pluginSnapshotPayload(it.payload)) }
        } catch (_: IOException) {
            null
        } catch (_: SerializationException) {
            null
        }
    }

    override suspend fun write(value: PluginStoredSnapshot, commit: (() -> Unit) -> Boolean) =
        withContext(Dispatchers.IO) {
            files.withLock { writeStored(value, commit) }
        }

    private fun writeStored(value: PluginStoredSnapshot, commit: (() -> Unit) -> Boolean) {
        if (!value.key.canPersist()) return
        val safe = value.copy(key = value.key.persistentKey(), payload = pluginSnapshotPayload(value.payload))
        val bytes = json.encodeToString(PluginStoredSnapshot.serializer(), safe).toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_SNAPSHOT_BYTES) return
        directory.mkdirs()
        val temporary = File.createTempFile("snapshot-", ".tmp", directory)
        try {
            FileOutputStream(temporary).use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            // The owner lock is acquired only here. Callers enter disk IO without that lock.
            val published = commit { atomicMove(temporary, file(value.key)) }
            if (published) trim()
        } finally {
            temporary.delete()
        }
    }

    private fun file(key: PluginSnapshotKey): File {
        val identity = json.encodeToString(PluginSnapshotKey.serializer(), key.persistentKey())
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(identity.toByteArray(Charsets.UTF_8)).toHexString()
        return File(directory, "$digest.json")
    }

    private fun trim() {
        var bytes = 0L
        directory.listFiles()?.filter { it.name.endsWith(".json") }
            ?.sortedByDescending(File::lastModified)?.forEachIndexed { index, file ->
                bytes += file.length()
                if (index >= MAX_FILES || bytes > MAX_TOTAL_BYTES) file.delete()
            }
    }

    internal companion object {
        private const val MAX_SNAPSHOT_BYTES = 4 * 1024 * 1024
        private const val MAX_TOTAL_BYTES = 32L * 1024 * 1024
        private const val MAX_FILES = 64
    }
}
