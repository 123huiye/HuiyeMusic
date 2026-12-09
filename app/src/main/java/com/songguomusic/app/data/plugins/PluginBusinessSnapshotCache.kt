package com.songguomusic.app.data.plugins

import com.songguomusic.app.data.cache.MetadataReadCoordinator
import com.songguomusic.app.data.cache.MetadataRefreshState
import com.songguomusic.app.data.cache.MetadataSnapshot
import com.songguomusic.app.data.cache.isTransientMetadataFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement

internal fun isTransientPluginSnapshotFailure(error: Throwable): Boolean =
    isTransientMetadataFailure(error) || error is MusicPluginException && error.code in setOf("network", "timeout")

private fun pluginSnapshotErrorMessage(error: Throwable): String = when {
    isTransientPluginSnapshotFailure(error) -> "网络暂时不可用，请稍后重试"
    error is MusicPluginException && error.code == "signIn" -> "请先登录当前音源后重试"
    else -> "此音源内容更新未完成，请刷新后重试"
}

/** Qualified local values remain observable while one owner-bound read revalidates them. */
internal class PluginBusinessSnapshotCache(
    private val scope: CoroutineScope,
    private val storage: PluginSnapshotStorage,
    private val current: (PluginSnapshotKey) -> Boolean,
    private val changed: (PluginSnapshotKey, MetadataRefreshState, Boolean, Long) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private data class ReadKey(val snapshot: PluginSnapshotKey, val epoch: Long)
    private val guard = Any()
    private val epochs = mutableMapOf<String, Long>()
    private val values = LinkedHashMap<PluginSnapshotKey, PluginStoredSnapshot>(32, .75f, true)
    private val states = LinkedHashMap<PluginSnapshotKey, MetadataRefreshState>()
    private val blocked = LinkedHashMap<PluginSnapshotKey, Exception>()
    private val invalidatedPlugins = mutableSetOf<String>()
    private val restoredStale = mutableSetOf<PluginSnapshotKey>()
    private val background = mutableMapOf<ReadKey, Job>()
    private val reads = MetadataReadCoordinator<ReadKey, PluginStoredSnapshot>(scope,
        clock = now, transientFailure = ::isTransientPluginSnapshotFailure)

    fun state(key: PluginSnapshotKey): MetadataRefreshState = synchronized(guard) {
        states[key] ?: MetadataRefreshState()
    }

    fun accepts(key: PluginSnapshotKey, epoch: Long): Boolean = synchronized(guard) { valid(key, epoch) }

    fun invalidate(pluginId: String) {
        val cancelled = synchronized(guard) {
            epochs[pluginId] = (epochs[pluginId] ?: 0L) + 1L
            invalidatedPlugins += pluginId
            values.keys.removeAll { it.pluginId == pluginId }
            restoredStale.removeAll { it.pluginId == pluginId }
            states.keys.removeAll { it.pluginId == pluginId }
            blocked.keys.removeAll { it.pluginId == pluginId }
            background.filterKeys { it.snapshot.pluginId == pluginId }.values.toList().also {
                background.keys.removeAll { key -> key.snapshot.pluginId == pluginId }
            }
        }
        reads.invalidate { it.snapshot.pluginId == pluginId }
        cancelled.forEach { it.cancel() }
    }

    suspend fun get(key: PluginSnapshotKey, force: Boolean, freshForMs: Long, load: suspend () -> JsonElement): JsonElement =
        getSnapshot(key, force, freshForMs, load).value

    suspend fun getSnapshot(key: PluginSnapshotKey, force: Boolean, freshForMs: Long, load: suspend () -> JsonElement): MetadataSnapshot<JsonElement> {
        val epoch = synchronized(guard) { epochs[key.pluginId] ?: 0L }
        requireCurrent(key, epoch)
        var cached = synchronized(guard) { values[key] }
        if (cached == null) {
            val disk = if (!key.canPersist()) null else try {
                storage.read(key)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            synchronized(guard) {
                requireCurrent(key, epoch)
                cached = values[key] ?: disk?.also {
                    putValue(key, it)
                    if (key.pluginId in invalidatedPlugins) restoredStale += key
                }
            }
        }
        val snapshot = cached?.takeIf { MetadataSnapshot(it.payload, it.storedAt).isRetained(now()) }
        synchronized(guard) {
            requireCurrent(key, epoch)
            if (!force) blocked[key]?.let { throw it }
            if (snapshot != null && states[key] == null) {
                states[key] = MetadataRefreshState(updatedAtMs = snapshot.storedAt, isCached = true)
            }
        }
        if (snapshot != null && !force) {
            if (synchronized(guard) { key in restoredStale } ||
                !MetadataSnapshot(snapshot.payload, snapshot.storedAt).isFresh(now(), freshForMs)) {
                refreshInBackground(ReadKey(key, epoch), load)
            }
            requireCurrent(key, epoch)
            return MetadataSnapshot(snapshot.payload, snapshot.storedAt)
        }
        return try {
            val loaded = read(ReadKey(key, epoch), load)
            requireCurrent(key, epoch)
            MetadataSnapshot(loaded.payload, loaded.storedAt)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            requireCurrent(key, epoch)
            throw error
        }
    }

    private fun refreshInBackground(key: ReadKey, load: suspend () -> JsonElement) {
        val job = synchronized(guard) {
            requireCurrent(key.snapshot, key.epoch)
            if (background.containsKey(key)) return
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    read(key, load)
                } catch (_: CancellationException) {
                    // The owner or shared read was retired.
                } catch (_: Exception) {
                    // The existing value and refresh error remain observable together.
                } finally {
                    synchronized(guard) { background.remove(key) }
                }
            }.also { background[key] = it }
        }
        job.start()
    }

    private suspend fun read(key: ReadKey, load: suspend () -> JsonElement): PluginStoredSnapshot = reads.read(key) {
        val snapshotKey = key.snapshot
        publishState(key, MetadataRefreshState(isRefreshing = true,
            updatedAtMs = synchronized(guard) { values[snapshotKey]?.storedAt },
            isCached = synchronized(guard) { values.containsKey(snapshotKey) }))
        try {
            requireCurrent(snapshotKey, key.epoch)
            val payload = pluginSnapshotPayload(load())
            val snapshot = PluginStoredSnapshot(snapshotKey, now(), payload)
            val updated = synchronized(guard) {
                requireCurrent(snapshotKey, key.epoch)
                val previous = values[snapshotKey]
                putValue(snapshotKey, snapshot)
                restoredStale.remove(snapshotKey)
                blocked.remove(snapshotKey)
                previous?.payload != payload
            }
            try {
                if (snapshotKey.canPersist()) storage.write(snapshot) { publish ->
                    synchronized(guard) {
                        if (valid(snapshotKey, key.epoch)) { publish(); true } else false
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A storage failure leaves the successful memory value available.
            }
            publishState(key, MetadataRefreshState(updatedAtMs = snapshot.storedAt), updated)
            snapshot
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            synchronized(guard) {
                if (valid(snapshotKey, key.epoch) && !isTransientPluginSnapshotFailure(error)) {
                    blocked[snapshotKey] = error
                    while (blocked.size > MAX_ENTRIES) blocked.remove(blocked.keys.first())
                }
            }
            publishState(key, MetadataRefreshState(
                updatedAtMs = synchronized(guard) { values[snapshotKey]?.storedAt },
                isCached = synchronized(guard) { values.containsKey(snapshotKey) }, errorMessage = pluginSnapshotErrorMessage(error)))
            throw error
        }
    }

    private fun publishState(key: ReadKey, state: MetadataRefreshState, contentUpdated: Boolean = false) {
        synchronized(guard) {
            requireCurrent(key.snapshot, key.epoch)
            states[key.snapshot] = state
            while (states.size > MAX_ENTRIES) states.remove(states.keys.first())
            changed(key.snapshot, state, contentUpdated, key.epoch)
        }
    }

    private fun putValue(key: PluginSnapshotKey, value: PluginStoredSnapshot) {
        values[key] = value
        while (values.size > MAX_ENTRIES) {
            val expired = values.keys.first()
            values.remove(expired)
            blocked.remove(expired)
            restoredStale.remove(expired)
        }
    }

    private fun valid(key: PluginSnapshotKey, epoch: Long): Boolean =
        (epochs[key.pluginId] ?: 0L) == epoch && current(key)

    private fun requireCurrent(key: PluginSnapshotKey, epoch: Long) = synchronized(guard) {
        if (!valid(key, epoch)) throw CancellationException("Plugin identity changed")
    }

    private companion object { const val MAX_ENTRIES = 32 }
}
