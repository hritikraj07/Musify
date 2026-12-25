package com.musify.domain.lyrics

import com.musify.domain.model.LyricWordTiming
import com.musify.domain.model.SyncedLyricLine

object LrcParser {
    private val LINE_TIMESTAMP_REGEX = Regex("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?\\]")
    private val WORD_TIMESTAMP_REGEX = Regex("<(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?>")

    fun parse(lrcContent: String): List<SyncedLyricLine> {
        if (lrcContent.isBlank()) return emptyList()
        val rawLines = mutableListOf<SyncedLyricLine>()

        for (rawLine in lrcContent.lines()) {
            val lineMatches = LINE_TIMESTAMP_REGEX.findAll(rawLine).toList()
            if (lineMatches.isEmpty()) continue

            val rawBody = LINE_TIMESTAMP_REGEX.replace(rawLine, "").trim()
            if (rawBody.isEmpty()) continue

            val wordTokens = parseWordTimedBody(rawBody)
            val plainLineText = if (wordTokens.isNotEmpty()) {
                wordTokens.joinToString(" ") { it.text }.trim()
            } else {
                rawBody
            }
            if (plainLineText.isEmpty()) continue

            for (match in lineMatches) {
                val totalMs = parseMatchMs(match.groupValues) ?: continue
                rawLines.add(
                    SyncedLyricLine(
                        timestampMs = totalMs,
                        text = plainLineText,
                        words = wordTokens
                    )
                )
            }
        }

        val sorted = rawLines.sortedBy { it.timestampMs }
        return finalizeWordEndTimings(sorted)
    }

    /**
     * Parses structured LRCLIB `lyricsfile` YAML (`lines:` with `start_ms`, optional `end_ms`,
     * and optional word-level `words:` entries). Never fabricates word timings if omitted.
     */
    fun parseLyricsFileYaml(yamlContent: String): List<SyncedLyricLine> {
        if (yamlContent.isBlank()) return emptyList()

        data class MutableWord(
            var text: String = "",
            var startMs: Long? = null,
            var endMs: Long? = null
        )

        data class MutableLine(
            var text: String = "",
            var startMs: Long? = null,
            var endMs: Long? = null,
            val words: MutableList<MutableWord> = mutableListOf()
        )

        val parsedLines = mutableListOf<MutableLine>()
        var inLinesSection = false
        var inWordsSection = false
        var lineItemIndent: Int? = null
        var wordItemIndent: Int? = null
        var currentLine: MutableLine? = null
        var currentWord: MutableWord? = null

        fun flushWord() {
            val w = currentWord ?: return
            val cleaned = w.text.trim()
            val start = w.startMs
            if (cleaned.isNotEmpty() && start != null) {
                currentLine?.words?.add(w.copy(text = cleaned))
            }
            currentWord = null
        }

        fun flushLine() {
            flushWord()
            val line = currentLine ?: return
            val start = line.startMs
            if (line.text.isNotBlank() && start != null) {
                parsedLines.add(line)
            }
            currentLine = null
            inWordsSection = false
            wordItemIndent = null
        }

        for (raw in yamlContent.lines()) {
            val line = raw.trimEnd()
            val indent = line.indexOfFirst { it != ' ' }.let { if (it == -1) line.length else it }
            val trimmed = line.trimStart()
            if (indent == 0 && trimmed == "lines:") {
                inLinesSection = true
                continue
            }
            if (!inLinesSection) continue
            if (trimmed.isEmpty()) continue
            // Top-level next YAML section such as `plain: |` ends `lines:`
            if (indent == 0 && !trimmed.startsWith("-")) {
                flushLine()
                inLinesSection = false
                continue
            }

            when {
                trimmed.startsWith("- text:") -> {
                    val baseLineIndent = lineItemIndent
                    if (baseLineIndent == null || indent <= baseLineIndent || !inWordsSection) {
                        flushLine()
                        lineItemIndent = baseLineIndent ?: indent
                        currentLine = MutableLine(text = unquoteYamlValue(trimmed.removePrefix("- text:")))
                    } else {
                        flushWord()
                        wordItemIndent = wordItemIndent ?: indent
                        currentWord = MutableWord(text = unquoteYamlValue(trimmed.removePrefix("- text:")))
                    }
                }
                trimmed.startsWith("words:") -> {
                    inWordsSection = true
                }
                trimmed.startsWith("start_ms:") -> {
                    val ms = trimmed.removePrefix("start_ms:").trim().toLongOrNull()
                    val wIndent = wordItemIndent
                    if (inWordsSection && wIndent != null && indent > wIndent && currentWord != null) {
                        currentWord?.startMs = ms
                    } else if (!inWordsSection || currentWord == null) {
                        currentLine?.startMs = ms
                    }
                }
                trimmed.startsWith("end_ms:") -> {
                    val ms = trimmed.removePrefix("end_ms:").trim().toLongOrNull()
                    val wIndent = wordItemIndent
                    if (inWordsSection && wIndent != null && indent > wIndent && currentWord != null) {
                        currentWord?.endMs = ms
                    } else if (!inWordsSection || currentWord == null) {
                        currentLine?.endMs = ms
                    }
                }
            }
        }
        flushLine()

        val domainLines = parsedLines.map { ml ->
            val start = ml.startMs ?: 0L
            val wordTimings = ml.words.mapNotNull { mw ->
                val ws = mw.startMs ?: return@mapNotNull null
                val we = mw.endMs ?: (ws + 350L)
                LyricWordTiming(startMs = ws, endMs = we.coerceAtLeast(ws + 80L), text = mw.text)
            }
            SyncedLyricLine(
                timestampMs = start,
                text = ml.text.trim(),
                words = wordTimings,
                endTimestampMs = ml.endMs
            )
        }.sortedBy { it.timestampMs }

        return finalizeWordEndTimings(domainLines)
    }

    private fun unquoteYamlValue(raw: String): String {
        val trimmed = raw.trim()
        return when {
            trimmed.length >= 2 && trimmed.startsWith("'") && trimmed.endsWith("'") ->
                trimmed.substring(1, trimmed.length - 1).replace("''", "'")
            trimmed.length >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"") ->
                trimmed.substring(1, trimmed.length - 1)
                    .replace("\\\"", "\"")
                    .replace("\\n", " ")
            else -> trimmed
        }
    }

    private fun parseWordTimedBody(body: String): List<LyricWordTiming> {
        val matches = WORD_TIMESTAMP_REGEX.findAll(body).toList()
        if (matches.isEmpty()) return emptyList()

        val words = mutableListOf<LyricWordTiming>()
        for (i in matches.indices) {
            val startMs = parseMatchMs(matches[i].groupValues) ?: continue
            val textStart = matches[i].range.last + 1
            val textEnd = if (i + 1 < matches.size) matches[i + 1].range.first else body.length
            val chunk = body.substring(textStart, textEnd).trim()
            if (chunk.isNotEmpty()) {
                words.add(LyricWordTiming(startMs = startMs, endMs = startMs + 400L, text = chunk))
            }
        }
        return words
    }

    private fun finalizeWordEndTimings(lines: List<SyncedLyricLine>): List<SyncedLyricLine> {
        return lines.mapIndexed { lineIdx, line ->
            val nextLineStart = lines.getOrNull(lineIdx + 1)?.timestampMs
            val effectiveLineEnd = line.endTimestampMs ?: nextLineStart
            if (line.words.isEmpty()) {
                line.copy(endTimestampMs = effectiveLineEnd)
            } else {
                val updatedWords = line.words.mapIndexed { wordIdx, word ->
                    val candidateEnd = when {
                        wordIdx + 1 < line.words.size -> line.words[wordIdx + 1].startMs
                        effectiveLineEnd != null -> effectiveLineEnd.coerceAtMost(word.startMs + 4_500L)
                        else -> word.startMs + 1_200L
                    }
                    word.copy(endMs = candidateEnd.coerceAtLeast(word.startMs + 90L))
                }
                line.copy(words = updatedWords, endTimestampMs = effectiveLineEnd)
            }
        }
    }

    private fun parseMatchMs(groups: List<String>): Long? {
        val minutes = groups.getOrNull(1)?.toLongOrNull() ?: return null
        val seconds = groups.getOrNull(2)?.toLongOrNull() ?: return null
        val fractionRaw = groups.getOrNull(3).orEmpty()
        val millis = when (fractionRaw.length) {
            0 -> 0L
            1 -> (fractionRaw.toLongOrNull() ?: 0L) * 100L
            2 -> (fractionRaw.toLongOrNull() ?: 0L) * 10L
            else -> fractionRaw.take(3).toLongOrNull() ?: 0L
        }
        return (minutes * 60_000L) + (seconds * 1_000L) + millis
    }

    /**
     * Returns the index of the active lyric line for the current playback position,
     * or -1 if playback hasn't reached the first timestamp yet.
     */
    fun findActiveLineIndex(lines: List<SyncedLyricLine>, positionMs: Long): Int {
        if (lines.isEmpty() || positionMs < lines.first().timestampMs) return -1
        var low = 0
        var high = lines.lastIndex
        var result = 0
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (lines[mid].timestampMs <= positionMs) {
                result = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return result
    }

    fun findActiveWordIndex(words: List<LyricWordTiming>, positionMs: Long): Int {
        if (words.isEmpty() || positionMs < words.first().startMs) return -1
        var low = 0
        var high = words.lastIndex
        var result = 0
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (words[mid].startMs <= positionMs) {
                result = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return result
    }
}
