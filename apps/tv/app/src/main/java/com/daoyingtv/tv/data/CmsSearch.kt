package com.daoyingtv.tv.data

import java.text.Normalizer
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal data class CmsSearchOutcome(val source: TvSource, val page: Page?)

/** Emit every source outcome independently so slow or unavailable sources cannot hide existing results. */
internal fun searchLocalCms(sources: List<TvSource>, fetch: suspend (TvSource) -> Page): Flow<CmsSearchOutcome> = channelFlow {
    val limit = Semaphore(6)
    sources.forEach { source ->
        launch {
            val result = limit.withPermit {
                try { fetch(source) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
            }
            send(CmsSearchOutcome(source, result))
        }
    }
}

private fun searchTitle(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC)
    .filter(Char::isLetterOrDigit).lowercase(Locale.ROOT)

/** Keep the first representative of a group stable as other sources arrive. */
internal class CmsSearchSession(val query: String, val page: Int, private val sources: List<TvSource>) {
    private val cards = linkedMapOf<String, Card>()
    private val outcomes = linkedMapOf<String, Boolean>()
    private var knownPages: Int? = null
    private var fixedOrder: List<String>? = null
    val total get() = sources.size
    val completed get() = outcomes.size
    val succeeded get() = outcomes.values.count { it }
    val failed get() = completed - succeeded
    val failedSources get() = sources.filter { outcomes[it.id] == false }
    val itemCount get() = cards.size
    val lastPage get() = knownPages ?: if (cards.isNotEmpty()) page + 1 else page

    fun accept(result: CmsSearchOutcome) {
        outcomes[result.source.id] = result.page != null
        val response = result.page ?: return
        response.totalPages?.let { knownPages = maxOf(knownPages ?: it, it) }
        response.items.forEach { cards.getOrPut(it.key) { it } }
    }

    fun retry(targets: List<TvSource>) {
        targets.forEach { if (outcomes[it.id] == false) outcomes.remove(it.id) }
    }

    fun lockOrder() {
        if (fixedOrder == null) fixedOrder = groups().map { it.card.key }.takeIf { it.isNotEmpty() }
    }

    fun groups(): List<TvSearchGroup> {
        val expected = searchTitle(query)
        val sorted = groupTvSearch(cards.values.toList()).sortedBy { group ->
            val title = searchTitle(group.card.title)
            when {
                title == expected -> 0
                expected.isNotEmpty() && title.contains(expected) -> 1
                else -> 2
            }
        }
        val order = fixedOrder ?: return sorted
        val byKey = sorted.associateBy { it.card.key }
        val known = order.toHashSet()
        val stable = order.mapNotNull(byKey::get) + sorted.filter { it.card.key !in known }
        fixedOrder = stable.map { it.card.key }
        return stable
    }
}
