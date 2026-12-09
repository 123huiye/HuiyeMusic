package com.songguomusic.app.util

import android.content.Context
import coil3.ImageLoader
import coil3.Uri
import coil3.annotation.ExperimentalCoilApi
import coil3.disk.DiskCache
import coil3.fetch.Fetcher
import coil3.network.CacheStrategy
import coil3.network.ConcurrentRequestStrategy
import coil3.network.ConnectivityChecker
import coil3.network.NetworkFetcher
import coil3.network.NetworkRequest
import coil3.network.NetworkResponse
import coil3.network.okhttp.asNetworkClient
import coil3.request.Options
import okhttp3.Call

/**
 * Delegate fetching to Coil while retaining ownership of a rejected cached body.
 * Coil 3.6.3 drops that snapshot when a strategy disables a cache write. Each
 * fetcher owns a separate lease, so releasing it never closes another request.
 */
@OptIn(ExperimentalCoilApi::class)
internal class ArtworkNetworkFetcherFactory(
    context: Context,
    client: Call.Factory,
) : Fetcher.Factory<Uri> {
    private val networkClient = lazy { client.asNetworkClient() }
    private val connectivityChecker = lazy { ConnectivityChecker(context) }
    private val cacheStrategy: CacheStrategy = ArtworkCacheStrategy()

    override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
        if (data.scheme != "http" && data.scheme != "https") return null
        val cache = lazy { imageLoader.diskCache?.let(::FetcherDiskCache) }
        val strategy = object : CacheStrategy by cacheStrategy {
            override suspend fun write(
                cacheResponse: NetworkResponse?,
                networkRequest: NetworkRequest,
                networkResponse: NetworkResponse,
                options: Options,
            ): CacheStrategy.WriteResult {
                val result = cacheStrategy.write(cacheResponse, networkRequest, networkResponse, options)
                if (result.response == null && cache.isInitialized()) cache.value?.closeUnusedSnapshots()
                return result
            }
        }
        return NetworkFetcher(
            url = data.toString(),
            options = options,
            networkClient = networkClient,
            diskCache = cache,
            cacheStrategy = lazyOf(strategy),
            connectivityChecker = connectivityChecker,
            concurrentRequestStrategy = lazyOf(ConcurrentRequestStrategy.UNCOORDINATED),
        )
    }
}

/** Only openSnapshot is leased; all editing and successful source ownership stay with Coil. */
private class FetcherDiskCache(private val delegate: DiskCache) : DiskCache by delegate {
    private val lock = Any()
    private val snapshots = mutableSetOf<SnapshotLease>()

    override fun openSnapshot(key: String): DiskCache.Snapshot? =
        delegate.openSnapshot(key)?.let { snapshot ->
            SnapshotLease(snapshot).also { synchronized(lock) { snapshots += it } }
        }

    fun closeUnusedSnapshots() {
        val unused = synchronized(lock) { snapshots.toList() }
        unused.forEach { runCatching { it.close() } }
    }

    private inner class SnapshotLease(private val snapshot: DiskCache.Snapshot) : DiskCache.Snapshot {
        private var closed = false
        override val metadata get() = snapshot.metadata
        override val data get() = snapshot.data

        override fun close() = synchronized(lock) {
            if (!closed) {
                closed = true
                snapshots -= this
                snapshot.close()
            }
        }

        override fun closeAndOpenEditor(): DiskCache.Editor? = synchronized(lock) {
            try {
                snapshot.closeAndOpenEditor()
            } finally {
                closed = true
                snapshots -= this
            }
        }
    }
}
