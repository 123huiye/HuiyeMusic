package com.songguomusic.app.ui.screens.home

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.songguomusic.app.ui.components.GlassPressKind
import com.songguomusic.app.ui.components.LiquidGlassDialogFrame
import com.songguomusic.app.ui.components.LocalGlassPanelMotion
import com.songguomusic.app.ui.components.SoftLiquidActiveOnLight
import com.songguomusic.app.ui.components.SoftLiquidActiveTint
import com.songguomusic.app.ui.components.glassCommittedAction
import com.songguomusic.app.ui.components.glassDismissAction
import com.songguomusic.app.ui.components.rememberGlassDialogSiblingOverlayHost
import com.songguomusic.app.ui.components.rememberGlassIconIndication
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.LocalSurfaceSource
import com.songguomusic.app.ui.motion.referenceCardSmoothPhase
import com.songguomusic.app.ui.theme.SongText as Text
import com.songguomusic.app.update.UpdateActionButton
import java.time.LocalDate
import kotlin.math.PI
import kotlin.math.sin

private const val ReplayDialogTitle = "回听这一天？"
private const val ReplayDialogWithoutOpener = "listening_wall_replay_without_opener"

@Composable
internal fun ListeningWallReplayDialog(
    date: LocalDate,
    filtersSources: Boolean,
    glassColor: Color,
    onDismiss: () -> Unit,
    onConfirm: (skipFuturePrompt: Boolean) -> Unit,
    sourceKey: String? = null,
) {
    var skipFuturePrompt by remember(date, sourceKey) { mutableStateOf(false) }
    val surfaceSource = LocalSurfaceSource.current
    val motionKey = remember(surfaceSource, sourceKey) {
        val live = sourceKey?.let(surfaceSource::returnAnchor)
        val recent = surfaceSource.recentAnchor()
        sourceKey?.takeIf { live?.visual != null && live.visual === recent?.visual }
            ?: ReplayDialogWithoutOpener
    }
    val anchored = motionKey != ReplayDialogWithoutOpener
    val overlayHost = if (anchored) rememberGlassDialogSiblingOverlayHost() else null
    LiquidGlassDialogFrame(
        title = ReplayDialogTitle,
        song = null,
        glassColor = glassColor,
        onDismiss = onDismiss,
        showHeader = false,
        preserveBackdropColor = true,
        readingSurfaceBlurDp = 9f,
        overlayHost = overlayHost,
        overlayTag = "listening_wall_replay_overlay",
        buttonGlassExpansion = anchored,
        refractCardContent = false,
        motionSourceKey = motionKey,
        reopenInputAllowed = false,
        cardCenterYFraction = .5f,
        cardHorizontalPadding = 24.dp,
        cardCenterAboveIme = true,
        keepCardOpenerVisible = true,
        cardOpeningBounce = true,
    ) {
        val panel = LocalGlassPanelMotion.current
        val acceptsInput = panel?.closing != true && panel?.parentBackGestureActive != true
        val colors = MaterialTheme.colorScheme
        val ink = colors.onSurface
        val accent = SoftLiquidActiveTint
        val dismiss = glassDismissAction(onDismiss)
        val confirm = glassCommittedAction { onConfirm(skipFuturePrompt) }
        val motion = LocalSongMotion.current
        val checkProgress = animateFloatAsState(
            targetValue = if (skipFuturePrompt) 1f else 0f,
            animationSpec = motion.micro(durationMillis = 230),
            label = "replaySkipPromptCheck",
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    if (anchored && panel != null) {
                        // Predictive Back previews only the first 12% of the return.
                        alpha = referenceCardSmoothPhase(panel.referenceVisualProgress, .72f, .87f)
                    }
                }
                .padding(horizontal = 20.dp, vertical = 18.dp)
                .testTag("listening_wall_replay_dialog"),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = ReplayDialogTitle,
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = ink,
                )
                Text(
                    text = "${date.monthValue}月${date.dayOfMonth}日",
                    modifier = Modifier.padding(top = 4.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.onSurfaceVariant,
                )
                Text(
                    text = if (filtersSources) "将替换当前队列，按当天记录回听所选音源。"
                    else "将替换当前队列，按当天记录顺序回听。",
                    modifier = Modifier.padding(top = 12.dp, bottom = 5.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = ink,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("wall_day_replay_skip_prompt")
                        .toggleable(
                            value = skipFuturePrompt,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = rememberGlassIconIndication(GlassPressKind.Row, recordSourceAnchor = false),
                            enabled = acceptsInput,
                            role = Role.Checkbox,
                            onValueChange = { skipFuturePrompt = it },
                        ),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = skipFuturePrompt,
                        onCheckedChange = null,
                        modifier = Modifier.graphicsLayer {
                            val lift = sin(PI * checkProgress.value.coerceIn(0f, 1f)).toFloat()
                            scaleX = 1f + .14f * lift
                            scaleY = scaleX
                        },
                        colors = CheckboxDefaults.colors(
                            checkedColor = SoftLiquidActiveOnLight,
                            uncheckedColor = ink.copy(alpha = .62f),
                            checkmarkColor = Color.White,
                        ),
                    )
                    Text("下次不再提示", style = MaterialTheme.typography.bodyMedium, color = ink)
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                UpdateActionButton(
                    label = "取消",
                    onClick = dismiss,
                    modifier = Modifier.weight(1f).testTag("archive_cancel_replay_day"),
                    containerColor = ink.copy(alpha = .06f),
                    borderColor = ink.copy(alpha = .16f),
                    contentColor = ink,
                    enabled = acceptsInput,
                    visualEnabled = true,
                )
                UpdateActionButton(
                    label = "开始回听",
                    onClick = confirm,
                    modifier = Modifier.weight(1f).testTag("archive_confirm_replay_day"),
                    containerColor = accent.copy(alpha = .20f),
                    borderColor = accent.copy(alpha = .46f),
                    contentColor = ink,
                    enabled = acceptsInput,
                    visualEnabled = true,
                )
            }
        }
    }
}
