package com.songguomusic.app.ui.glass

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Single source of truth for SONG's 7-layer UI visual & motion hierarchy (L0–L6).
 *
 * - L0 Background Producer: ambient/collage/stage backdrop recorded once; never self-samples.
 * - L1 Content Surface: page cards and list containers ([GlassRenderRole.CONTENT]); inner nested
 *   containers use lightweight fills without second-pass lens refraction.
 * - L2 Floating Chrome: persistent navigation bar, mini-player, header circular/capsule controls
 *   ([GlassRenderRole.CONTROL] / SharedShellOptics).
 * - L2.5 Selection Lens: travelling high-clarity magnifying glass droplet (ChromeMaterialRole.Lens).
 * - L3 Full-Screen Page Overlay: NowPlaying, immersive stage, expanded search.
 * - L4 Contextual Popover: anchored More/overflow/quality/account menus (PopoverOptics).
 * - L5 Modal Sheet & Dialog: SourceModalSheet, Queue, Tuning, SleepTimer, Comments, Pickers.
 * - L6 Global Notice: top action notice capsule following the same spring-response clock.
 */
internal object UiLayerSpec {
    // L1 — Page Content Cards
    val ContentCardRole = GlassRenderRole.CONTENT
    val ContentCardRadius = 24.dp
    val ContentHeroCardRadius = 28.dp

    // L2 — Floating Chrome & Controls
    val FloatingControlRole = GlassRenderRole.CONTROL
    val FloatingCapsuleShape = RoundedCornerShape(percent = 50)
    val ActionCapsuleHeight = 40.dp
    val ActionCapsuleTouchMinHeight = 48.dp
    val ActionCapsuleDividerHeight = 18.dp
    val ActionCapsuleDividerWidth = 1.dp

    // L4 — Contextual Popovers & Menus
    val PopoverMorphCornerRadius = 30.dp
    val PopoverFallbackCornerRadius = 20.dp

    // L5 — Modal Sheets & Panels
    val ModalSheetCornerRadius = 30.dp
    val ModalSheetShape = RoundedCornerShape(ModalSheetCornerRadius)
    val SheetHandleWidth = 32.dp
    val SheetHandleHeight = 3.5.dp
    val SheetHandleShape = RoundedCornerShape(2.dp)
    val SheetHandleColor = Color.White.copy(alpha = 0.28f)
    val SheetDismissThresholdDp = 96.dp
    val SheetDismissVelocityDpPerSec = 900.dp

    /**
     * Maximum visual return progress during interactive pull-down predictive preview on L5 sheets.
     * Matches the restrained 12% side-back preview (`cardBackPreviewProgress`) so a modal sheet
     * communicates dismiss intent clearly without collapsing across the full screen before release.
     */
    const val SheetPullPreviewMax = 0.16f
    const val SheetPullPreviewResistanceRatio = 0.65f

    /**
     * Bounded rubber-band preview for interactive downward pull-to-dismiss on the Full Player (L3).
     * Unified with L5 sheets and edge-back previews so holding and pulling down signals return
     * intent cleanly without dragging the entire player off-screen before finger release.
     */
    const val PlayerPullPreviewMax = 0.10f
    const val PlayerPullDismissThresholdFraction = 0.14f
    const val PlayerPullPreviewResistanceRatio = 0.65f
}
