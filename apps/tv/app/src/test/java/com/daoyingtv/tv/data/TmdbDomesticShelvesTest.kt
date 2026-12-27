package com.daoyingtv.tv.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TmdbDomesticShelvesTest {
    private val today = "2026-12-27"

    private fun entry(
        id: String,
        popularity: Double,
        genres: Set<Int> = emptySet(),
        firstAirDate: String = "2026-12-01",
        mediaType: String = "tv"
    ) = DomesticTmdbEntry(Card(id, id, kind = mediaType), genres, popularity, firstAirDate)

    @Test
    fun separatesDomesticTelevisionAndVarietyAndRanksAcrossGenreLists() = runBlocking {
        val drama = entry("drama", 12.0)
        val reality = entry("reality", 20.0, setOf(TMDB_REALITY_GENRE))
        val talk = entry("talk", 30.0, setOf(TMDB_TALK_GENRE))
        val mixed = entry("mixed", 25.0, setOf(TMDB_REALITY_GENRE, TMDB_TALK_GENRE))
        val calls = mutableListOf<Int?>()
        val shelves = loadDomesticShelves(today) { genre ->
            calls += genre
            when (genre) {
                null -> listOf(drama, reality, mixed)
                TMDB_REALITY_GENRE -> listOf(reality, mixed)
                else -> listOf(talk, mixed)
            }
        }

        assertEquals(setOf(null, TMDB_REALITY_GENRE, TMDB_TALK_GENRE), calls.toSet())
        assertEquals(3, calls.size)
        assertEquals(listOf("国产热门剧集", "国产热门综艺"), shelves.map { it.name })
        assertEquals(listOf(drama.card), shelves[0].cards)
        assertEquals(listOf(talk.card, mixed.card, reality.card), shelves[1].cards)
    }

    @Test
    fun combinedVarietyCatalogMergesAcrossIndependentPagesAndCachesBackNavigation() = runBlocking {
        val shared = entry("shared", 20.0, setOf(TMDB_REALITY_GENRE, TMDB_TALK_GENRE))
        val realityFirst = entry("reality-first", 35.0, setOf(TMDB_REALITY_GENRE))
        val realitySecond = entry("reality-second", 25.0, setOf(TMDB_REALITY_GENRE))
        val talk = entry("talk", 30.0, setOf(TMDB_TALK_GENRE))
        val late = entry("late", 1.0, setOf(TMDB_TALK_GENRE))
        val calls = mutableListOf<Pair<Int, Int>>()
        val catalog = VarietyCatalog(DiscoverFilter(), pageSize = 2)
        val fetch: suspend (Int, Int) -> RankedTmdbPage = { genre, page ->
            calls += genre to page
            when (genre to page) {
                TMDB_REALITY_GENRE to 1 -> RankedTmdbPage(listOf(realityFirst), 3)
                TMDB_REALITY_GENRE to 2 -> RankedTmdbPage(listOf(realitySecond), 3)
                TMDB_REALITY_GENRE to 3 -> RankedTmdbPage(listOf(shared), 3)
                TMDB_TALK_GENRE to 1 -> RankedTmdbPage(listOf(talk, shared), 2)
                TMDB_TALK_GENRE to 2 -> RankedTmdbPage(listOf(late), 2)
                else -> error("Page beyond feed end")
            }
        }
        val first = catalog.page(1, fetch)
        assertEquals(listOf(realityFirst.card, talk.card), first.items)
        assertEquals(2, first.totalPages)
        val second = catalog.page(2, fetch)
        assertEquals(listOf(realitySecond.card, shared.card), second.items)
        assertEquals(3, second.totalPages)
        val third = catalog.page(3, fetch)
        assertEquals(listOf(late.card), third.items)
        assertEquals(3, third.totalPages)
        val fetched = calls.size
        assertEquals(first.items, catalog.page(1, fetch).items)
        assertEquals(fetched, calls.size)
        assertEquals(5, fetched)
        assertEquals(5, (first.items + second.items + third.items).distinctBy(Card::key).size)
    }

    @Test
    fun combinedVarietyCatalogRespectsSelectedSort() = runBlocking {
        val popular = entry("popular", 50.0, firstAirDate = "2026-01-01").let { it.copy(card = it.card.copy(score = 6.0)) }
        val rated = entry("rated", 10.0, firstAirDate = "2026-11-01").let { it.copy(card = it.card.copy(score = 8.0)) }
        suspend fun result(sort: String) = VarietyCatalog(DiscoverFilter(sort = sort)).page(1) { genre, _ ->
            RankedTmdbPage(listOf(if (genre == TMDB_REALITY_GENRE) popular else rated), 1)
        }.items
        assertEquals(listOf(popular.card, rated.card), result("popular"))
        assertEquals(listOf(rated.card, popular.card), result("rating"))
        assertEquals(listOf(rated.card, popular.card), result("newest"))
    }

    @Test
    fun combinedVarietyCatalogHandlesEmptyShortFeedAndDoesNotReadPastEnd() = runBlocking {
        val talk = entry("talk", 20.0, setOf(TMDB_TALK_GENRE))
        val catalog = VarietyCatalog(DiscoverFilter(), pageSize = 1)
        val result = catalog.page(1) { genre, page ->
            assertEquals(1, page)
            if (genre == TMDB_REALITY_GENRE) RankedTmdbPage(emptyList(), null)
            else RankedTmdbPage(listOf(talk), 1)
        }
        assertEquals(listOf(talk.card), result.items)
        assertEquals(1, result.totalPages)
    }

    @Test
    fun shortcutHighlightRequiresExactFilterAndCategory() {
        val domestic = domesticFilter(today)
        assertTrue(isDomesticShortcut("tv", TMDB_VARIETY_CATEGORY, domestic, TMDB_VARIETY_CATEGORY, today))
        assertFalse(isDomesticShortcut("tv", TMDB_VARIETY_CATEGORY, domestic.copy(year = "2025"), TMDB_VARIETY_CATEGORY, today))
        assertFalse(isDomesticShortcut("tv", TMDB_VARIETY_CATEGORY, domestic.copy(country = "JP"), TMDB_VARIETY_CATEGORY, today))
        assertFalse(isDomesticShortcut("tv", TMDB_REALITY_GENRE.toString(), domestic, TMDB_VARIETY_CATEGORY, today))
        assertFalse(isDomesticShortcut("movie", TMDB_VARIETY_CATEGORY, domestic, TMDB_VARIETY_CATEGORY, today))
        assertTrue(isDomesticShortcut("tv", null, domestic, null, today))
    }

    @Test
    fun filtersUpcomingUnknownAndOldTitlesFromCurrentYearShelves() = runBlocking {
        val valid = entry("airing", 1.0, firstAirDate = today)
        val shelves = loadDomesticShelves(today) { genre ->
            if (genre == null) listOf(
                entry("upcoming", 30.0, firstAirDate = "2026-12-31"),
                entry("movie", 30.0, mediaType = "movie"),
                entry("old", 20.0, firstAirDate = "2025-12-01"),
                entry("unknown", 30.0, firstAirDate = ""),
                valid
            ) else emptyList()
        }

        assertEquals(listOf(Shelf("国产热门剧集", listOf(valid.card))), shelves)
    }

    @Test
    fun oneFailedRequestDoesNotDiscardAvailableShelves() = runBlocking {
        val variety = entry("reality", 5.0, setOf(TMDB_REALITY_GENRE))
        val drama = entry("drama", 10.0)
        val shelves = loadDomesticShelves(today) { genre ->
            when (genre) {
                null -> listOf(variety, drama)
                else -> throw DaoYingException("offline")
            }
        }

        assertEquals(listOf(Shelf("国产热门剧集", listOf(drama.card)), Shelf("国产热门综艺", listOf(variety.card))), shelves)
    }

    @Test
    fun authorizationErrorsAndCancellationAreNotSwallowed() = runBlocking {
        try {
            loadDomesticShelves(today) { throw ServiceAuthRequired() }
            fail("Credentials must be handled by the service owner")
        } catch (_: ServiceAuthRequired) {
            // Expected.
        }
        try {
            loadDomesticShelves(today) { throw CancellationException("cancelled") }
            fail("Cancelled work must not return fallback shelves")
        } catch (_: CancellationException) {
            // Expected.
        }
    }
}
