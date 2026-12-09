package com.songguomusic.app.update

import androidx.core.content.FileProvider

/** Only verified updater payloads in files/updates can be shared with the installer. */
class UpdateFileProvider : FileProvider()
