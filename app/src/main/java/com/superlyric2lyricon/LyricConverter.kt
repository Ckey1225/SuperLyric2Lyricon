/*
 * Copyright 2026 SuperLyric2Lyricon Contributors
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package com.superlyric2lyricon

import com.hchen.superlyricapi.model.Lyric
import com.hchen.superlyricapi.model.Line
import com.hchen.superlyricapi.model.Word
import io.github.proify.lyricon.lyric.model.LyricWord
import io.github.proify.lyricon.lyric.model.RichLyricLine
import io.github.proify.lyricon.lyric.model.Song

/**
 * Pure conversion between SuperLyricApi 5.0 models and Lyricon provider models.
 * Kept free of Android dependencies so it can be unit-tested on the JVM.
 */
object LyricConverter {

    private const val DEFAULT_LINE_DURATION_MS = 1000L

    fun toSong(lyric: Lyric): Song {
        val sourceLines = lyric.lines.filter { it.text.isNotBlank() }
        val lines = ArrayList<RichLyricLine>(sourceLines.size)
        for (i in sourceLines.indices) {
            val line = sourceLines[i]
            val next = sourceLines.getOrNull(i + 1)
            val begin = line.start
            val end = resolveEnd(begin, line.end, next?.start)
            lines += RichLyricLine(
                begin = begin,
                end = end,
                duration = end - begin,
                text = line.text,
                words = convertWords(line.words),
                translation = line.translation?.takeIf { it.isNotBlank() && it.trim() != "//" },
                roma = line.phonetic?.takeIf { it.isNotBlank() },
            )
        }
        val duration = lyric.duration.takeIf { it > 0L }
            ?: (lines.lastOrNull()?.end ?: 0L)
        return Song(
            id = lyric.id,
            name = lyric.title,
            artist = lyric.artist,
            duration = duration,
            lyrics = lines.takeIf { it.isNotEmpty() },
        )
    }

    /**
     * Lyricon drops lines with `end <= begin` or zero duration, so repair invalid timings
     * using the next line start or a fixed fallback duration.
     */
    fun resolveEnd(begin: Long, rawEnd: Long, nextStart: Long?): Long {
        val end = if (rawEnd > begin) {
            rawEnd
        } else {
            maxOf(begin + 1L, nextStart ?: (begin + DEFAULT_LINE_DURATION_MS))
        }
        return maxOf(end, begin + 1L)
    }

    private fun convertWords(words: List<Word>?): List<LyricWord>? {
        if (words.isNullOrEmpty()) return null
        val converted = words.mapNotNull { word ->
            if (word.text.isBlank()) return@mapNotNull null
            val begin = word.start
            val end = maxOf(word.end, begin + 1L)
            LyricWord(
                begin = begin,
                end = end,
                duration = end - begin,
                text = word.text,
            )
        }
        return converted.takeIf { it.isNotEmpty() }
    }

    /** Stable content signature used to decide whether `setSong` has to be called again. */
    fun signature(song: Song): String {
        val sb = StringBuilder(256)
        sb.append(song.id).append('\u0001')
            .append(song.name).append('\u0001')
            .append(song.artist).append('\u0001')
            .append(song.duration).append('\u0001')
            .append(song.lyrics?.size ?: 0)
        song.lyrics?.forEach { line ->
            sb.append('\u0002')
                .append(line.begin).append(',')
                .append(line.end).append(',')
                .append(line.text).append(',')
                .append(line.translation).append(',')
                .append(line.roma).append(',')
                .append(line.words?.size ?: 0)
            line.words?.forEach { word ->
                sb.append('\u0003')
                    .append(word.begin).append(',')
                    .append(word.end).append(',')
                    .append(word.text)
            }
        }
        return sb.toString()
    }

    fun convertLineForTest(line: Line, nextStart: Long?): RichLyricLine {
        val begin = line.start
        val end = resolveEnd(begin, line.end, nextStart)
        return RichLyricLine(
            begin = begin,
            end = end,
            duration = end - begin,
            text = line.text,
            words = convertWords(line.words),
            translation = line.translation?.takeIf { it.isNotBlank() && it.trim() != "//" },
            roma = line.phonetic?.takeIf { it.isNotBlank() },
        )
    }
}
