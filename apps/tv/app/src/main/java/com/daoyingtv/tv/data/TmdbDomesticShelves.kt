package com.daoyingtv.tv.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

internal const val TMDB_REALITY_GENRE = 10764
internal const val TMDB_TALK_GENRE = 10767
// Local catalog category only; requests to the existing API always use a numeric genre.
internal const val TMDB_VARIETY_CATEGORY = "variety"

internal fun domesticToday(): String = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply {
    timeZone = TimeZone.getTimeZone("Asia/Shanghai")
}.format(Date())

internal fun domesticFilter(today: String = domesticToday()) = DiscoverFilter(year = today.take(4), country = "CN")

internal fun isDomesticShortcut(type: String, genre: String?, filter: DiscoverFilter, shortcutGenre: String?, today: String = domesticToday()): Boolean =
    type == "tv" && genre == shortcutGenre && filter == domesticFilter(today)

private val varietyGenres = setOf(TMDB_REALITY_GENRE, TMDB_TALK_GENRE)
private val firstAirDateFormat = Regex("\\d{4}-\\d{2}-\\d{2}")

internal data class DomesticTmdbEntry(
    val card: Card,
    val genres: Set<Int>,
    val popularity: Double,
    val firstAirDate: String
)

internal data class RankedTmdbPage(val entries: List<DomesticTmdbEntry>, val totalPages: Int?)

/**
 * Merge ordered, independently paged numeric genre feeds. Read at most one page
 * ahead per feed, remember emitted keys, and cache the resulting display pages.
 * The total is a known lower bound until both feeds are exhausted.
 */
internal class VarietyCatalog(val filter: DiscoverFilter, private val pageSize: Int = 20) {
    private class Cursor(val genre: Int) {
        var next = 1
        var exhausted = false
        val queued = ArrayDeque<DomesticTmdbEntry>()
    }

    private val cursors = listOf(Cursor(TMDB_REALITY_GENRE), Cursor(TMDB_TALK_GENRE))
    private val emitted = mutableSetOf<String>()
    private val merged = mutableListOf<Card>()
    private val ranking = when (filter.sort) {
        "rating" -> compareByDescending<DomesticTmdbEntry> { it.card.score.takeIf(Double::isFinite) ?: 0.0 }
        "newest" -> compareByDescending<DomesticTmdbEntry> { it.firstAirDate }
        else -> compareByDescending<DomesticTmdbEntry> { it.popularity.takeIf(Double::isFinite) ?: 0.0 }
    }

    suspend fun page(target: Int, fetch: suspend (genre: Int, page: Int) -> RankedTmdbPage): Page {
        require(target > 0)
        // One unique item beyond the requested page is enough to enable Next.
        val needed = target * pageSize + 1
        while (merged.size < needed) {
            val empty = cursors.filter { it.queued.isEmpty() && !it.exhausted }
            if (empty.isNotEmpty()) {
                val results = coroutineScope { empty.map { cursor -> async { fetch(cursor.genre, cursor.next) } }.awaitAll() }
                empty.zip(results).forEach { (cursor, result) ->
                    cursor.queued.addAll(result.entries.filter { it.card.kind == "tv" }.sortedWith(ranking))
                    cursor.exhausted = cursor.next >= 500 || (result.totalPages?.let { cursor.next >= it } ?: result.entries.isEmpty())
                    cursor.next++
                }
                // A feed may return an empty filtered page before its reported end.
                if (cursors.any { it.queued.isEmpty() && !it.exhausted }) continue
            }
            val next = cursors.filter { it.queued.isNotEmpty() }
                .minWithOrNull { first, second -> ranking.compare(first.queued.first(), second.queued.first()) } ?: break
            val entry = next.queued.removeFirst()
            if (emitted.add(entry.card.key)) merged += entry.card
        }
        val knownPages = ((merged.size + pageSize - 1) / pageSize).coerceAtLeast(1)
        return Page(merged.drop((target - 1) * pageSize).take(pageSize), knownPages)
    }
}

/**
 * Each existing TMDB discovery request has an independent result. Missing shelves do not
 * break the homepage and the general list can still contribute correctly classified variety.
 */
internal suspend fun loadDomesticShelves(
    today: String,
    fetch: suspend (genre: Int?) -> List<DomesticTmdbEntry>
): List<Shelf> = coroutineScope {
    val results = listOf(null, TMDB_REALITY_GENRE, TMDB_TALK_GENRE).map { genre ->
        async {
            try {
                fetch(genre)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ServiceAuthRequired) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
        }
    }.awaitAll().map { entries ->
        entries.filter { entry ->
            entry.card.kind == "tv" && firstAirDateFormat.matches(entry.firstAirDate) &&
                entry.firstAirDate.startsWith(today.take(4) + "-") && entry.firstAirDate <= today
        }
    }

    val (tv, reality, talk) = results
    val variety = tv.filter { entry -> entry.genres.any { it in varietyGenres } } + reality + talk
    val varietyKeys = variety.mapTo(mutableSetOf()) { it.card.key }
    fun ranked(entries: List<DomesticTmdbEntry>) = entries
        .sortedByDescending { entry -> entry.popularity.takeIf { it.isFinite() } ?: 0.0 }
        .distinctBy { it.card.key }.take(20).map { it.card }

    listOf(
        Shelf("国产热门剧集", ranked(tv.filterNot { it.card.key in varietyKeys })),
        Shelf("国产热门综艺", ranked(variety))
    ).filter { it.cards.isNotEmpty() }
}
