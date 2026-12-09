package com.songguomusic.app.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset

internal val QueuePlayerDragHorizontalOutset = 8.dp

/** All queue hosts share the same clear lift; only the player's existing side gutters differ. */
internal enum class QueueDragStyle(
    val occludesUnderlyingRows: Boolean,
    val liftedArtistAlpha: Float,
    val shadowElevation: Dp,
    val horizontalOutset: Dp = 0.dp,
) {
    PLAYBACK_BAR(occludesUnderlyingRows = true, liftedArtistAlpha = 0.76f, shadowElevation = 0.dp),
    NOW_PLAYING(occludesUnderlyingRows = true, liftedArtistAlpha = 0.76f, shadowElevation = 0.dp,
        horizontalOutset = QueuePlayerDragHorizontalOutset),
}

// A single recipe prevents floating queues from reintroducing opaque cover-color selection.
internal val QueueDragFillColors = listOf(
    Color.White.copy(alpha = 0.055f),
    Color.White.copy(alpha = 0.028f),
    Color.White.copy(alpha = 0.035f),
)

/** Filter only an empty background sibling; keep row columns, hitboxes and glyphs un-clipped. */
@Composable
internal fun QueueDragMaterialSurface(
    enabled: Boolean,
    style: QueueDragStyle,
    content: @Composable () -> Unit,
) {
    if (!enabled) {
        content()
        return
    }
    val lift = LocalRowLiftProgress.current
    Box(Modifier.fillMaxWidth()) {
        // Match the Mini queue carrier without changing row text/icon color inheritance.
        CompositionLocalProvider(LocalPlaybackGlassOptics provides
            (style == QueueDragStyle.PLAYBACK_BAR || LocalPlaybackGlassOptics.current)) {
            val background =
                Modifier.matchParentSize()
                    .layout { measurable, constraints ->
                        val outset = style.horizontalOutset.roundToPx()
                        val background = measurable.measure(constraints.offset(horizontal = outset * 2))
                        // The parent and foreground retain the original width; only the drawing grows.
                        layout(background.width - outset * 2, background.height) {
                            background.place(-outset, 0)
                        }
                    }
                    .graphicsLayer { alpha = lift().coerceIn(0f, 1f) }
            val shape = RoundedCornerShape(LiftedRowCornerRadius)
            if (style == QueueDragStyle.PLAYBACK_BAR) {
                PlaybackGlassBackground(shape, background, unifiedSurface = true)
            } else {
                Box(background.clearLiquidGlass(shape))
            }
        }
        content()
    }
}

@Composable
internal fun Modifier.queueDragSurface(style: QueueDragStyle): Modifier {
    val lift = LocalRowLiftProgress.current
    return drawWithCache {
        val fill = Brush.verticalGradient(QueueDragFillColors)
        val rim = Brush.linearGradient(
            listOf(
                Color.White.copy(alpha = 0.16f),
                Color.White.copy(alpha = 0.04f),
                Color.White.copy(alpha = 0.09f),
            ),
        )
        // The artwork and trailing action remain in their original columns. Draw the glass
        // around them, not through their edges, and never clip their own rounded artwork.
        val outline = Outline.Rounded(liftedRowBounds(
            width = size.width,
            height = size.height,
            horizontalOutset = style.horizontalOutset.toPx(),
            cornerRadius = LiftedRowCornerRadius.toPx(),
        ))
        val stroke = Stroke(0.65.dp.toPx())
        onDrawWithContent {
            drawOutline(outline, fill, alpha = lift())
            drawContent()
            drawOutline(outline, rim, alpha = lift(), style = stroke)
        }
    }
}
