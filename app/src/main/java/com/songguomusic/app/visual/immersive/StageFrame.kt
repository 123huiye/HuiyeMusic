package com.songguomusic.app.visual.immersive

import android.graphics.Bitmap
import com.songguomusic.app.player.DrumHit
import com.songguomusic.app.ui.glass.GlassParameters

/** Immutable render inputs. Artwork remains owned by the caller and is never recycled here. */
data class StageLyric(
    val key: String,
    val text: String,
    val translation: String? = null,
    val offset: Int,
    /** Position within a supplied line interval, never a word or syllable alignment. */
    val progress: Float = 0f,
    val timedProgress: Boolean = false,
    /** A lyric-cue light envelope, not measured vocal energy or singing detection. */
    val phraseLight: Float = 0f,
)

data class StageCard(
    val key: String,
    val title: String,
    val subtitle: String,
    val artwork: Bitmap? = null,
    val sourceMark: Bitmap? = null,
)

/** Renderer-only values: no preference access or Compose ownership on the GL thread. */
enum class StageGlassMaterialMode(val shaderValue: Float) {
    OFF(0f), BASIC(1f), LIGHT_REFRACTION(2f),
}

data class StageFrame(
    /** Emily owns only cover/lyrics; this renderer retains the existing background and shelf. */
    val renderMusicStage: Boolean = true,
    val playing: Boolean = false,
    val reducedMotion: Boolean = false,
    /** No Compose/Animator clock on GL: system duration scale divided by App speed, once. */
    val manualMotionDurationScale: Float = 1f,
    /** Native View Animator applies the system scale itself; this duration contains App speed only. */
    val revealDurationMillis: Long = 120L,
    val bass: Float = 0f,
    val mid: Float = 0f,
    val treble: Float = 0f,
    val energy: Float = 0f,
    val onset: Float = 0f,
    val beatTracking: Boolean = false,
    val beatId: Long = 0L,
    val beatStrength: Float = 0f,
    val beatAgeSeconds: Float = 0f,
    val beatSnap: Float = 0f,
    val beatFromMap: Boolean = false,
    val nextBeatSeconds: Float = 2f,
    val nextBeatStrength: Float = 0f,
    val audioPositionUs: Long = Long.MIN_VALUE,
    val audioFrameTimeUs: Long = Long.MIN_VALUE,
    val title: String = "",
    val artist: String = "",
    val lyrics: List<StageLyric> = emptyList(),
    val shelfCards: List<StageCard> = emptyList(),
    val shelfPosition: Float = 0f,
    /** Direct shelf dragging or its finite landing, independent of audio playback state. */
    val shelfPositionMoving: Boolean = false,
    val shelfOpen: Boolean = false,
    val detailOpen: Boolean = false,
    /** Shared Compose clock; null keeps standalone renderer fixtures compatible. */
    val shelfReveal: Float? = null,
    val detailReveal: Float? = null,
    val orbitX: Float = 0f,
    val orbitY: Float = 0f,
    /** Stable source + song identity. Artwork delivery must not change this key. */
    val songKey: String = "",
    /** Fractions of the complete TextureView height, including its bottom overlay region. */
    val bottomInsetFraction: Float = 0f,
    val shelfCenterFraction: Float = 0.72f,
    val shelfHeightFraction: Float = 0.14f,
    /** Zero preserves the legacy aspect in renderer-only fixtures. */
    val shelfWidthFraction: Float = 0f,
    /** Space reserved above the card for the source tabs, relative to surface height. */
    val shelfTopInsetFraction: Float = 0f,
    /** One shared scale for the point cloud, lyric planes and their spatial spacing. */
    val stageScale: Float = 1f,
    val stageTopFraction: Float = 0.06f,
    /** Each side, relative to viewport width; supplied from the shared MiniPlayer padding. */
    val stageHorizontalInsetFraction: Float = 0f,
    val artworkTint: Int? = null,
    val artworkPending: Boolean = false,
    /** Exact shared playback-card color; independent of each playlist artwork. */
    val playerGlassTint: Int = 0xFF25352D.toInt(),
    /** Account-qualified catalog identity, independent of the centered card. */
    val playingPlaylistKey: String? = null,
    /** Standalone previews retain light glass; the App supplies its resolved global preference. */
    val glassMaterialMode: StageGlassMaterialMode = StageGlassMaterialMode.LIGHT_REFRACTION,
    /** Shared playback optical light, separate from the glass body and each playlist artwork. */
    val playbackLightTint: Int = 0xFFE1E5EC.toInt(),
    /** Compose dp scale; the renderer projects optical lengths onto its actual card face. */
    val displayDensity: Float = 1f,
    /** Resolved Mini-player optics; null preserves standalone/legacy renderer inputs. */
    val playbackGlassParameters: GlassParameters? = null,
    /** Null keeps the original stage ink; only text foreground RGB uses a custom preference. */
    val textColorArgb: Int? = null,
    /** Immutable last real hit per instrument; sampled on the audio media timeline. */
    val kick: DrumHit = DrumHit.NONE,
    val snare: DrumHit = DrumHit.NONE,
    val hat: DrumHit = DrumHit.NONE,
    /** A silent typed input must not activate the legacy preview detector. */
    val typedDrumTracking: Boolean = false,
)
