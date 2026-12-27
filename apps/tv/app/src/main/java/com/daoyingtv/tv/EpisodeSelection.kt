package com.daoyingtv.tv

import com.daoyingtv.tv.data.CmsClient
import com.daoyingtv.tv.data.Episode
import com.daoyingtv.tv.data.Line
import com.daoyingtv.tv.data.TvNetwork
import java.util.Locale

data class Selection(val lineIndex: Int, val episodeIndex: Int)

private val directVideoExtensions = setOf("m3u8", "mp4", "m4v", "mkv", "webm", "ts", "mov")

/** A positive hint, not a rejection rule: some valid media URLs have no extension. */
internal fun knownDirectVideo(episode: Episode): Boolean = TvNetwork.parseAddress(episode.address)
    ?.encodedPath?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)?.let { it in directVideoExtensions } == true

internal fun preferredLineIndex(lines: List<Line>): Int = lines.indexOfFirst { line ->
    line.episodes.firstOrNull()?.let(::knownDirectVideo) == true
}.coerceAtLeast(0)

internal data class PlaybackLineOption(val selection: Selection, val label: String, val direct: Boolean, val selected: Boolean)

/** Match the exact, unique episode label on each line; never infer a match from its position. */
internal fun playbackLineOptions(lines: List<Line>, current: Selection): List<PlaybackLineOption> {
    val line = lines.getOrNull(current.lineIndex) ?: return emptyList()
    val episode = line.episodes.getOrNull(current.episodeIndex) ?: return emptyList()
    if (!episode.hasExplicitName) return emptyList()
    val name = episode.name.trim().takeIf(String::isNotBlank) ?: return emptyList()
    if (line.episodes.count { it.name.trim() == name } != 1) return emptyList()

    fun label(index: Int): String {
        val lineName = lines[index].name.ifBlank { "线路" }
        return if (lines.count { it.name.ifBlank { "线路" } == lineName } == 1) lineName else "$lineName · ${index + 1}"
    }
    val selected = PlaybackLineOption(current, label(current.lineIndex), knownDirectVideo(episode), true)
    val alternatives = lines.mapIndexedNotNull { index, other ->
        if (index == current.lineIndex) return@mapIndexedNotNull null
        val match = other.episodes.withIndex().filter { it.value.name.trim() == name }.singleOrNull()
            ?: return@mapIndexedNotNull null
        if (!match.value.hasExplicitName) return@mapIndexedNotNull null
        // Extensionless media remains selectable, but known web pages and invalid URLs do not.
        if (runCatching { CmsClient.playback(match.value) }.isFailure) return@mapIndexedNotNull null
        PlaybackLineOption(Selection(index, match.index), label(index), knownDirectVideo(match.value), false)
    }
    return listOf(selected) + alternatives.sortedByDescending { it.direct }
}

/** A direct-video hint is preferred; a valid extensionless line still remains in the chooser. */
internal fun directEpisodeAlternative(lines: List<Line>, current: Selection): Selection? =
    playbackLineOptions(lines, current).firstOrNull { !it.selected && it.direct }?.selection

/** Forward pages start at the first item; backward pages resume at their final item. */
internal fun episodePageFocusIndex(total: Int, pageSize: Int, from: Int, to: Int): Int? {
    if (total <= 0 || pageSize <= 0 || from == to || to !in 0..((total - 1) / pageSize)) return null
    val first = to * pageSize
    return if (to > from) first else first + minOf(pageSize, total - first) - 1
}
