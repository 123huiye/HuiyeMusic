package com.songguomusic.app.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.normalizePlaybackQuality
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Evaluates current network transport and estimated downstream bandwidth to cap online audio
 * quality during weak or fluctuating network conditions, preventing playback stalls.
 */
@Singleton
class NetworkQualityAdvisor @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    fun recommendedMaxQuality(): PlaybackQuality? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return null
        val active = cm.activeNetwork ?: return null
        val caps = cm.getNetworkCapabilities(active) ?: return null
        val downKbps = caps.linkDownstreamBandwidthKbps
        val metered = cm.isActiveNetworkMetered || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        val isWifiOrEthernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        val isCellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)

        return when {
            // Very weak / severely constrained link -> standard 128k keeps stream uninterrupted.
            downKbps in 1 until 1_200 -> PlaybackQuality.STANDARD
            // Weak cellular or severely throttled metered link -> high 320k (~1/5 of lossless size).
            isCellular && downKbps in 1 until 8_000 -> PlaybackQuality.HIGH
            !isWifiOrEthernet && metered && downKbps in 1 until 6_000 -> PlaybackQuality.HIGH
            isWifiOrEthernet && downKbps in 1 until 4_000 -> PlaybackQuality.HIGH
            // Moderate mobile / Wi-Fi -> cap ultra-large master/Hi-Res streams at FLAC lossless.
            isCellular && downKbps in 1 until 25_000 -> PlaybackQuality.LOSSLESS
            isWifiOrEthernet && downKbps in 1 until 15_000 -> PlaybackQuality.LOSSLESS
            // Fast Wi-Fi / strong 5G / Ethernet (or unknown bandwidth) -> keep user's full choice.
            else -> null
        }
    }

    fun adaptQuality(source: MusicSource, preferred: PlaybackQuality): PlaybackQuality {
        val normalizedPreferred = normalizePlaybackQuality(source, preferred)
        val cap = recommendedMaxQuality() ?: return normalizedPreferred
        return if (normalizedPreferred.rank > cap.rank) {
            normalizePlaybackQuality(source, cap)
        } else {
            normalizedPreferred
        }
    }
}
