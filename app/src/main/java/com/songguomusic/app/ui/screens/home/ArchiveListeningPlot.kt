package com.songguomusic.app.ui.screens.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.songguomusic.app.ui.theme.SongText as Text
import java.time.LocalDate
import kotlin.math.floor

/** An unread day is distinct from a covered day with no listening. */
internal data class ArchiveCurveSample(
    val date: LocalDate,
    val covered: Boolean,
    val minutes: Float,
    val songs: Float,
)

/**
 * A week owns seven date cells, with two neighbouring samples on each side for derivatives.
 * Frame values are read only while drawing; metric and scale motion do not recompose the strip.
 */
@Composable
internal fun ArchiveListeningPlot(
    week: LocalDate,
    today: LocalDate,
    readDate: LocalDate?,
    samples: List<ArchiveCurveSample>,
    metric: ArchiveListeningMetric,
    mix: () -> Float,
    maximumMinutes: () -> Float,
    maximumSongs: () -> Float,
    markerEpochDay: () -> Float,
    active: Boolean,
    onSelect: (LocalDate) -> Unit,
    modifier: Modifier = Modifier,
) {
    val primary = MaterialTheme.colorScheme.primary
    val ink = MaterialTheme.colorScheme.onSurface
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    val currentOnSelect by rememberUpdatedState(onSelect)
    val currentMix by rememberUpdatedState(mix)
    val currentMaximumMinutes by rememberUpdatedState(maximumMinutes)
    val currentMaximumSongs by rememberUpdatedState(maximumSongs)
    val currentMarkerEpochDay by rememberUpdatedState(markerEpochDay)
    val weekEpochDay = remember(week) { week.toEpochDay().toFloat() }
    val daySamples = remember(week, today, samples) {
        val byDate = samples.associateBy(ArchiveCurveSample::date)
        List(11) { index ->
            byDate[week.plusDays(index.toLong() - 2L)]?.takeIf {
                it.covered && it.date <= today
            }
        }
    }
    val yValues = remember(week) { FloatArray(11) }
    val slopes = remember(week) { FloatArray(11) }
    val trace = remember(week) { Path() }
    val area = remember(week) { Path() }
    val areaBrush = remember(primary) {
        Brush.verticalGradient(listOf(primary.copy(alpha = .11f), primary.copy(alpha = 0f)))
    }
    val input = if (active) Modifier.pointerInput(week, today) {
        detectTapGestures { position ->
            if (size.width > 0) {
                val index = (position.x / size.width * 7f).toInt().coerceIn(0, 6)
                val value = week.plusDays(index.toLong())
                if (value <= today) currentOnSelect(value)
            }
        }
    } else Modifier

    Column(modifier) {
        Canvas(
            Modifier.fillMaxWidth().height(124.dp).clipToBounds().then(input)
                .testTag("archive_curve_plot")
                .semantics {
                    contentDescription = "${week.year}年${week.monthValue}月${week.dayOfMonth}日起每日${metric.label}曲线"
                },
        ) {
            if (size.width <= 0f) return@Canvas
            val top = 12.dp.toPx()
            val baseline = size.height - 12.dp.toPx()
            val span = (baseline - top).coerceAtLeast(0f)
            val pitch = size.width / 7f
            val blend = currentMix().takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
            val minuteScale = currentMaximumMinutes().archiveCurveScale()
            val songScale = currentMaximumSongs().archiveCurveScale()
            fun xAt(index: Int): Float = (index - 1.5f) * pitch

            daySamples.forEachIndexed { index, sample ->
                yValues[index] = if (sample == null) Float.NaN else {
                    val minutes = (sample.minutes.archiveCurveValue() / minuteScale).coerceIn(0f, 1f)
                    val songs = (sample.songs.archiveCurveValue() / songScale).coerceIn(0f, 1f)
                    baseline - span * (minutes + (songs - minutes) * blend)
                }
            }
            for (index in yValues.indices) slopes[index] = archiveCurveSlope(yValues, index)

            val hairline = .7.dp.toPx()
            drawLine(ink.copy(alpha = .055f), Offset(0f, top + span * .5f),
                Offset(size.width, top + span * .5f), strokeWidth = hairline)
            drawLine(ink.copy(alpha = .075f), Offset(0f, baseline),
                Offset(size.width, baseline), strokeWidth = hairline)

            var first = -1
            var previous = -1
            trace.reset()
            fun finishRun() {
                if (first < 0) return
                if (first != previous) {
                    area.reset()
                    area.addPath(trace)
                    area.lineTo(xAt(previous), baseline)
                    area.lineTo(xAt(first), baseline)
                    area.close()
                    drawPath(area, areaBrush)
                    drawPath(trace, primary.copy(alpha = .92f),
                        style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                } else {
                    val x = xAt(first)
                    if (x >= 0f && x < size.width) {
                        drawCircle(primary.copy(alpha = .92f), 1.6.dp.toPx(), Offset(x, yValues[first]))
                    }
                }
                trace.reset()
                first = -1
                previous = -1
            }

            // Adjacent canvases draw the exact same boundary segment and clip it locally.
            // Its two tangents use the same global dates, so the week seam is C1 continuous.
            for (index in 1..9) {
                val y = yValues[index]
                if (!y.isFinite()) {
                    finishRun()
                } else {
                    if (previous < 0) {
                        trace.moveTo(xAt(index), y)
                        first = index
                    } else {
                        trace.cubicTo(
                            xAt(previous) + pitch / 3f, yValues[previous] + slopes[previous] / 3f,
                            xAt(index) - pitch / 3f, y - slopes[index] / 3f,
                            xAt(index), y,
                        )
                    }
                    previous = index
                }
            }
            finishRun()

            val markerDay = currentMarkerEpochDay() - weekEpochDay
            val markerX = (markerDay + .5f) * pitch
            // Let the two clips share the small ring while its centre crosses a week edge.
            val markerExtent = 4.8.dp.toPx()
            if (markerDay.isFinite() && markerX + markerExtent >= 0f && markerX - markerExtent < size.width) {
                val fromDay = floor(markerDay)
                val from = fromDay.toInt() + 2
                val fraction = markerDay - fromDay
                val markerY = when {
                    from !in yValues.indices -> Float.NaN
                    fraction == 0f -> yValues[from]
                    from + 1 !in yValues.indices -> Float.NaN
                    !yValues[from].isFinite() || !yValues[from + 1].isFinite() -> Float.NaN
                    else -> archiveCurveHermite(yValues[from], yValues[from + 1],
                        slopes[from], slopes[from + 1], fraction)
                }
                if (markerY.isFinite()) {
                    val marker = Offset(markerX, markerY)
                    drawLine(primary.copy(alpha = .18f), Offset(markerX, top),
                        Offset(markerX, baseline), strokeWidth = .8.dp.toPx())
                    drawCircle(primary.copy(alpha = .4f), 4.3.dp.toPx(), marker,
                        style = Stroke(width = 1.dp.toPx()))
                    drawCircle(primary, 2.5.dp.toPx(), marker)
                }
            }
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp)) {
            repeat(7) { index ->
                val value = week.plusDays(index.toLong())
                val sample = daySamples[index + 2]
                val future = value > today
                val isSelected = value == readDate
                val weekday = archiveCurveWeekday(value)
                val description = buildString {
                    append("${value.year}年${value.monthValue}月${value.dayOfMonth}日，星期$weekday，")
                    when {
                        future -> append("尚未到来")
                        sample == null -> append("聆听记录尚未读取")
                        else -> {
                            append(ArchiveListeningMetric.MINUTES.format(sample.minutes))
                            append("分钟，")
                            append(ArchiveListeningMetric.SONGS.format(sample.songs))
                            append("首")
                        }
                    }
                }
                Column(
                    Modifier.weight(1f).heightIn(min = 44.dp)
                        .clickable(enabled = active && !future, role = Role.Button,
                            onClickLabel = if (sample == null) "读取当日聆听记录" else "查看当日读数") {
                            currentOnSelect(value)
                        }
                        .semantics(mergeDescendants = true) {
                            contentDescription = description
                            selected = isSelected
                            if (!active || future) disabled()
                        }
                        .testTag("archive_curve_day_$value")
                        .padding(vertical = 4.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(weekday, Modifier.clearAndSetSemantics {},
                        color = when {
                            future -> secondary.copy(alpha = .3f)
                            isSelected -> primary.copy(alpha = .78f)
                            else -> secondary.copy(alpha = .8f)
                        },
                        style = MaterialTheme.typography.labelSmall, fontSize = 10.sp,
                        lineHeight = 13.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip)
                    Text(if (index == 0 || value.dayOfMonth == 1) "${value.monthValue}/${value.dayOfMonth}" else
                        value.dayOfMonth.toString(), Modifier.clearAndSetSemantics {},
                        color = when {
                            future -> secondary.copy(alpha = .34f)
                            isSelected -> primary
                            else -> ink.copy(alpha = .82f)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        fontSize = if (index == 0 || value.dayOfMonth == 1) 10.sp else 12.sp,
                        lineHeight = 17.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

private fun Float.archiveCurveValue(): Float = takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 0f

private fun Float.archiveCurveScale(): Float = takeIf { it.isFinite() }?.coerceAtLeast(.000001f) ?: 1f

/** Harmonic-mean slopes flatten extrema and keep every cubic inside its two endpoint values. */
private fun archiveCurveSlope(values: FloatArray, index: Int): Float {
    val value = values[index]
    if (!value.isFinite()) return 0f
    val before = values.getOrNull(index - 1)?.takeIf { it.isFinite() }
    val after = values.getOrNull(index + 1)?.takeIf { it.isFinite() }
    if (before == null) return after?.minus(value) ?: 0f
    if (after == null) return value - before
    val incoming = value - before
    val outgoing = after - value
    if (incoming == 0f || outgoing == 0f || (incoming > 0f) != (outgoing > 0f)) return 0f
    return 2f * incoming * outgoing / (incoming + outgoing)
}

private fun archiveCurveHermite(from: Float, through: Float, fromSlope: Float, throughSlope: Float,
    fraction: Float): Float {
    val square = fraction * fraction
    val cube = square * fraction
    return (2f * cube - 3f * square + 1f) * from + (cube - 2f * square + fraction) * fromSlope +
        (-2f * cube + 3f * square) * through + (cube - square) * throughSlope
}

private fun archiveCurveWeekday(date: LocalDate): String = when (date.dayOfWeek.value) {
    1 -> "一"
    2 -> "二"
    3 -> "三"
    4 -> "四"
    5 -> "五"
    6 -> "六"
    else -> "日"
}
