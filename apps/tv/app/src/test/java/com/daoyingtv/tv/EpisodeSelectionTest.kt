package com.daoyingtv.tv

import com.daoyingtv.tv.data.Episode
import com.daoyingtv.tv.data.Line
import com.daoyingtv.tv.data.parseCmsLines
import org.junit.Assert.*
import org.junit.Test

class EpisodeSelectionTest {
    private val lines = listOf(
        Line("web", listOf(Episode("第1期", "https://example.invalid/watch/1"), Episode("第2期", "https://example.invalid/watch/2"))),
        Line("hls", listOf(Episode("第2期", "https://example.invalid/2.m3u8?token=test"), Episode("第1期", "https://example.invalid/1.m3u8")))
    )

    @Test fun prefersKnownMediaButDoesNotDiscardExtensionlessLine() {
        assertFalse(knownDirectVideo(lines[0].episodes[0]))
        assertTrue(knownDirectVideo(lines[1].episodes[0]))
        assertEquals(1, preferredLineIndex(lines))
        assertEquals(0, preferredLineIndex(lines.take(1)))
        assertFalse(knownDirectVideo(Episode("第1期", "https://example.invalid/player.html?url=foo.m3u8")))
    }

    @Test fun alternateUsesSameNameNotSameArrayPosition() {
        assertEquals(Selection(1, 1), directEpisodeAlternative(lines, Selection(0, 0)))
        assertEquals(Selection(1, 0), directEpisodeAlternative(lines, Selection(0, 1)))
        assertNull(directEpisodeAlternative(lines, Selection(1, 0)))
        assertNull(directEpisodeAlternative(lines, Selection(0, 99)))
    }

    @Test fun doesNotGuessAmbiguousOrDifferentEpisodes() {
        val duplicate = lines[1].copy(episodes = lines[1].episodes + lines[1].episodes[1])
        assertNull(directEpisodeAlternative(listOf(lines[0], duplicate), Selection(0, 0)))
        val different = lines[1].copy(episodes = listOf(Episode("第1期加更", "https://example.invalid/extra.m3u8")))
        assertNull(directEpisodeAlternative(listOf(lines[0], different), Selection(0, 0)))
        val ambiguousCurrent = lines[0].copy(episodes = lines[0].episodes + lines[0].episodes[0])
        assertNull(directEpisodeAlternative(listOf(ambiguousCurrent, lines[1]), Selection(0, 0)))
    }

    @Test fun chooserListsOnlyUniqueExactPlayableEpisodesAndPrefersKnownMedia() {
        val additional = listOf(
            Line("其他线路", listOf(Episode("第1期", "https://example.invalid/media?id=1"))),
            Line("网页", listOf(Episode("第1期", "https://example.invalid/player.html"))),
            Line("无效", listOf(Episode("第1期", "javascript:skip"))),
            Line("其他期", listOf(Episode("第1期加更", "https://example.invalid/extra.mp4"))),
            Line("同名", listOf(Episode("第1期", "https://example.invalid/first.mp4"), Episode("第1期", "https://example.invalid/second.mp4")))
        )
        val choices = playbackLineOptions(lines + additional, Selection(0, 0))
        assertEquals(listOf(Selection(0, 0), Selection(1, 1), Selection(2, 0)), choices.map { it.selection })
        assertTrue(choices.first().selected)
        assertTrue(choices[1].direct)
        assertFalse(choices[2].direct)
    }

    @Test fun chooserDisambiguatesLineLabelsAndRejectsAmbiguousCurrentEpisode() {
        val sameLineNames = lines + lines[1]
        val choices = playbackLineOptions(sameLineNames, Selection(0, 0))
        assertEquals(3, choices.map { it.label }.distinct().size)
        val ambiguous = lines[0].copy(episodes = lines[0].episodes + lines[0].episodes[0])
        assertTrue(playbackLineOptions(listOf(ambiguous, lines[1]), Selection(0, 0)).isEmpty())
    }

    @Test fun synthesizedEpisodeNamesNeverConfirmSameEpisode() {
        val separator = "$" + "$" + "$"
        val dollar = "$"
        val parsed = parseCmsLines("primary${separator}unlabeled${separator}named",
            "第1集${dollar}https://example.invalid/1.mp4${separator}https://example.invalid/2.mp4${separator}第1集${dollar}https://example.invalid/alt.mp4")
        assertEquals(listOf(Selection(0, 0), Selection(2, 0)), playbackLineOptions(parsed, Selection(0, 0)).map { it.selection })
        assertTrue(playbackLineOptions(parsed, Selection(1, 0)).isEmpty())
    }

    @Test fun pageTurnsFocusToFirstOrLastActualEpisode() {
        assertEquals(20, episodePageFocusIndex(54, 20, 0, 1))
        assertEquals(40, episodePageFocusIndex(54, 20, 1, 2))
        assertEquals(39, episodePageFocusIndex(54, 20, 2, 1))
        assertEquals(19, episodePageFocusIndex(54, 20, 1, 0))
        assertEquals(7, episodePageFocusIndex(10, 8, 1, 0))
        assertNull(episodePageFocusIndex(54, 20, 2, 3))
        assertNull(episodePageFocusIndex(0, 20, 0, 1))
    }
}
