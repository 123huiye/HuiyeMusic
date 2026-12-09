package com.songguomusic.app.ui.screens.home

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.songguomusic.app.data.musicarchive.MusicArchiveCalendarDay
import com.songguomusic.app.ui.components.LocalCoverBackdrop
import com.songguomusic.app.ui.components.LocalGlassBackgroundBackdrop
import com.songguomusic.app.ui.components.LocalGlassDarkInk
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.chrome.ProvideSongChromePlaybackMaterial
import com.songguomusic.app.ui.components.chrome.SongChromeNavigationLens
import com.songguomusic.app.ui.glass.GlassTabItem
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.theme.SongText as Text
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

private enum class HomeCurveTimeUnit(val label: String, val millis: Double) {
    MINUTES("分钟", 60_000.0),
    HOURS("小时", 3_600_000.0),
}

private val HomeCurveWeekdays = listOf("一", "二", "三", "四", "五", "六", "日")

@Composable
internal fun HomeListeningCurve(
    days: List<MusicArchiveCalendarDay>,
    selectedDate: LocalDate,
    onDateSelected: (LocalDate) -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = true,
    today: LocalDate = LocalDate.now(),
    coveredMonths: Set<YearMonth> = emptySet(),
    onBrowseMonth: (YearMonth) -> Unit = {},
) {
    val motion = LocalSongMotion.current
    val firstDate = earliestBrowsableJournalMonth(today).atDay(1)
    val firstWeek = startOfWeek(firstDate)
    val weekCount = ChronoUnit.WEEKS.between(firstWeek, startOfWeek(today)).toInt() + 1
    val selection = selectedDate.coerceIn(firstDate, today)
    val firstDayOffset = ChronoUnit.DAYS.between(firstWeek, firstDate).toInt()
    val lastDayOffset = ChronoUnit.DAYS.between(firstWeek, today).toInt()
    val selectedOffset = ChronoUnit.DAYS.between(firstWeek, selection).toInt()
    val values = remember(days, firstDate, today) {
        days.filter { it.date in firstDate..today }
            .associate { it.date to it.listenedMs.coerceAtLeast(0L) }
    }
    val cursorSamples = remember(firstWeek, firstDate, today, values, coveredMonths) {
        HomeCurveCursorSamples { offset ->
            homeCurveSample(firstWeek.plusDays(offset.toLong()), firstDate, today, values, coveredMonths)
        }
    }
    var unit by rememberSaveable { mutableStateOf(HomeCurveTimeUnit.MINUTES) }
    val format = remember { DecimalFormat("0.##", DecimalFormatSymbols.getInstance(Locale.ROOT)) }
    val currentSelect by rememberUpdatedState(onDateSelected)
    val currentBrowse by rememberUpdatedState(onBrowseMonth)
    val currentSelection by rememberUpdatedState(selectedOffset)
    val horizontalScrollOnly = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) = Offset(available.x, 0f)
            override suspend fun onPostFling(consumed: Velocity, available: Velocity) = Velocity(available.x, 0f)
        }
    }

    BoxWithConstraints(modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 7.dp, bottom = 10.dp)
        .testTag("home_listening_curve")) {
        val density = LocalDensity.current
        val width = with(density) { maxWidth.roundToPx() }.coerceAtLeast(1)
        val pitch = width / 7f
        val centerX = width * .5f
        val padding = with(density) { homeCurveSidePadding(pitch).toDp() }
        fun weekScrollOffset(offset: Int): Int =
            ((offset - maxOf(firstDayOffset, offset / 7 * 7)) * pitch).roundToInt()

        val list = rememberLazyListState(selectedOffset / 7, weekScrollOffset(selectedOffset))
        val draggingState = list.interactionSource.collectIsDraggedAsState()
        val viewportState = remember(list, pitch, firstDayOffset) {
            derivedStateOf {
                val layout = list.layoutInfo
                layout.visibleItemsInfo.firstOrNull()?.let { item ->
                    HomeCurveViewport(item.index, item.offset - layout.viewportStartOffset, firstDayOffset, pitch)
                }
            }
        }
        val dates = firstDayOffset..lastDayOffset
        val centeredOffsetState = remember(viewportState, centerX, dates) {
            derivedStateOf { viewportState.value?.dayAt(centerX)?.roundToInt()?.coerceIn(dates) }
        }
        val visibleDaysState = remember(viewportState, width, dates) {
            derivedStateOf {
                viewportState.value?.let {
                    val first = floor(it.dayAt(0f) + .5f).toInt().coerceIn(dates)
                    val last = ceil(it.dayAt(width.toFloat()) - .5f).toInt().coerceIn(dates)
                    first..last
                }
            }
        }
        val visibleMaximumState = remember(firstWeek, visibleDaysState, values) {
            derivedStateOf {
                (visibleDaysState.value ?: IntRange.EMPTY)
                    .maxOfOrNull { values[firstWeek.plusDays(it.toLong())] ?: 0L } ?: 0L
            }
        }
        val currentMotion by rememberUpdatedState(motion)
        val initialScale = remember(firstWeek, selectedOffset, dates, values) {
            val from = (selectedOffset - 3).coerceIn(dates)
            val to = (selectedOffset + 3).coerceIn(dates)
            (from..to).maxOfOrNull { values[firstWeek.plusDays(it.toLong())] ?: 0L }
                ?.coerceAtLeast(1L)?.toFloat() ?: 1f
        }
        val scale = remember { Animatable(initialScale) }
        LaunchedEffect(scale, visibleMaximumState) {
            snapshotFlow { visibleMaximumState.value.coerceAtLeast(1L).toFloat() }
                .distinctUntilChanged()
                .collectLatest { target ->
                    scale.animateTo(target, currentMotion.spatialSpring())
                }
        }
        var pickedOffset by remember(firstWeek) { mutableStateOf(selectedOffset) }
        var followsCenter by remember(firstWeek) { mutableStateOf(true) }
        var finishingDrag by remember(firstWeek) { mutableStateOf(false) }
        var positionedSelection by remember(firstWeek, width) { mutableStateOf<Int?>(null) }
        var pendingSelection by remember(firstWeek) { mutableStateOf<Int?>(null) }
        val readDateState = remember(firstWeek, dates, centeredOffsetState) {
            derivedStateOf {
                val readOffset = if (followsCenter) centeredOffsetState.value ?: pickedOffset else pickedOffset
                firstWeek.plusDays(readOffset.coerceIn(dates).toLong())
            }
        }
        val marker = remember { Animatable(.5f) }
        LaunchedEffect(marker, viewportState, width, firstWeek) {
            snapshotFlow {
                if (followsCenter) .5f else (viewportState.value?.xFor(pickedOffset)?.div(width) ?: .5f).coerceIn(0f, 1f)
            }.distinctUntilChanged().collectLatest { target ->
                marker.animateTo(target, currentMotion.spatialSpring(visibilityThreshold = .001f))
            }
        }

        fun publish(offset: Int) {
            if (offset == (pendingSelection ?: currentSelection)) return
            pendingSelection = offset
            currentSelect(firstWeek.plusDays(offset.toLong()))
        }

        LaunchedEffect(list, firstWeek, width, active) {
            if (!active) return@LaunchedEffect
            snapshotFlow { visibleDaysState.value?.last?.let { YearMonth.from(firstWeek.plusDays(it.toLong())) } }
                .filterNotNull().distinctUntilChanged().collect { currentBrowse(it) }
        }
        LaunchedEffect(list, firstWeek, width, active) {
            if (!active) {
                finishingDrag = false
                return@LaunchedEffect
            }
            snapshotFlow { draggingState.value to list.isScrollInProgress }.collectLatest { (dragged, scrolling) ->
                if (dragged) {
                    finishingDrag = true
                    followsCenter = true
                } else if (finishingDrag && !scrolling) {
                    // The gesture and decay can hand off on adjacent frames.
                    withFrameNanos { }
                    if (!draggingState.value && !list.isScrollInProgress && finishingDrag) {
                        finishingDrag = false
                        centeredOffsetState.value?.let(::publish)
                    }
                }
            }
        }
        LaunchedEffect(active, list, firstWeek, selectedOffset, width) {
            if (!active) return@LaunchedEffect
            if (pendingSelection == selectedOffset) {
                pendingSelection = null
                positionedSelection = selectedOffset
                return@LaunchedEffect
            }
            if (positionedSelection == selectedOffset) return@LaunchedEffect
            pendingSelection = null
            finishingDrag = false
            pickedOffset = selectedOffset
            val currentViewport = snapshotFlow { viewportState.value }.filterNotNull().first()
            val delta = currentViewport.xFor(selectedOffset) - centerX
            val initial = positionedSelection == null
            if (initial || abs(delta) + pitch * .5f > centerX) {
                followsCenter = true
                if (!initial && abs(delta) < width * 2 && motion.spatialMotionEnabled) {
                    list.animateScrollBy(delta, motion.spatialSpring())
                } else list.scrollToItem(selectedOffset / 7, weekScrollOffset(selectedOffset))
            } else {
                followsCenter = false
            }
            positionedSelection = selectedOffset
        }

        Column(Modifier.fillMaxWidth()) {
            HomeCurveHeader(
                readDateState = readDateState,
                today = today,
                values = values,
                coveredMonths = coveredMonths,
                unit = unit,
                active = active,
                format = format,
                onSelectUnit = { unit = it },
            )
            Box(Modifier.fillMaxWidth().height(116.dp)) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    LazyRow(state = list, userScrollEnabled = active, contentPadding = PaddingValues(horizontal = padding),
                        modifier = Modifier.fillMaxWidth().nestedScroll(horizontalScrollOnly).testTag("home_curve_days")) {
                        items(weekCount, key = { firstWeek.plusWeeks(it.toLong()).toEpochDay() }, contentType = { "home_curve_week" }) { index ->
                            val week = firstWeek.plusWeeks(index.toLong())
                            val samples = remember(week, firstDate, today, values, coveredMonths) {
                                // Include neighbours so adjoining weeks share the same boundary slopes.
                                List(11) { sample ->
                                    homeCurveSample(week.plusDays((sample - 2).toLong()), firstDate, today, values, coveredMonths)
                                }
                            }
                            val trim = homeCurveLeadingTrim(index, firstDayOffset, pitch)
                            val through = homeCurveWeekEnd(index, lastDayOffset, pitch)
                            HomeCurveWeek(week, readDateState, firstDate, today, samples, unit, format, active,
                                maximumMs = { scale.value }, onSelect = { day ->
                                    pickedOffset = ChronoUnit.DAYS.between(firstWeek, day).toInt()
                                    finishingDrag = false
                                    followsCenter = false
                                    publish(pickedOffset)
                                },
                                modifier = Modifier.clipToBounds().layout { measurable, constraints ->
                                    val child = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
                                    layout((through - trim).coerceAtLeast(1), child.height) { child.place(-trim, 0) }
                                })
                        }
                    }
                }
                HomeCurveCursor(
                    fraction = { marker.value },
                    dayAt = { x -> viewportState.value?.dayAt(x)?.coerceIn(firstDayOffset.toFloat(), lastDayOffset.toFloat()) },
                    samples = cursorSamples,
                    maximumMs = { scale.value },
                    modifier = Modifier.matchParentSize(),
                )
            }
        }
    }
}

@Composable
private fun HomeCurveHeader(
    readDateState: State<LocalDate>,
    today: LocalDate,
    values: Map<LocalDate, Long>,
    coveredMonths: Set<YearMonth>,
    unit: HomeCurveTimeUnit,
    active: Boolean,
    format: DecimalFormat,
    onSelectUnit: (HomeCurveTimeUnit) -> Unit,
) {
    val motion = LocalSongMotion.current
    val readDate = readDateState.value
    val dateLabel = remember(readDate, today) { homeCurveDateLabel(readDate, today) }
    val selectedMs = values[readDate] ?: if (YearMonth.from(readDate) in coveredMonths) 0L else null
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            dateLabel,
            modifier = Modifier.weight(1f).padding(end = 8.dp).testTag("home_curve_cursor_date"),
            style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
        HomeCurveUnitSwitch(unit, active, onSelect = onSelectUnit)
    }
    Box(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(bottom = 3.dp),
        contentAlignment = Alignment.CenterStart) {
        Crossfade(targetState = unit, modifier = Modifier.fillMaxWidth(),
            animationSpec = motion.fade(), label = "homeCurveReading") { visibleUnit ->
            val amount = selectedMs?.let { format.format(it / visibleUnit.millis) } ?: "—"
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(amount, Modifier.weight(1f, fill = false).alignByBaseline().testTag("home_curve_reading"),
                    style = MaterialTheme.typography.headlineMedium.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(visibleUnit.label, Modifier.alignByBaseline().padding(start = 5.dp),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1)
            }
        }
    }
}

@Composable
private fun HomeCurveUnitSwitch(unit: HomeCurveTimeUnit, active: Boolean, onSelect: (HomeCurveTimeUnit) -> Unit) {
    val motion = LocalSongMotion.current
    val units = HomeCurveTimeUnit.entries
    val items = remember { units.map { GlassTabItem(it.label, SoftLiquidGlyph.LIBRARY) } }
    val currentSelect by rememberUpdatedState(onSelect)
    ProvideSongChromePlaybackMaterial(source = LocalGlassBackgroundBackdrop.current ?: LocalCoverBackdrop.current,
        dark = !LocalGlassDarkInk.current, reducedMotion = !motion.animationsEnabled) {
        Box(Modifier.width(104.dp).height(48.dp).testTag("home_curve_unit_switch")
            .pointerInput(active) {
                if (!active) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val inset = 8.dp.toPx()
                    if (down.position.y in inset..(size.height - inset)) return@awaitEachGesture
                    down.consume()
                    val up = waitForUpOrCancellation()
                    if (up != null && size.width > 0) {
                        up.consume()
                        currentSelect(units[(up.position.x / size.width * units.size).toInt().coerceIn(units.indices)])
                    }
                }
            }, contentAlignment = Alignment.Center) {
            SongChromeNavigationLens(selectedIndex = unit.ordinal, items = items, onSelect = { onSelect(units[it]) },
                onReveal = {}, collapse = { 0f }, verticalCollapse = { 0f }, enabled = active,
                modifier = Modifier.fillMaxWidth().height(32.dp), navigationLabel = "聆听时长单位",
                itemTestTag = { "home_curve_unit_${units[it].name.lowercase()}" }, itemContent = { index, color ->
                    Text(units[index].label, color = color, fontSize = 11.sp, fontWeight = FontWeight.Medium,
                        maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                })
        }
    }
}

@Composable
private fun HomeCurveWeek(
    week: LocalDate,
    selectionState: State<LocalDate>,
    firstDate: LocalDate,
    today: LocalDate,
    samples: List<Long?>,
    unit: HomeCurveTimeUnit,
    format: DecimalFormat,
    active: Boolean,
    maximumMs: () -> Float,
    onSelect: (LocalDate) -> Unit,
    modifier: Modifier = Modifier,
) {
    val primary = MaterialTheme.colorScheme.primary
    val ink = MaterialTheme.colorScheme.onSurface
    val currentSelect by rememberUpdatedState(onSelect)
    val yPositions = remember { FloatArray(11) }
    val slopes = remember { FloatArray(11) }
    val trace = remember { Path() }
    val fill = remember { Path() }
    val areaBrush = remember(primary) { Brush.verticalGradient(listOf(primary.copy(alpha = .12f), primary.copy(alpha = 0f))) }
    Box(modifier.height(116.dp).testTag("home_curve_plot")) {
        Canvas(Modifier.matchParentSize().clipToBounds()) {
            val pitch = size.width / 7f
            if (pitch <= 0f) return@Canvas
            val top = 11.dp.toPx()
            val baseline = size.height - 10.dp.toPx()
            val span = baseline - top
            val scale = maximumMs().coerceAtLeast(1f)
            fun xAt(index: Int) = (index - 1.5f) * pitch
            samples.forEachIndexed { index, value ->
                yPositions[index] = homeCurveY(value, baseline, span, scale)
            }
            for (index in yPositions.indices) slopes[index] = homeCurveSlope(yPositions, index)

            val middle = top + span * .5f
            drawLine(ink.copy(alpha = .055f), Offset(0f, middle), Offset(size.width, middle), .7.dp.toPx())
            drawLine(ink.copy(alpha = .08f), Offset(0f, baseline), Offset(size.width, baseline), .7.dp.toPx())

            var runStart = -1
            var previous = -1
            trace.reset()
            fun drawRun() {
                if (runStart < 0) return
                if (runStart == previous) {
                    val x = xAt(previous)
                    if (x in 0f..size.width) drawCircle(primary, 1.3.dp.toPx(), Offset(x, yPositions[previous]))
                } else {
                    fill.reset()
                    fill.addPath(trace)
                    fill.lineTo(xAt(previous), baseline)
                    fill.lineTo(xAt(runStart), baseline)
                    fill.close()
                    drawPath(fill, areaBrush)
                    drawPath(trace, primary.copy(alpha = .92f),
                        style = Stroke(1.55.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
                trace.reset()
                runStart = -1
                previous = -1
            }
            for (index in 1..9) {
                val y = yPositions[index]
                if (!y.isFinite()) drawRun()
                else {
                    if (previous < 0) {
                        trace.moveTo(xAt(index), y)
                        runStart = index
                    } else trace.cubicTo(xAt(previous) + pitch / 3f, yPositions[previous] + slopes[previous] / 3f,
                        xAt(index) - pitch / 3f, y - slopes[index] / 3f, xAt(index), y)
                    previous = index
                }
            }
            drawRun()
        }
        Row(Modifier.matchParentSize()) {
            repeat(7) { index ->
                val date = week.plusDays(index.toLong())
                val cell = Modifier.weight(1f).height(116.dp)
                if (date !in firstDate..today) Box(cell)
                else {
                    val amount = samples[index + 2]?.let { "${format.format(it / unit.millis)}${unit.label}" } ?: "正在读取"
                    Box(cell.clickable(interactionSource = null, indication = null, enabled = active, role = Role.Button) {
                        currentSelect(date)
                    }.semantics {
                        contentDescription = "${homeCurveDateLabel(date, today)}，$amount"
                        selected = date == selectionState.value
                    }.testTag("home_curve_day_$date"))
                }
            }
        }
    }
}

@Composable
private fun HomeCurveCursor(
    fraction: () -> Float,
    dayAt: (Float) -> Float?,
    samples: HomeCurveCursorSamples,
    maximumMs: () -> Float,
    modifier: Modifier,
) {
    val primary = MaterialTheme.colorScheme.primary
    val surface = MaterialTheme.colorScheme.surface
    val values = remember { FloatArray(4) }
    Canvas(modifier) {
        val markerX = (fraction() * size.width).coerceIn(0f, size.width)
        val day = dayAt(markerX) ?: return@Canvas
        val top = 11.dp.toPx()
        val baseline = size.height - 10.dp.toPx()
        val span = baseline - top
        val scale = maximumMs().coerceAtLeast(1f)
        val start = Offset(markerX, top)
        val end = Offset(markerX, size.height)
        drawLine(primary.copy(alpha = .16f), start, end, 4.dp.toPx(), cap = StrokeCap.Round)
        drawLine(primary.copy(alpha = .85f), start, end, 1.25.dp.toPx(), cap = StrokeCap.Round)

        val whole = floor(day).toInt()
        val progress = day - whole
        val neighbours = samples.around(whole)
        for (index in values.indices) values[index] = homeCurveY(neighbours[index], baseline, span, scale)
        val from = values[1]
        val to = values[2]
        val y = when {
            progress < .001f -> from
            progress > .999f -> to
            from.isFinite() && to.isFinite() -> {
                val fromControl = from + homeCurveSlope(values, 1) / 3f
                val toControl = to - homeCurveSlope(values, 2) / 3f
                val rest = 1f - progress
                rest * rest * rest * from + 3f * rest * rest * progress * fromControl +
                    3f * rest * progress * progress * toControl + progress * progress * progress * to
            }
            else -> Float.NaN
        }
        if (y.isFinite()) {
            val point = Offset(markerX, y)
            drawCircle(primary.copy(alpha = .19f), 8.dp.toPx(), point)
            drawCircle(surface, 5.25.dp.toPx(), point)
            drawCircle(primary, 3.5.dp.toPx(), point)
        }
    }
}

internal data class HomeCurveViewport(
    val firstVisibleWeek: Int,
    val firstVisibleX: Int,
    val firstDay: Int,
    val pitch: Float,
) {
    private val weekStart = firstVisibleX - homeCurveLeadingTrim(firstVisibleWeek, firstDay, pitch)
    fun dayAt(x: Float): Float = firstVisibleWeek * 7 - .5f + (x - weekStart) / pitch
    fun xFor(offset: Int): Float = weekStart + (offset - firstVisibleWeek * 7 + .5f) * pitch
}

internal fun homeCurveSidePadding(pitch: Float): Float = 3f * pitch

internal fun homeCurveLeadingTrim(week: Int, firstDay: Int, pitch: Float): Int =
    ((firstDay - week * 7).coerceAtLeast(0) * pitch).roundToInt()

internal fun homeCurveWeekEnd(week: Int, lastDay: Int, pitch: Float): Int =
    (minOf(7, lastDay - week * 7 + 1) * pitch).roundToInt()

/** A moving cursor reuses the same dates until it enters the next interpolation segment. */
internal class HomeCurveCursorSamples(private val sample: (Int) -> Long?) {
    private var currentSegment = Int.MIN_VALUE
    private val neighbours = arrayOfNulls<Long>(4)

    fun around(segment: Int): Array<Long?> {
        if (segment != currentSegment) {
            for (index in neighbours.indices) neighbours[index] = sample(segment + index - 1)
            currentSegment = segment
        }
        return neighbours
    }
}

private fun homeCurveSample(
    date: LocalDate,
    first: LocalDate,
    today: LocalDate,
    values: Map<LocalDate, Long>,
    coveredMonths: Set<YearMonth>,
): Long? = if (date in first..today) values[date] ?: if (YearMonth.from(date) in coveredMonths) 0L else null else null

private fun homeCurveY(value: Long?, baseline: Float, span: Float, scale: Float): Float =
    value?.let { baseline - span * (it.toFloat() / scale).coerceIn(0f, 1f) } ?: Float.NaN

private fun homeCurveSlope(samples: FloatArray, index: Int): Float {
    val y = samples[index]
    if (!y.isFinite()) return 0f
    val left = samples.getOrNull(index - 1)?.takeIf { it.isFinite() }
    val right = samples.getOrNull(index + 1)?.takeIf { it.isFinite() }
    if (left == null) return right?.minus(y) ?: 0f
    if (right == null) return y - left
    val incoming = y - left
    val outgoing = right - y
    if (incoming == 0f || outgoing == 0f || (incoming > 0f) != (outgoing > 0f)) return 0f
    return 2f * incoming * outgoing / (incoming + outgoing)
}

private fun homeCurveDateLabel(date: LocalDate, today: LocalDate): String =
    (if (date.year != today.year) "${date.year}年" else "") +
        "${date.monthValue}月${date.dayOfMonth}日 周${HomeCurveWeekdays[date.dayOfWeek.value - 1]}"
