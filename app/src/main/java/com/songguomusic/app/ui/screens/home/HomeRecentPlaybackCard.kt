package com.songguomusic.app.ui.screens.home

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.carousel.CarouselDefaults
import androidx.compose.material3.carousel.HorizontalMultiBrowseCarousel
import androidx.compose.material3.carousel.rememberCarouselState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.songguomusic.app.data.prefs.RecentSession
import com.songguomusic.app.ui.components.ArtworkImage
import com.songguomusic.app.ui.components.ClearGlassInk
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.components.clearLiquidGlass
import com.songguomusic.app.ui.components.songMetadataMarquee
import com.songguomusic.app.ui.glass.GlassRenderRole
import com.songguomusic.app.ui.motion.LocalDecorativeMotionAllowed
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.rememberPlayerLaunchWithoutSongOrigin
import com.songguomusic.app.ui.motion.rootPagerAwareClickable
import com.songguomusic.app.ui.screens.mine.PlaylistPlaceholderArtwork
import com.songguomusic.app.ui.theme.SongText as Text

private val CoverShape = RoundedCornerShape(14.dp)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeRecentPlaybackCard(
    entries: List<HomeRecentPlayback>,
    modifier: Modifier = Modifier,
    marqueeAllowed: Boolean,
    onArtworkSettled: (Uri?) -> Unit,
    onPlay: (RecentSession) -> Unit,
) {
    if (entries.isEmpty()) return
    val glassShape = RoundedCornerShape(24.dp)
    Column(
        modifier.fillMaxWidth().padding(horizontal = PageCardMetrics.HorizontalPadding)
            .testTag("home_recent_card")
            .clearLiquidGlass(glassShape, role = GlassRenderRole.CONTENT)
            .clip(glassShape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            "最近播放",
            modifier = Modifier.padding(start = 4.dp, top = 2.dp)
                .testTag("home_recent_title").semantics { heading() },
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = ClearGlassInk,
        )
        BoxWithConstraints(Modifier.fillMaxWidth().clipToBounds().testTag("home_recent_shelf")) {
            val preferredCoverWidth = maxWidth * .55f
            if (entries.size == 1) {
                RecentCover(entries.first(), 0, Modifier.width(preferredCoverWidth)
                    .aspectRatio(1f).clip(CoverShape), { true }, { 1f }, marqueeAllowed, onArtworkSettled, onPlay)
            } else {
                val carousel = rememberCarouselState { entries.size }
                // Keep horizontal drag/fling at the shelf edges inside Home. The vertical
                // scroll still goes through to the page, even when starting on a cover.
                val containHorizontal = remember {
                    object : NestedScrollConnection {
                        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) =
                            Offset(available.x, 0f)

                        override suspend fun onPostFling(consumed: Velocity, available: Velocity) =
                            Velocity(available.x, 0f)
                    }
                }
                HorizontalMultiBrowseCarousel(
                    state = carousel,
                    preferredItemWidth = preferredCoverWidth,
                    itemSpacing = 4.dp,
                    flingBehavior = CarouselDefaults.singleAdvanceFlingBehavior(carousel),
                    modifier = Modifier.fillMaxWidth().nestedScroll(containHorizontal),
                ) { index ->
                    val recent = entries[index]
                    key(recent.session.displayKey) {
                        val drawInfo = carouselItemDrawInfo
                        val expanded by remember(carousel, drawInfo) {
                            derivedStateOf {
                                !carousel.isScrollInProgress && drawInfo.size >= drawInfo.maxSize - 1f
                            }
                        }
                        // The unmasked tile remains square; the native carousel only changes its crop.
                        RecentCover(
                            recent, index, Modifier.aspectRatio(1f).maskClip(CoverShape),
                            { expanded }, { drawInfo.size / drawInfo.maxSize.coerceAtLeast(1f) },
                            marqueeAllowed, onArtworkSettled, onPlay,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RecentCover(
    recent: HomeRecentPlayback,
    index: Int,
    modifier: Modifier,
    expanded: () -> Boolean,
    visibleFraction: () -> Float,
    marqueeAllowed: Boolean,
    onArtworkSettled: (Uri?) -> Unit,
    onPlay: (RecentSession) -> Unit,
) {
    val session = recent.session
    val title = session.source.ifBlank { "播放队列" }
    val details = "${session.songIds.size} 首 · ${recentRelativeTime(session.playedAt)}"
    val launch = rememberPlayerLaunchWithoutSongOrigin { onPlay(session) }
    val captionShade = remember {
        Brush.verticalGradient(0f to Color.Transparent, .48f to Color.Black.copy(alpha = .50f),
            1f to Color.Black.copy(alpha = .78f))
    }
    Box(
        modifier.testTag("home_recent_cover_$index")
            .semantics {
                contentDescription = "$title，$details"
                stateDescription = if (expanded()) "已展开" else "预览"
            }
            .rootPagerAwareClickable(role = Role.Button, onClick = launch),
    ) {
        val playlistKey = session.playlistKey
        if (recent.artworkUri == null && playlistKey != null) {
            PlaylistPlaceholderArtwork(playlistKey, Modifier.fillMaxSize(), cornerRadius = 0.dp)
        } else {
            ArtworkImage(
                uri = recent.artworkUri,
                modifier = Modifier.fillMaxSize(),
                cornerRadius = 0.dp,
                fallbackSeed = recent.fallbackSeed,
                onLoadSettled = { onArtworkSettled(recent.artworkUri) },
            )
        }
        Column(
            Modifier.align(Alignment.BottomStart).fillMaxWidth().clearAndSetSemantics { }
                .graphicsLayer { alpha = ((visibleFraction() - .78f) / .22f).coerceIn(0f, 1f) }
                .background(captionShade).padding(start = 11.dp, end = 11.dp, top = 22.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                title,
                modifier = Modifier.recentTitleMarquee(enabled = marqueeAllowed && expanded()),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = Color.White,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(details, maxLines = 1, overflow = TextOverflow.Ellipsis, color = Color.White.copy(alpha = .84f),
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun Modifier.recentTitleMarquee(enabled: Boolean): Modifier {
    if (!enabled || !LocalSongMotion.current.spatialMotionEnabled || !LocalDecorativeMotionAllowed.current) return this
    var visible by remember { mutableStateOf(false) }
    val updateVisibility: (LayoutCoordinates) -> Unit = remember {
        { coordinates ->
            // Observe the title viewport after ancestor placement and scroll clipping.
            val inViewport = coordinates.isAttached && !coordinates.boundsInWindow().isEmpty
            if (visible != inViewport) visible = inViewport
        }
    }
    return onGloballyPositioned(updateVisibility).songMetadataMarquee(enabled = visible)
}

private fun recentRelativeTime(playedAt: Long): String {
    if (playedAt <= 0L) return "上次播放"
    val minutes = (System.currentTimeMillis() - playedAt) / 60_000L
    return when {
        minutes < 1 -> "刚刚"
        minutes < 60 -> "${minutes}分钟前"
        minutes < 24 * 60 -> "${minutes / 60}小时前"
        else -> "${minutes / (24 * 60)}天前"
    }
}
