package com.daoyingtv.tv.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class CmsSearchTest {
    private fun source(id: String) = TvSource(id, id, "https://example.invalid/$id".toHttpUrl())
    private fun card(id: String, title: String, source: String) = Card(id, title, sourceId = source, year = "2026", group = "电视剧")

    @Test
    fun fastSourceArrivesWithoutWaitingForSlowSourceAndCancellationStopsIt() = runBlocking {
        val slowStarted = CompletableDeferred<Unit>()
        val slowStopped = CompletableDeferred<Unit>()
        val fastPage = Page(listOf(card("1", "后会友期", "fast")), 1)
        val result = async {
            searchLocalCms(listOf(source("slow"), source("fast"))) { current ->
                if (current.id == "slow") {
                    slowStarted.complete(Unit)
                    try { CompletableDeferred<Page>().await() }
                    finally { slowStopped.complete(Unit) }
                } else {
                    slowStarted.await()
                    fastPage
                }
            }.first()
        }
        assertEquals(fastPage, withTimeout(2_000) { result.await().page })
        withTimeout(2_000) { slowStopped.await() }
    }

    @Test
    fun limitsActiveRequestsToSix() = runBlocking {
        var active = 0
        var peak = 0
        val gate = CompletableDeferred<Unit>()
        val results = withTimeout(2_000) {
            searchLocalCms((1..12).map { source(it.toString()) }) {
                active++
                peak = maxOf(peak, active)
                if (active == 6) gate.complete(Unit)
                try {
                    gate.await()
                    kotlinx.coroutines.yield()
                    Page(emptyList(), 1)
                } finally { active-- }
            }.toList()
        }
        assertEquals(12, results.size)
        assertEquals(6, peak)
    }

    @Test
    fun reportsFailuresAndEmptySuccessfulPagesSeparately() = runBlocking {
        val good = Page(emptyList(), 1)
        val results = searchLocalCms(listOf(source("bad"), source("empty"))) { current ->
            if (current.id == "bad") throw IllegalStateException("offline")
            good
        }.toList()
        assertEquals(2, results.size)
        assertEquals(1, results.count { it.page == null })
        assertEquals(1, results.count { it.page == good })
    }

    @Test
    fun retryPreservesSuccessfulResultsAndFocusedOrder() {
        val first = source("first")
        val second = source("second")
        val session = CmsSearchSession("target", 1, listOf(first, second))
        val other = card("1", "other", first.id)
        val exact = card("2", "target", second.id)
        session.accept(CmsSearchOutcome(first, Page(listOf(other), 1)))
        session.accept(CmsSearchOutcome(second, null))
        session.lockOrder()
        assertEquals(listOf(second), session.failedSources)
        session.retry(listOf(second))
        assertEquals(1, session.completed)
        session.accept(CmsSearchOutcome(second, Page(listOf(exact), 1)))
        assertEquals(listOf(other.key, exact.key), session.groups().map { it.card.key })
        assertEquals(2, session.succeeded)
        assertEquals(0, session.failed)
    }

    @Test
    fun retryWithNoResultsKeepsExactTitlePriority() {
        val first = source("first")
        val second = source("second")
        val session = CmsSearchSession("target", 1, listOf(first, second))
        session.accept(CmsSearchOutcome(first, null))
        session.accept(CmsSearchOutcome(second, null))
        session.lockOrder()
        session.retry(session.failedSources)
        val partial = card("1", "target extra", first.id)
        val exact = card("2", "target", second.id)
        session.accept(CmsSearchOutcome(first, Page(listOf(partial), 1)))
        session.groups()
        session.accept(CmsSearchOutcome(second, Page(listOf(exact), 1)))
        assertEquals(listOf(exact.key, partial.key), session.groups().map { it.card.key })
    }

    @Test
    fun exactTitleIsPrioritizedAndGroupedWithoutChangingRepresentative() {
        val session = CmsSearchSession("后会友期", 1, listOf(source("first"), source("second"), source("third"), source("failed")))
        val unrelated = card("1", "后会有期", "first")
        val partial = card("2", "后会友期 番外", "first")
        val exact = card("3", "后会友期", "second")
        val duplicate = card("4", "后会友期", "third")
        session.accept(CmsSearchOutcome(source("first"), Page(listOf(unrelated, partial), 2)))
        session.accept(CmsSearchOutcome(source("second"), Page(listOf(exact), 1)))
        session.accept(CmsSearchOutcome(source("third"), Page(listOf(duplicate, exact), 3)))
        session.accept(CmsSearchOutcome(source("failed"), null))
        assertEquals(4, session.completed)
        assertEquals(3, session.succeeded)
        assertEquals(1, session.failed)
        assertEquals(4, session.itemCount)
        assertEquals(3, session.lastPage)
        val groups = session.groups()
        assertEquals(listOf(exact.title, partial.title, unrelated.title), groups.map { it.card.title })
        assertEquals(exact.key, groups.first().card.key)
        assertEquals(listOf(exact, duplicate), groups.first().items)
        assertEquals("2 个来源", groups.first().card.note)
    }
}
