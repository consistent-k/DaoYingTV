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

/** Merge the two equally paged genre feeds without sending a compound genre to older servers. */
internal suspend fun loadVarietyPage(
    page: Int, sort: String, fetch: suspend (genre: Int, page: Int) -> RankedTmdbPage
): Page = coroutineScope {
    val results = listOf(TMDB_REALITY_GENRE, TMDB_TALK_GENRE).map { genre ->
        async { fetch(genre, page) }
    }.awaitAll()
    val entries = results.flatMap { it.entries }.filter { it.card.kind == "tv" }
    val ranked = when (sort) {
        "rating" -> entries.sortedByDescending { it.card.score.takeIf(Double::isFinite) ?: 0.0 }
        "newest" -> entries.sortedByDescending { it.firstAirDate }
        else -> entries.sortedByDescending { it.popularity.takeIf(Double::isFinite) ?: 0.0 }
    }
    Page(ranked.distinctBy { it.card.key }.map { it.card }, results.mapNotNull { it.totalPages }.maxOrNull())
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
