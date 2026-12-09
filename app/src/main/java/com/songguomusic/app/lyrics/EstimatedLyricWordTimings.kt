package com.songguomusic.app.lyrics

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricWord
import com.songguomusic.app.data.remote.isPlaceholderLyricLine
import java.lang.Character.UnicodeScript

private val graphemes = Regex("\\X")
private val eastAsianScripts = setOf(UnicodeScript.HAN, UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA, UnicodeScript.HANGUL)

/** Estimate display cues only where the already-timed lyrics have no source word cues. */
internal fun LyricDocument.withEstimatedWordTimings(trackDurationMs: Long): LyricDocument {
    var nextCueMs: Long? = null
    var changed = false
    val timed = lines.indices.reversed().map { index ->
        val line = lines[index]
        val startMs = line.timeMs
        lines.getOrNull(index + 1)?.timeMs?.takeIf { it > startMs }?.let { nextCueMs = it }
        if (line.words.isNotEmpty() || startMs < 0L || line.text.isBlank() ||
            LrcParser.isLyricCreditLine(line.text) || isPlaceholderLyricLine(line.text)) return@map line
        val tokens = lyricTimingTokens(line.text)
        if (tokens.isEmpty()) return@map line
        val weight = tokens.sumOf(TimingToken::weight)
        // When only starts are known, leave musical gaps alone and cap unusually long outro cues.
        val estimatedDuration = (weight * 320L).coerceIn(1_400L, 6_000L)
        val durationMs = minOf(
            line.durationMs?.takeIf { it > 0L } ?: estimatedDuration,
            nextCueMs?.minus(startMs) ?: Long.MAX_VALUE,
            if (trackDurationMs > 0L) trackDurationMs - startMs else Long.MAX_VALUE,
            Long.MAX_VALUE - startMs,
        )
        if (durationMs <= 0L) return@map line

        var usedWeight = 0
        var offsetMs = 0L
        val words = tokens.map { token ->
            usedWeight += token.weight
            val endMs = durationMs / weight * usedWeight + durationMs % weight * usedWeight / weight
            LyricWord(line.text.substring(token.start, token.end), startMs + offsetMs, endMs - offsetMs,
                token.start, token.end).also { offsetMs = endMs }
        }
        changed = true
        line.copy(words = words, wordTimingsEstimated = true)
    }
    return if (changed) copy(lines = timed.asReversed()) else this
}

private data class TimingToken(val start: Int, val end: Int, val weight: Int)

private fun lyricTimingTokens(text: String): List<TimingToken> = buildList {
    var word: TimingToken? = null
    fun addWord() {
        word?.let(::add)
        word = null
    }
    for (match in graphemes.findAll(text)) {
        val start = match.range.first
        val end = match.range.last + 1
        val code = text.codePointAt(start)
        val previousWord = word
        when {
            Character.isWhitespace(code) || Character.isSpaceChar(code) -> addWord()
            UnicodeScript.of(code) in eastAsianScripts -> {
                addWord()
                add(TimingToken(start, end, 1))
            }
            Character.isLetterOrDigit(code) -> {
                word = TimingToken(previousWord?.start ?: start, end, (previousWord?.weight ?: 0) + 1)
            }
            previousWord != null && (code == '\''.code || code == '’'.code) -> word = previousWord.copy(end = end)
            code.isLyricPunctuation() -> {
                addWord()
                lastOrNull()?.takeIf { it.end == start }?.let { set(lastIndex, it.copy(end = end)) }
            }
            else -> {
                addWord()
                add(TimingToken(start, end, 1))
            }
        }
    }
    addWord()
}

private fun Int.isLyricPunctuation(): Boolean = when (Character.getType(this)) {
    Character.CONNECTOR_PUNCTUATION.toInt(), Character.DASH_PUNCTUATION.toInt(),
    Character.START_PUNCTUATION.toInt(), Character.END_PUNCTUATION.toInt(),
    Character.INITIAL_QUOTE_PUNCTUATION.toInt(), Character.FINAL_QUOTE_PUNCTUATION.toInt(),
    Character.OTHER_PUNCTUATION.toInt() -> true
    else -> false
}
