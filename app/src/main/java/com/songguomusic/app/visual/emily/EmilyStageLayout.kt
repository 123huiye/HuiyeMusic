package com.songguomusic.app.visual.emily

import android.annotation.SuppressLint
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import com.songguomusic.app.data.model.LyricDocument
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 839's neutral layout, measured without drawing/replacing any Emily glyph or shader. */
internal object EmilyStageLayout {
    private const val CAMERA_Z = 6.8f
    private const val LYRIC_DEPTH = .48f
    private const val TEXTURE_WIDTH = 1024f

    data class Geometry(
        val viewportWidth: Float,
        val viewportHeight: Float,
        val coverCenterX: Float,
        val coverCenterY: Float,
        val coverSide: Float,
        /** The original renderer's stageWidthFraction, not the user's pinch multiplier. */
        val nativeStageScale: Float,
        val nativeHalfHeight: Float,
        val nativeCenterY: Float,
        val lyricBottomFraction: Float,
    )

    fun geometry(
        screenWidthPx: Float,
        screenHeightPx: Float,
        stageTopFraction: Float,
        bottomInsetFraction: Float,
        horizontalInsetFraction: Float,
    ): Geometry {
        val width = screenWidthPx.takeIf { it.isFinite() && it > 0f } ?: 1f
        val height = screenHeightPx.takeIf { it.isFinite() && it > 0f } ?: 1f
        val aspect = width / height
        val halfHeight = max(2.8f, 1.52f / aspect)
        val bottomInset = bottomInsetFraction.finiteOr(0f).coerceIn(0f, .45f)
        // The playlist shelf overlays the stage; only the shared player inset
        // limits its viewport. This is exactly the former closed-shelf basis.
        val bottom = 1f - bottomInset - .018f
        val top = stageTopFraction.finiteOr(.06f).coerceIn(.02f, .25f)
        val availableHeight = (bottom - top).coerceAtLeast(.18f)
        val sideInset = horizontalInsetFraction.finiteOr(0f).coerceIn(0f, .20f)
        val squareHeight = min(aspect * (1f - sideInset * 2f), availableHeight * .94f)
        val centerFraction = top + squareHeight * .5f
        return Geometry(width, height, width * .5f, height * centerFraction,
            height * squareHeight, squareHeight / aspect,
            halfHeight, halfHeight * (1f - 2f * centerFraction), bottom)
    }

    private data class MeasureKey(val text: String, val translation: String?)
    private data class VisualLine(
        val start: Int,
        val end: Int,
        val visibleEnd: Int,
        val centerYOffset: Float,
        val width: Float,
        val advanceWidth: Float,
        val ellipsisStart: Int,
        val ellipsisCount: Int,
    )
    private data class Measure(
        val primaryTextSize: Float,
        val primaryTextHeight: Int,
        val primaryLineCount: Int,
        val translationTextHeight: Int,
        val translationLineCount: Int,
        val primaryVisualLines: List<VisualLine>,
        val translationVisualLines: List<VisualLine>,
    ) {
        val primaryHeight get() = primaryTextHeight + 56
        val textureHeight get() = primaryHeight + if (translationTextHeight > 0) translationTextHeight + 16 else 0
    }
    private val measurements = LinkedHashMap<MeasureKey, Measure>(96, .75f, true)
    private var layoutSourceDocument: LyricDocument? = null
    private var layoutVisibleDocument: LyricDocument? = null
    private var lastGeometry: Geometry? = null
    private var lastDocument: LyricDocument? = null
    private var lastIndex = Int.MIN_VALUE
    private var lastTranslation = false
    private var lastTranslationMode = ""
    private var lastDisplayMode = ""
    private var lastJson: String? = null

    /** positionMs already includes SONG's one shared lyric offset. No wall clock is used here. */
    @Synchronized
    fun encode(
        geometry: Geometry,
        document: LyricDocument?,
        positionMs: Long,
        showTranslation: Boolean,
        translationMode: String = "multi",
        displayMode: String = "cinema",
    ): String {
        if (layoutSourceDocument !== document) {
            layoutSourceDocument = document
            layoutVisibleDocument = emilyLayoutDocument(document)
        }
        val visibleDocument = layoutVisibleDocument
        val activeIndex = visibleDocument?.indexAt(positionMs.coerceAtLeast(0L)) ?: -1
        if (lastGeometry == geometry && lastDocument === visibleDocument && lastIndex == activeIndex &&
            lastTranslation == showTranslation && lastTranslationMode == translationMode &&
            lastDisplayMode == displayMode) lastJson?.let { return it }
        val lines = visibleDocument?.lines.orEmpty()
        val rows = LinkedHashMap<Int, Pair<Int, Measure>>()
        if (lines.isNotEmpty()) {
            val first = max(0, activeIndex - 1)
            val last = min(lines.lastIndex, activeIndex + 5)
            for (index in first..last) {
                val line = lines[index]
                rows[index - activeIndex] = index to measure(line.text, line.translation.takeIf { showTranslation })
            }
        }
        val g = geometry.nativeStageScale
        fun translationVisible(offset: Int): Boolean = showTranslation && when (translationMode) {
            "off" -> false
            "current" -> offset == 0
            "dual" -> offset == 0 || offset == 1
            else -> true
        }
        fun planeWidth(offset: Int, measured: Measure): Float = 2.60f * g *
            (1f - min(abs(offset.toFloat()), 2.4f) * .025f) *
            min(1f, TEXTURE_WIDTH * .40f / measured.textureHeight)
        fun halfHeight(offset: Int, below: Boolean): Float {
            val measured = (rows[offset] ?: rows[0])?.second ?: return .22f
            // Every displayed sentence owns its translation, including future rows.
            // Keep the old texture budget so the measured font size stays identical.
            val translation = if (below && translationVisible(offset)) measured.textureHeight - measured.primaryHeight else 0
            return planeWidth(offset, measured) * (measured.primaryHeight * .5f + translation) / TEXTURE_WIDTH
        }
        fun rowY(offset: Int): Float {
            var y = -geometry.nativeCenterY * LYRIC_DEPTH / CAMERA_Z
            val direction = if (offset < 0) -1 else 1
            for (step in 1..abs(offset)) {
                val from = (step - 1) * direction
                val to = step * direction
                val spacing = if (direction > 0) halfHeight(from, true) + halfHeight(to, false)
                    else halfHeight(from, false) + halfHeight(to, true)
                y -= direction * (spacing + .11f * g)
            }
            return y
        }
        val jsonRows = JSONArray()
        var activeFont = 0f
        var activeTranslationFont = 0f
        var activePrimaryHeight = 0f
        rows.forEach { (offset, entry) ->
            val (lineIndex, measured) = entry
            val unit = geometry.viewportHeight * CAMERA_Z /
                (2f * geometry.nativeHalfHeight * (CAMERA_Z - LYRIC_DEPTH + abs(offset) * .20f))
            val widthWorld = planeWidth(offset, measured)
            val texturePixel = widthWorld / TEXTURE_WIDTH * unit
            val centerY = geometry.viewportHeight * .5f - (geometry.nativeCenterY + rowY(offset)) * unit
            val font = measured.primaryTextSize * texturePixel
            val translationFont = if (measured.translationTextHeight > 0) 49f * texturePixel else 0f
            // Tighten only the visible pair gap; retain the source texture dimensions
            // and primary anchor/font, and reserve the complete pair before the next sentence.
            val pairGap = if (displayMode == "cinema") 10f else 16f
            val translationOffset = (measured.primaryTextHeight * .5f + pairGap +
                measured.translationTextHeight * .5f) * texturePixel
            fun visualLines(lines: List<VisualLine>): JSONArray = JSONArray().apply {
                lines.forEach { line ->
                    put(JSONObject().apply {
                        // All offsets refer to the unmodified original string's UTF-16 units.
                        put("start", line.start); put("end", line.end); put("visibleEnd", line.visibleEnd)
                        put("centerYOffsetPx", line.centerYOffset * texturePixel)
                        put("widthPx", line.width * texturePixel)
                        put("advanceWidthPx", line.advanceWidth * texturePixel)
                        put("ellipsisStart", line.ellipsisStart); put("ellipsisCount", line.ellipsisCount)
                    })
                }
            }
            jsonRows.put(JSONObject().apply {
                put("lineIndex", lineIndex); put("offset", offset)
                put("primaryCenterX", geometry.coverCenterX); put("primaryCenterY", centerY)
                put("primaryFontPx", font)
                put("primaryBlockHeightPx", measured.primaryTextHeight * texturePixel)
                put("primaryBoxHeightPx", measured.primaryHeight * texturePixel)
                put("primaryLineCount", measured.primaryLineCount)
                put("primaryVisualLines", visualLines(measured.primaryVisualLines))
                put("translationCenterX", geometry.coverCenterX)
                put("translationCenterY", centerY + translationOffset)
                put("translationFontPx", translationFont)
                put("translationBlockHeightPx", measured.translationTextHeight * texturePixel)
                put("translationLineCount", measured.translationLineCount)
                put("translationVisible", translationVisible(offset) && measured.translationTextHeight > 0)
                put("translationVisualLines", visualLines(measured.translationVisualLines))
                put("planeWidthPx", widthWorld * unit)
                put("maxPrimaryWidthPx", 928f * texturePixel)
                put("nativePrimaryTextSize", measured.primaryTextSize)
                put("nativePrimaryHeight", measured.primaryHeight)
                put("nativeTextureHeight", measured.textureHeight)
            })
            if (offset == 0 || activeFont == 0f) {
                activeFont = font
                activeTranslationFont = translationFont
                activePrimaryHeight = measured.primaryTextHeight * texturePixel
            }
        }
        val result = JSONObject().apply {
            put("version", 1); put("units", "px"); put("neutralLayout", true)
            put("viewportWidth", geometry.viewportWidth); put("viewportHeight", geometry.viewportHeight)
            put("coverCenterX", geometry.coverCenterX); put("coverCenterY", geometry.coverCenterY)
            put("coverSide", geometry.coverSide); put("nativeStageScale", geometry.nativeStageScale)
            put("lyricCenterX", geometry.coverCenterX); put("lyricCenterY", geometry.coverCenterY)
            put("lyricFontPx", activeFont); put("translationFontPx", activeTranslationFont)
            put("primaryHeightPx", activePrimaryHeight); put("activeIndex", activeIndex)
            put("lyricBottom", geometry.viewportHeight * geometry.lyricBottomFraction)
            put("rows", jsonRows)
        }.toString()
        lastGeometry = geometry; lastDocument = visibleDocument; lastIndex = activeIndex
        lastTranslation = showTranslation; lastJson = result
        lastTranslationMode = translationMode; lastDisplayMode = displayMode
        return result
    }

    @SuppressLint("WrongConstant")
    private fun measure(text: String, translation: String?): Measure {
        val secondaryText = translation?.takeIf { it.isNotBlank() && it != text }
        val key = MeasureKey(text, secondaryText)
        measurements[key]?.let { return it }
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 96f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        fun measurePrimary() = StaticLayout.Builder.obtain(text, 0, text.length, paint, 928)
            .setIncludePad(false).setLineSpacing(3f, 1f).build()
        while (paint.textSize > 76f && measurePrimary().lineCount > 2) paint.textSize -= 4f
        val primary = StaticLayout.Builder.obtain(text, 0, text.length, paint, 928)
            .setAlignment(Layout.Alignment.ALIGN_CENTER).setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
            .setIncludePad(false).setMaxLines(2).setEllipsize(TextUtils.TruncateAt.END)
            .setLineSpacing(3f, 1f).build()
        val secondary = secondaryText?.let {
            val secondaryPaint = TextPaint(paint).apply {
                textSize = 49f; typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            }
            StaticLayout.Builder.obtain(it, 0, it.length, secondaryPaint, 912)
                .setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false)
                .setMaxLines(2).setEllipsize(TextUtils.TruncateAt.END).build()
        }
        fun visualLines(layout: StaticLayout): List<VisualLine> = List(layout.lineCount) { line ->
            VisualLine(
                start = layout.getLineStart(line),
                end = layout.getLineEnd(line),
                visibleEnd = layout.getLineVisibleEnd(line),
                centerYOffset = (layout.getLineTop(line) + layout.getLineBottom(line)) * .5f - layout.height * .5f,
                width = layout.getLineMax(line),
                advanceWidth = layout.getLineWidth(line),
                ellipsisStart = layout.getEllipsisStart(line),
                ellipsisCount = layout.getEllipsisCount(line),
            )
        }
        return Measure(paint.textSize, primary.height, primary.lineCount,
            secondary?.height ?: 0, secondary?.lineCount ?: 0,
            visualLines(primary), secondary?.let(::visualLines).orEmpty()).also {
            measurements[key] = it
            while (measurements.size > 96) measurements.remove(measurements.keys.first())
        }
    }
}

/**
 * The retained Emily importer trims and removes empty cues, then stably sorts by
 * time. Native layout indexes and UTF-16 cuts must address that same visible list.
 * Keep the authoritative document (and its blank cues) intact for other screens.
 * Word duration/progress normalization belongs to Emily and is not layout input.
 */
internal fun emilyLayoutDocument(document: LyricDocument?): LyricDocument? {
    document ?: return null
    val visible = document.lines.mapNotNull { line ->
        val text = line.text.trim { char ->
            // ECMAScript String.trim's WhiteSpace and LineTerminator set.
            char in '\u0009'..'\u000D' || char == ' ' || char == '\u00A0' || char == '\u1680' ||
                char in '\u2000'..'\u200A' || char == '\u2028' || char == '\u2029' ||
                char == '\u202F' || char == '\u205F' || char == '\u3000' || char == '\uFEFF'
        }
        if (text.isEmpty()) null else {
            val time = line.timeMs.coerceAtLeast(0L)
            if (text == line.text && time == line.timeMs) line else line.copy(timeMs = time, text = text)
        }
    }.sortedBy { it.timeMs }
    return if (visible == document.lines) document else document.copy(lines = visible)
}

private fun Float.finiteOr(fallback: Float): Float = if (isFinite()) this else fallback
