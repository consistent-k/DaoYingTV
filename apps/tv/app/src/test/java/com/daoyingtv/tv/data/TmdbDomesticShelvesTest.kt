package com.daoyingtv.tv.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
