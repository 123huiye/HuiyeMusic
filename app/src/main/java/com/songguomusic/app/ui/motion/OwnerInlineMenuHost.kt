package com.songguomusic.app.ui.motion

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.zIndex
import com.songguomusic.app.ui.components.CoverBackdrop

/** An actual interactive menu stays in its owner's scene from its first composition.
 * The destination host is outside body capture, so the menu never samples itself. */
internal class OwnerInlineMenuRegistry {
    private val hosts = mutableStateMapOf<String, Int>()
    private val slots = mutableStateMapOf<Any, OwnerInlineMenuSlot>()
    private val standaloneBackdropConsumers = mutableStateMapOf<Any, Unit>()
    var foregroundOwner by mutableStateOf<String?>(null)
    var rootButtonCardBackdrop by mutableStateOf<CoverBackdrop?>(null)
    val hasStandaloneBackdropConsumers: Boolean get() = standaloneBackdropConsumers.isNotEmpty()
    fun attachStandaloneBackdrop(token: Any) { standaloneBackdropConsumers[token] = Unit }
    fun detachStandaloneBackdrop(token: Any) { standaloneBackdropConsumers.remove(token) }
    // Source roles stay separate: a player's body cannot replace its owner's page body.
    private val bodyBackdrops = mutableStateMapOf<Pair<String, String>, CoverBackdrop>()
    fun registerBodyBackdrop(key: Pair<String, String>, backdrop: CoverBackdrop) {
        bodyBackdrops[key] = backdrop
    }
    fun removeBodyBackdrop(key: Pair<String, String>, backdrop: CoverBackdrop) {
        // An outgoing producer can dispose after its replacement is already registered.
        if (bodyBackdrops[key] === backdrop) bodyBackdrops.remove(key)
    }
    fun bodyBackdrop(key: Pair<String, String>): CoverBackdrop? = bodyBackdrops[key]
    fun hasHost(owner: String): Boolean = (hosts[owner] ?: 0) > 0
    fun hostCount(owner: String): Int = hosts[owner] ?: 0
    fun attachHost(owner: String) { hosts[owner] = (hosts[owner] ?: 0) + 1 }
    fun detachHost(owner: String) {
        val count = (hosts[owner] ?: 1) - 1
        if (count <= 0) hosts.remove(owner) else hosts[owner] = count
    }
    fun register(token: Any, slot: OwnerInlineMenuSlot) { slots[token] = slot }
    fun remove(token: Any) { slots.remove(token) }
    fun forHost(owner: String, foreground: Boolean): List<OwnerInlineMenuSlot> = slots.values.filter {
        it.owner == owner && (it.aboveChrome && owner == foregroundOwner) == foreground
    }
}

internal class OwnerInlineMenuSlot(val owner: String) {
    var content by mutableStateOf<(@Composable () -> Unit)?>(null)
    var aboveChrome by mutableStateOf(false)
    // Plain CPU draw telemetry for the owned hardware fixture; never schedules another draw.
    var drawCount = 0L
    // The retained Full can move from root chrome into its source destination on push.
    // Keep row remembers and RenderNodes through that owner-local host transfer.
    val render = movableContentOf { content?.invoke() }
}

internal val LocalOwnerInlineMenuExclusion = staticCompositionLocalOf<String?> { null }
internal val LocalRootButtonCardBackdrop = compositionLocalOf<CoverBackdrop?> { null }
internal val LocalForegroundMenuBackdrop = compositionLocalOf<CoverBackdrop?> { null }

/** Only separate windows or true sibling overlays may read the root's completed scene. */
@Composable
internal fun rememberStandaloneButtonCardBackdrop(active: Boolean, retained: CoverBackdrop? = null): CoverBackdrop? {
    val registry = LocalSurfaceSource.current.inlineMenus
    val localRoot = LocalRootButtonCardBackdrop.current
    val owner = LocalSurfaceOwner.current
    val selected = when {
        !active -> null
        owner != null && owner == registry.foregroundOwner -> localRoot
        // The catalog modal lives outside the route provider. Transfer only the active
        // menu's actual root recording, so unrelated ownerless overlays stay idle.
        owner == null && retained != null && retained === registry.rootButtonCardBackdrop -> retained
        else -> null
    }
    DisposableEffect(registry, selected) {
        val token = Any()
        if (selected != null) registry.attachStandaloneBackdrop(token)
        onDispose { if (selected != null) registry.detachStandaloneBackdrop(token) }
    }
    return selected
}

/** Keep the live root recording available when an outgoing menu retires its own capture. */
@Composable
internal fun rememberFloatingButtonCardBackdrop(
    retained: CoverBackdrop?,
    allowRootCapture: Boolean,
    inherited: CoverBackdrop?,
): CoverBackdrop? {
    val standalone = rememberStandaloneButtonCardBackdrop(allowRootCapture, retained)
    return remember(retained, standalone, inherited) {
        derivedStateOf {
            val live = retained?.let { it.liveBodyLookup?.invoke() ?: it }
            live?.takeIf { it.geometrySignal != null && it.coordinates?.isAttached == true && !it.layer.isReleased }
                ?: standalone ?: inherited
        }
    }.value
}

/** The active source can share a root layer above chrome. Retained scenes keep their own depth. */
@Composable
internal fun OwnerInlineMenuHost(owner: String?, foreground: Boolean = false, foregroundBackdrop: CoverBackdrop? = null) {
    val registry = LocalSurfaceSource.current.inlineMenus
    if (owner == null || owner == LocalOwnerInlineMenuExclusion.current) return
    if (!foreground) DisposableEffect(registry, owner) {
        registry.attachHost(owner)
        onDispose { registry.detachHost(owner) }
    }
    val menus = registry.forHost(owner, foreground)
    if (menus.isNotEmpty()) Box(Modifier.fillMaxSize().zIndex(30f).testTag("owner_inline_menu")) {
        menus.forEach { slot -> key(slot) {
            Box(Modifier.fillMaxSize().drawWithContent { drawContent(); slot.drawCount++ }) {
                CompositionLocalProvider(LocalForegroundMenuBackdrop provides foregroundBackdrop) { slot.render() }
            }
        } }
    }
}
