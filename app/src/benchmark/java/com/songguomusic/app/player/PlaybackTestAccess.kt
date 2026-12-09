package com.songguomusic.app.player

import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** Device verification access; excluded from the production release variant. */
@EntryPoint
@InstallIn(SingletonComponent::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
interface PlaybackTestAccess {
    fun backups(): com.songguomusic.app.data.backup.LocalBackupRepository
    fun accounts(): com.songguomusic.app.data.remote.PlatformAccountRepository
    fun player(): PlayerController
    fun sessions(): com.songguomusic.app.data.prefs.PlaybackSessionRepository
}
