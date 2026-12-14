package com.daoyingtv.tv.data

import java.text.Normalizer
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

private val seasonMarker = Regex("""第([零一二两三四五六七八九十\d]+)季|\b(?:S|Season\s*)(\d{1,3})(?:\b|(?=E\d))""", RegexOption.IGNORE_CASE)
private val editionSuffix = Regex(
    """(?:[\s·:：_-]*[（(【\[]?\s*)(?:国语|粤语|英语|日语|韩语|普通话|国配|双语|中字|高清|超清|4K|1080P)(?:配音|版)?(?:\s*[）)】\]]?)\s*$""",
    RegexOption.IGNORE_CASE
)
private val extras = Regex("解说|预告|花絮|片段")
private fun normalizedTitle(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC)
    .filter(Char::isLetterOrDigit).lowercase(Locale.ROOT)

private fun seasonNumber(value: String): Int? {
    val text = seasonMarker.find(value)?.groupValues?.drop(1)?.firstOrNull(String::isNotEmpty) ?: return null
    text.toIntOrNull()?.let { return it }
    fun digit(value: String) = when (value) {
        "两" -> 2
        else -> "零一二三四五六七八九".indexOf(value).takeIf { value.length == 1 && it >= 0 }
    }
    if ('十' !in text) return digit(text)
    return (digit(text.substringBefore('十')) ?: 1) * 10 + (digit(text.substringAfter('十')) ?: 0)
}

internal fun matchesCmsCard(seed: Card, candidate: Card, season: Int?): Boolean {
    if (extras.containsMatchIn(candidate.title + candidate.group)) return false
    val actualSeason = seasonNumber(candidate.title)
    if (season != null && (actualSeason ?: 1) != season) return false
    if (seed.kind == "movie" && seed.year.toIntOrNull() != null &&
        candidate.year.toIntOrNull() != null && seed.year != candidate.year) return false
    fun withoutSeason(value: String) = if (season == null) value else seasonMarker.replace(value, "")
    val expected = setOf(normalizedTitle(withoutSeason(seed.title)), normalizedTitle(withoutSeason(seed.original))) - ""
    val candidateTitle = withoutSeason(candidate.title)
    var title = candidateTitle
    while (title.isNotBlank()) {
        if (normalizedTitle(title) in expected) return true
        val suffix = editionSuffix.find(title) ?: return false
        title = title.substring(0, suffix.range.first)
    }
    return false
}

internal fun matchLocalCms(seed: Card, sources: List<TvSource>, season: Int?, client: (TvSource) -> CmsClient): Flow<List<Card>> = channelFlow {
    val limiter = Semaphore(3)
    val aggregate = Mutex()
    val matches = linkedMapOf<String, Card>()
    val titles = listOf(seed.title, seed.original).filter(String::isNotBlank).distinctBy(::normalizedTitle)
    sources.forEach { source ->
        launch {
            val results = limiter.withPermit {
                val cms = client(source)
                titles.flatMap { title ->
                    try {
                        cms.catalog(null, title, 1).items.filter { matchesCmsCard(seed, it, season) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        emptyList()
                    }
                }
            }
            if (results.isNotEmpty()) aggregate.withLock {
                val size = matches.size
                results.forEach { match -> matches.getOrPut(match.key) { match } }
                if (matches.size != size) send(matches.values.toList())
            }
        }
    }
}
