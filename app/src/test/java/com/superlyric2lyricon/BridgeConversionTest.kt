package com.superlyric2lyricon

import com.hchen.superlyricapi.model.Line
import com.hchen.superlyricapi.model.Lyric
import com.hchen.superlyricapi.model.Word
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeConversionTest {

    private fun lyric(
        id: String = "song-1",
        title: String = "普通朋友",
        artist: String = "陶喆",
        album: String = "I'm OK",
        duration: Long = 0L,
        lines: List<Line>,
    ) = Lyric(id, title, artist, album, duration, lines)

    @Test
    fun basicFieldMapping() {
        val song = LyricConverter.toSong(
            lyric(lines = listOf(Line("我无法只是普通朋友", 1000L, 3000L)))
        )
        assertEquals("song-1", song.id)
        assertEquals("普通朋友", song.name)
        assertEquals("陶喆", song.artist)
        assertEquals(3000L, song.duration)
        val line = song.lyrics!!.single()
        assertEquals("我无法只是普通朋友", line.text)
        assertEquals(1000L, line.begin)
        assertEquals(3000L, line.end)
        assertEquals(2000L, line.duration)
    }

    @Test
    fun wordsAreMappedAndRepaired() {
        val song = LyricConverter.toSong(
            lyric(
                lines = listOf(
                    Line(
                        "你好世界", 0L, 900L,
                        listOf(
                            Word("你好", 0L, 400L),
                            Word("世界", 500L, 500L), // end == start -> repaired
                        ),
                        null, null,
                    )
                )
            )
        )
        val words = song.lyrics!!.single().words!!
        assertEquals(2, words.size)
        assertEquals("你好", words[0].text)
        assertEquals(0L, words[0].begin)
        assertEquals(400L, words[0].end)
        assertEquals(400L, words[0].duration)
        assertEquals("世界", words[1].text)
        assertEquals(500L, words[1].begin)
        assertEquals(501L, words[1].end)
        assertEquals(1L, words[1].duration)
    }

    @Test
    fun noWordsStaysNull() {
        val song = LyricConverter.toSong(lyric(lines = listOf(Line("纯文本歌词", 0L, 1000L))))
        assertNull(song.lyrics!!.single().words)
    }

    @Test
    fun translationAndPhoneticMapping() {
        val song = LyricConverter.toSong(
            lyric(
                lines = listOf(
                    Line("歌詞", 0L, 1000L, null, "Lyrics", "かし"),
                    Line("空翻译", 1000L, 2000L, null, "  ", "  "),
                    Line("注释行", 2000L, 3000L, null, "//", null),
                )
            )
        )
        val lines = song.lyrics!!
        assertEquals("Lyrics", lines[0].translation)
        assertEquals("かし", lines[0].roma)
        assertNull(lines[1].translation)
        assertNull(lines[1].roma)
        assertNull(lines[2].translation)
        assertNull(lines[2].roma)
    }

    @Test
    fun invalidLineEndRepairedFromNextLine() {
        // SuperLyric Line requires end >= start, so end == start is the invalid case we can receive.
        val song = LyricConverter.toSong(
            lyric(
                lines = listOf(
                    Line("第一行", 1000L, 1000L), // end == start -> use next start
                    Line("第二行", 2500L, 2500L), // end == start -> use next start
                    Line("第三行", 4000L, 4000L), // no next -> start + 1000
                )
            )
        )
        val lines = song.lyrics!!
        assertEquals(1000L, lines[0].begin)
        assertEquals(2500L, lines[0].end)
        assertEquals(2500L, lines[1].begin)
        assertEquals(4000L, lines[1].end)
        assertEquals(4000L, lines[2].begin)
        assertEquals(5000L, lines[2].end)
        lines.forEach {
            assertTrue(it.end > it.begin)
            assertEquals(it.end - it.begin, it.duration)
        }
        // Raw end < begin (defensive repair) still resolves to next start.
        assertEquals(2000L, LyricConverter.resolveEnd(1000L, 500L, 2000L))
        assertEquals(1001L, LyricConverter.resolveEnd(1000L, 1000L, 900L))
        assertEquals(2000L, LyricConverter.resolveEnd(1000L, 0L, null))
    }

    @Test
    fun blankTextLinesAreDropped() {
        val song = LyricConverter.toSong(
            lyric(
                lines = listOf(
                    Line("", 0L, 1000L),
                    Line("  ", 1000L, 2000L),
                    Line("有效行", 2000L, 3000L),
                )
            )
        )
        assertEquals(1, song.lyrics!!.size)
        assertEquals("有效行", song.lyrics!![0].text)
    }

    @Test
    fun durationFallsBackToLastLineEnd() {
        val song = LyricConverter.toSong(
            lyric(duration = 0L, lines = listOf(Line("第一行", 0L, 1000L), Line("第二行", 1000L, 4500L)))
        )
        assertEquals(4500L, song.duration)
    }

    @Test
    fun explicitDurationWins() {
        val song = LyricConverter.toSong(
            lyric(duration = 6000L, lines = listOf(Line("第一行", 0L, 1000L)))
        )
        assertEquals(6000L, song.duration)
    }

    @Test
    fun allBlankLinesYieldNullLyrics() {
        val song = LyricConverter.toSong(lyric(lines = listOf(Line(" ", 0L, 1000L))))
        assertNull(song.lyrics)
    }

    @Test
    fun signatureStableForSameContentAndChangesOnEdit() {
        val a = LyricConverter.toSong(lyric(lines = listOf(Line("第一行", 0L, 1000L))))
        val b = LyricConverter.toSong(lyric(lines = listOf(Line("第一行", 0L, 1000L))))
        val c = LyricConverter.toSong(lyric(lines = listOf(Line("第一行", 0L, 1001L))))
        val d = LyricConverter.toSong(lyric(lines = listOf(Line("第一行", 0L, 1000L, listOf(Word("第", 0L, 500L)), null, null))))
        assertEquals(LyricConverter.signature(a), LyricConverter.signature(b))
        assertNotNull(LyricConverter.signature(a))
        assertTrue(LyricConverter.signature(a) != LyricConverter.signature(c))
        assertTrue(LyricConverter.signature(a) != LyricConverter.signature(d))
    }

    @Test
    fun titleArtistChangeChangesSignature() {
        val a = LyricConverter.toSong(lyric(title = "A", lines = listOf(Line("行", 0L, 1000L))))
        val b = LyricConverter.toSong(lyric(title = "B", lines = listOf(Line("行", 0L, 1000L))))
        assertTrue(LyricConverter.signature(a) != LyricConverter.signature(b))
    }

    @Test
    fun lineStartZeroIsValid() {
        val song = LyricConverter.toSong(lyric(lines = listOf(Line("开始", 0L, 500L))))
        assertEquals(0L, song.lyrics!![0].begin)
        assertEquals(500L, song.lyrics!![0].end)
    }
}
