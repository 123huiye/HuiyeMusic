package com.songguomusic.app.lyrics

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import kotlin.math.abs

/**
 * LRC 歌词解析器。
 *
 * 支持：
 *  - [mm:ss.xx] / [mm:ss] / [mm:ss.xxx] 时间戳
 *  - 一行多个时间戳 [00:12.34][01:02.00]歌词
 *  - 元数据 [ti:] [ar:] [al:] [by:] [offset:]
 *  - 翻译行（与原词时间戳相同或紧随其后的第二行）
 */
object LrcParser {

    private const val TRANSLATION_MATCH_TOLERANCE_MS = 300L
    private val timeTagRegex = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    private val metaRegex = Regex("""^\s*\[(ti|ar|al|by|re|ve|offset)\s*:\s*(.*)]\s*$""", RegexOption.IGNORE_CASE)

    fun parse(
        lrc: String,
        translationLrc: String? = null,
        preserveEmptyCues: Boolean = false,
        applyDeclaredOffset: Boolean = true,
    ): LyricDocument? {
        val metadata = mutableMapOf<String, String>()
        var offsetMs = 0L
        val mainLines = mutableListOf<LyricLine>()

        for (raw in lrc.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue

            val meta = metaRegex.find(line)
            if (meta != null) {
                val key = meta.groupValues[1].lowercase()
                val value = meta.groupValues[2].trim()
                if (key == "offset") {
                    if (applyDeclaredOffset) offsetMs = value.toLongOrNull() ?: 0L
                } else {
                    metadata[key] = value
                }
                continue
            }

            val times = timeTagRegex.findAll(line).toList()
            if (times.isEmpty()) continue

            val text = line.substring(times.last().range.last + 1).trim()
            if (text.isEmpty() && !preserveEmptyCues) continue

            for (m in times) {
                val ms = timestampMs(m) ?: continue
                mainLines += LyricLine(timeMs = ms, text = text)
            }
        }

        val translatedLines = mutableListOf<Pair<Long, String>>()
        if (!translationLrc.isNullOrBlank()) {
            for (raw in translationLrc.lineSequence()) {
                val line = raw.trim()
                if (line.isEmpty()) continue
                val times = timeTagRegex.findAll(line).toList()
                if (times.isEmpty()) continue
                val text = line.substring(times.last().range.last + 1).trim()
                if (text.isEmpty() || isLyricCreditLine(text)) continue
                times.forEach { match ->
                    timestampMs(match)?.let { translatedLines += it to text }
                }
            }
        }

        if (mainLines.none { it.text.isNotBlank() }) return null

        val sorted = mainLines.sortedBy { it.timeMs }
        val availableTranslations = translatedLines.sortedBy(Pair<Long, String>::first).toMutableList()
        val merged = sorted.map { line ->
            // An explicit blank cue never consumes a nearby sentence's translation.
            if (line.text.isBlank() || isLyricCreditLine(line.text)) return@map line
            val matchIndex = availableTranslations.indices.minByOrNull { index ->
                abs(availableTranslations[index].first - line.timeMs)
            }
            val translation = matchIndex
                ?.takeIf { abs(availableTranslations[it].first - line.timeMs) <= TRANSLATION_MATCH_TOLERANCE_MS }
                ?.let { availableTranslations.removeAt(it).second }
                ?.takeIf { it != line.text }
            if (translation != null) line.copy(translation = translation) else line
        }

        val adjusted = merged.map { line -> line.copy(timeMs = (line.timeMs + offsetMs).coerceAtLeast(0)) }
        val displayLines = if (preserveEmptyCues) {
            // Normalize after the LRC offset: clamping can collapse distinct cues onto
            // the same time. A blank must not cover real text at that effective time.
            val textTimes = adjusted.asSequence().filter { it.text.isNotBlank() }.map { it.timeMs }.toHashSet()
            val blankTimes = HashSet<Long>()
            adjusted.filter { line ->
                line.text.isNotBlank() || line.timeMs !in textTimes && blankTimes.add(line.timeMs)
            }
        } else adjusted
        return LyricDocument(
            lines = displayLines,
            metadata = metadata,
        )
    }

    /** Credits are display rows, not translatable lyric sentences. */
    internal fun isLyricCreditLine(text: String): Boolean = creditLineRegex.containsMatchIn(text)

    private fun timestampMs(match: MatchResult): Long? {
        val min = match.groupValues[1].toLongOrNull() ?: return null
        val sec = match.groupValues[2].toLongOrNull() ?: return null
        val fraction = match.groupValues[3]
        val fractionMs = when {
            fraction.isEmpty() -> 0L
            fraction.length == 1 -> fraction.toLongOrNull()?.times(100L)
            fraction.length == 2 -> fraction.toLongOrNull()?.times(10L)
            else -> fraction.take(3).toLongOrNull()
        } ?: return null
        return min * 60_000L + sec * 1_000L + fractionMs
    }

    private val creditLineRegex = Regex(
        """^\s*(?:作词|作曲|词曲|编曲|制作人|监制|混音(?:工程师)?|录音(?:工程|工程师|助理)?|母带(?:后期处理|工程师)?|配唱(?:制作人)?|人声(?:编辑)?|和声(?:编写|设计)?|吉他|贝斯|鼓|弦乐(?:编写|监制)?|OP|SP|lyrics?|composer|arranger|producer)\s*[:：]""",
        RegexOption.IGNORE_CASE,
    )
}
