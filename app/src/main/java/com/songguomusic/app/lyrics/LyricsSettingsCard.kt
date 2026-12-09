package com.songguomusic.app.lyrics

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.songguomusic.app.R
import com.songguomusic.app.data.prefs.LYRICS_OFFSET_LIMIT_MS
import com.songguomusic.app.data.prefs.MAX_LYRICS_FONT_SIZE_SP
import com.songguomusic.app.data.prefs.MIN_LYRICS_FONT_SIZE_SP
import com.songguomusic.app.ui.components.GlassDialogSiblingOverlay
import com.songguomusic.app.ui.components.GlassIconButton
import com.songguomusic.app.ui.components.GlassMaterialTheme
import com.songguomusic.app.ui.components.GlassSwitch
import com.songguomusic.app.ui.components.LiquidGlassDialogFrame
import com.songguomusic.app.ui.components.LocalCoverBackdrop
import com.songguomusic.app.ui.components.LocalGlassDarkInk
import com.songguomusic.app.ui.components.LocalPopupCoverBackdrop
import com.songguomusic.app.ui.components.LocalRootCardSlotBridge
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.components.RootAccountSettingsCardHost
import com.songguomusic.app.ui.components.RootCardTarget
import com.songguomusic.app.ui.components.SettingsCardPlacement
import com.songguomusic.app.ui.components.SettingsReferenceGlassColorScheme
import com.songguomusic.app.ui.components.SettingsReferenceGlassInk
import com.songguomusic.app.ui.components.SoftLiquidPearlWhite
import com.songguomusic.app.ui.components.SoftLiquidSettingsIcon
import com.songguomusic.app.ui.components.chrome.LocalSongChromeDark
import com.songguomusic.app.ui.components.rememberGlassDialogSiblingOverlayHost
import com.songguomusic.app.ui.components.rememberRootAccountSettingsState
import com.songguomusic.app.ui.motion.LocalSurfaceSource
import com.songguomusic.app.ui.motion.recordSurfaceVisual
import com.songguomusic.app.ui.motion.rememberFloatingButtonCardBackdrop
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.surfaceControlSource
import com.songguomusic.app.ui.theme.SongText as Text
import kotlin.math.roundToInt

private const val LyricsSettingsSource = "lyrics_settings_button"
private const val LyricsSettingsBody = "lyrics_settings_card"
private const val LyricsSettingsReturn = "lyrics_settings_reopen"

@Composable
internal fun LyricsSettingsAction(
    enabled: Boolean,
    showTranslation: Boolean,
    offsetMs: Long,
    fontSizeSp: Float,
    glassColor: Color,
    onShowTranslationChange: (Boolean) -> Unit,
    onOffsetChange: (Long) -> Unit,
    onFontSizeChange: (Float) -> Unit,
    slotSize: Dp,
) {
    val title = stringResource(R.string.lyrics_settings)
    val surfaceSource = LocalSurfaceSource.current
    val anchor = { surfaceSource.returnAnchor(LyricsSettingsSource) }
    val hostCandidate = if (Build.VERSION.SDK_INT >= 33) rememberGlassDialogSiblingOverlayHost() else null
    val host = remember(hostCandidate) { hostCandidate?.takeIf { it.canAttach() } }
    val card = rememberRootAccountSettingsState()
    var fallbackOpen by remember { mutableStateOf(false) }
    val visual = rememberSurfaceVisual()
    val glyph = rememberSurfaceVisual()
    val dark = LocalSongChromeDark.current
    val firstFieldHeight = with(LocalDensity.current) { 52.dp.roundToPx() }
    SideEffect {
        visual.foreground = glyph
        visual.fixedGlassDark = dark
    }
    val sourceSize = 38.dp
    Box(Modifier.size(slotSize), contentAlignment = Alignment.Center) {
        Box(
            Modifier.offset(x = (slotSize - sourceSize) / 2)
                .size(sourceSize)
                .surfaceControlSource(visual, listOf(LyricsSettingsSource), sourceSize / 2, embeddedIcon = true),
            contentAlignment = Alignment.Center,
        ) {
            SoftLiquidSettingsIcon(contentDescription = null, tint = SoftLiquidPearlWhite,
                modifier = Modifier.size(24.dp).recordSurfaceVisual(glyph))
        }
        GlassIconButton(
            onClick = {
                if (host != null && anchor() != null) card.select(RootCardTarget.ACCOUNT, anchor())
                else fallbackOpen = true
            },
            enabled = enabled && !card.present && !fallbackOpen,
            modifier = Modifier.matchParentSize().testTag(LyricsSettingsSource)
                .semantics { contentDescription = title },
            trackSource = false,
            elasticTap = true,
        ) {}
    }

    val fields: @Composable () -> Unit = {
        LyricsSettingsFields(showTranslation, offsetMs, fontSizeSp, onShowTranslationChange,
            onOffsetChange, onFontSizeChange)
    }
    if (host != null && card.present) {
        val backdrop = rememberFloatingButtonCardBackdrop(retained = null, allowRootCapture = true,
            inherited = LocalPopupCoverBackdrop.current ?: LocalCoverBackdrop.current)
        CompositionLocalProvider(LocalPopupCoverBackdrop provides backdrop) {
            GlassDialogSiblingOverlay(host, onHostLost = card::finishImmediately,
                overlayTag = "lyrics_settings_overlay") {
                RootAccountSettingsCardHost(
                    state = card,
                    host = host,
                    glassColor = glassColor,
                    sourceAnchor = { anchor() },
                    eligible = card.closing && card.panel.canReopen,
                    onSelect = { card.select(it, anchor()) },
                    onClosed = {},
                    accountContent = {
                        val slot = requireNotNull(LocalRootCardSlotBridge.current)
                        CompositionLocalProvider(LocalGlassDarkInk provides true) {
                            GlassMaterialTheme(colorScheme = SettingsReferenceGlassColorScheme) {
                                SettingsCardPlacement(anchor = slot::sourceAnchor, onPlaced = slot::onPlaced,
                                    placeContent = { slot.participating },
                                    horizontalPadding = PageCardMetrics.HorizontalPadding) {
                                    Column(Modifier.fillMaxWidth().heightIn(max = 480.dp)
                                        .then(slot.bodyModifier()).testTag(LyricsSettingsBody)
                                        .semantics { paneTitle = title }) {
                                        LyricsSettingsHeader(title, slot::close,
                                            enabled = slot.active && !slot.panel.parentBackGestureActive,
                                            modifier = Modifier.onSizeChanged {
                                                slot.accountHeadingSize = it
                                                slot.accountHeaderHeight = it.height
                                            })
                                        HorizontalDivider(color = SettingsReferenceGlassInk.copy(alpha = .10f))
                                        Box(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
                                            .onSizeChanged { slot.accountFirstRowHeight = it.height.coerceAtMost(firstFieldHeight) }) {
                                            fields()
                                        }
                                    }
                                }
                            }
                        }
                    },
                    settingsContent = {},
                    sourceTargets = listOf(RootCardTarget.ACCOUNT),
                    accountDescription = "重新展开歌词设置",
                    accountSourceTag = LyricsSettingsReturn,
                )
            }
        }
    }
    if (fallbackOpen) {
        LiquidGlassDialogFrame(
            title = title, song = null, glassColor = glassColor, onDismiss = { fallbackOpen = false },
            buttonGlassExpansion = true, motionSourceKey = LyricsSettingsSource,
            keepCardOpenerVisible = true,
            cardHorizontalPadding = PageCardMetrics.HorizontalPadding,
            reopenContentDescription = "重新展开歌词设置", reopenTestTag = LyricsSettingsReturn,
            headerContent = { dismiss, canDismiss -> LyricsSettingsHeader(title, dismiss, canDismiss) },
        ) {
            Box(Modifier.testTag(LyricsSettingsBody).verticalScroll(rememberScrollState())) { fields() }
        }
    }
}

@Composable
private fun LyricsSettingsHeader(title: String, onClose: () -> Unit, enabled: Boolean, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, modifier = Modifier.weight(1f), color = SettingsReferenceGlassInk,
            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        GlassIconButton(onClick = onClose, enabled = enabled, trackSource = false,
            modifier = Modifier.size(44.dp).testTag("lyrics_settings_close")) {
            Icon(Icons.Filled.Close, contentDescription = "关闭歌词设置", tint = SettingsReferenceGlassInk,
                modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun LyricsSettingsFields(
    showTranslation: Boolean,
    offsetMs: Long,
    fontSizeSp: Float,
    onShowTranslationChange: (Boolean) -> Unit,
    onOffsetChange: (Long) -> Unit,
    onFontSizeChange: (Float) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        val translationAction = stringResource(if (showTranslation) R.string.lyrics_translation_disable else R.string.lyrics_translation_enable)
        LyricsSettingsRow("歌词翻译") {
            GlassSwitch(checked = showTranslation, onCheckedChange = onShowTranslationChange, settingsStyle = true,
                modifier = Modifier.testTag("lyrics_translation_switch")
                    .semantics { contentDescription = translationAction })
        }
        HorizontalDivider(color = SettingsReferenceGlassInk.copy(alpha = .10f))
        val timingValue = when {
            offsetMs > 0L -> stringResource(R.string.lyrics_timing_fast_compact, offsetMs / 1_000f)
            offsetMs < 0L -> stringResource(R.string.lyrics_timing_slow_compact, -offsetMs / 1_000f)
            else -> stringResource(R.string.lyrics_timing_zero_compact)
        }
        LyricsSettingsRow(stringResource(R.string.lyrics_timing)) {
            LyricsControlButton(stringResource(R.string.minus_symbol), stringResource(R.string.lyrics_timing_decrease),
                "lyrics_timing_decrease", offsetMs > -LYRICS_OFFSET_LIMIT_MS) { onOffsetChange(previousLyricsOffset(offsetMs)) }
            LyricsSettingsValue(timingValue, "lyrics_timing_value")
            LyricsControlButton(stringResource(R.string.plus_symbol), stringResource(R.string.lyrics_timing_increase),
                "lyrics_timing_increase", offsetMs < LYRICS_OFFSET_LIMIT_MS) { onOffsetChange(nextLyricsOffset(offsetMs)) }
            LyricsControlButton(stringResource(R.string.reset), stringResource(R.string.lyrics_timing_reset),
                "lyrics_timing_reset", offsetMs != 0L, width = 44.dp) { onOffsetChange(0L) }
        }
        HorizontalDivider(color = SettingsReferenceGlassInk.copy(alpha = .10f))
        LyricsSettingsRow(stringResource(R.string.lyrics_font_size)) {
            LyricsControlButton(stringResource(R.string.lyrics_font_decrease_glyph), stringResource(R.string.lyrics_font_decrease),
                "lyrics_font_decrease", fontSizeSp > MIN_LYRICS_FONT_SIZE_SP) { onFontSizeChange(previousLyricsFontSize(fontSizeSp)) }
            LyricsSettingsValue(fontSizeSp.roundToInt().toString(), "lyrics_font_value")
            LyricsControlButton(stringResource(R.string.lyrics_font_increase_glyph), stringResource(R.string.lyrics_font_increase),
                "lyrics_font_increase", fontSizeSp < MAX_LYRICS_FONT_SIZE_SP) { onFontSizeChange(nextLyricsFontSize(fontSizeSp)) }
        }
    }
}

@Composable
private fun LyricsSettingsRow(label: String, controls: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, Modifier.weight(1f), color = SettingsReferenceGlassInk, style = MaterialTheme.typography.bodyMedium)
        controls()
    }
}

@Composable
private fun LyricsSettingsValue(value: String, tag: String) {
    Text(value, Modifier.widthIn(min = 45.dp).testTag(tag), color = SettingsReferenceGlassInk.copy(alpha = .79f),
        style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, maxLines = 1)
}

@Composable
private fun LyricsControlButton(text: String, description: String, tag: String, enabled: Boolean,
    width: Dp = 36.dp, onClick: () -> Unit) {
    GlassIconButton(onClick = onClick, enabled = enabled, trackSource = false,
        modifier = Modifier.size(width, 44.dp).testTag(tag).semantics { contentDescription = description }) {
        Text(text, color = SettingsReferenceGlassInk.copy(alpha = if (enabled) .92f else .38f),
            style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}
