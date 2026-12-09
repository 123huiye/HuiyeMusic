package com.songguomusic.app.data.plugins

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** The portable part of a MyGo Music plugin manifest. */
@Serializable
data class PluginManifest(
    val id: String,
    val name: String,
    val version: String,
    val main: String = "index.js",
    val minAppVersion: String? = null,
    val playback: String = "stream",
    val permissions: PluginPermissions = PluginPermissions(),
    val settings: List<PluginSetting> = emptyList(),
    val navigation: List<PluginNavigation> = emptyList(),
    val requestHeaders: JsonElement? = null,
)

@Serializable
data class PluginPermissions(
    val network: List<String> = emptyList(),
    val process: List<String> = emptyList(),
)

@Serializable
data class PluginSetting(
    val key: String,
    val label: String = key,
    val help: String = "",
    val link: String = "",
    val default: JsonElement? = null,
)

@Serializable
data class PluginNavigation(
    val builtin: String? = null,
    val page: String? = null,
    val title: String? = null,
    val icon: String? = null,
)

@Serializable
data class InstalledMusicPlugin(
    val manifest: PluginManifest,
    val enabled: Boolean = false,
    val capabilities: Set<String> = emptySet(),
    val error: String? = null,
    /** Immutable package identity also invalidates a previously loaded runtime. */
    val contentHash: String = "",
)
