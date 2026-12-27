package com.daoyingtv.tv.data

import android.content.res.Resources
import androidx.core.text.HtmlCompat
import okhttp3.HttpUrl
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject

/** All CMS requests originate from the TV, never from a connected service. */
internal class CmsClient(private val source: TvSource, resources: Resources) {
    private val http = TvNetwork.cmsClient(resources)

    suspend fun categories(): List<Category> {
        val rows = fetch(listOf("ac" to "list")).optJSONArray("class")
            ?: throw DaoYingException("视频源没有返回分类列表")
        return rows.objects().mapNotNull {
            val id = it.text("type_id")
            val name = it.text("type_name")
            if (id.isBlank() || name.isBlank()) null else Category(id, name)
        }.distinctBy(Category::id)
    }

    suspend fun catalog(category: String?, query: String, page: Int): Page {
        val pageSize = if (category == null) 30 else 24
        val params = when {
            query.isNotBlank() -> listOf("wd" to query, "pg" to page.toString())
            category != null -> listOf("t" to category, "pg" to page.toString(), "pagesize" to pageSize.toString())
            else -> listOf("t" to "0", "pg" to page.toString(), "pagesize" to pageSize.toString())
        }
        val result = fetch(listOf("ac" to "detail") + params)
        val list = result.optJSONArray("list") ?: throw DaoYingException("视频源没有返回影片列表")
        val totalPages = cmsPageCount(
            result.optInt("pagecount"), result.optLong("total"), result.optInt("limit"),
            fallbackPageSize = pageSize.takeIf { query.isBlank() }
        )
        return Page(list.objects().mapNotNull(::card), totalPages)
    }

    suspend fun detail(id: String): Detail {
        val item = fetch(listOf("ac" to "detail", "ids" to id)).optJSONArray("list")
            .objects().firstOrNull { it.text("vod_id") == id } ?: throw DaoYingException("找不到该影片")
        return Detail(
            item.text("vod_name").ifBlank { "影片详情" },
            HtmlCompat.fromHtml(item.text("vod_content"), HtmlCompat.FROM_HTML_MODE_LEGACY).toString().trim(),
            parseCmsLines(item.text("vod_play_from"), item.text("vod_play_url")).map { line ->
                line.copy(episodes = line.episodes.map { episode ->
                    if (episode.address.startsWith("/") || episode.address.startsWith("./"))
                        episode.copy(address = source.url.resolve(episode.address)?.toString() ?: episode.address)
                    else episode
                })
            },
            artwork(item), item.text("vod_year"), item.text("type_name"), item.text("vod_actor"), item.text("vod_director")
        )
    }

    private fun card(item: JSONObject): Card? {
        val id = item.text("vod_id")
        val title = item.text("vod_name")
        if (id.isBlank() || title.isBlank()) return null
        return Card(id, title, artwork(item), note = item.text("vod_remarks"), sourceId = source.id,
            sourceName = source.name, year = item.text("vod_year"), group = item.text("type_name"))
    }

    private fun artwork(item: JSONObject): String? = item.text("vod_pic").ifBlank { item.text("vod_pic_thumb") }
        .takeIf(String::isNotBlank)?.let { source.url.resolve(it)?.toString() }

    private suspend fun fetch(params: List<Pair<String, String>>): JSONObject {
        val url = cmsEndpoint(source.url, params)
        val request = Request.Builder().url(url).header("Accept", "application/json")
            .header("Referer", source.url.newBuilder().encodedPath("/").query(null).build().toString()).build()
        return runRequest(http, request) { response ->
            val result = try {
                JSONObject(boundedBytes(response, 4_000_000).toString(Charsets.UTF_8).trimStart('\uFEFF'))
            } catch (_: JSONException) {
                throw DaoYingException("视频源没有返回有效的 CMS JSON")
            }
            if (result.optInt("code") != 1) throw DaoYingException("视频源返回了错误")
            result
        }
    }

    companion object {
        fun playback(episode: Episode): HttpUrl {
            val url = TvNetwork.parseAddress(episode.address) ?: throw DaoYingException("没有可播放的直链")
            val path = url.encodedPath.lowercase()
            if (path.endsWith(".html") || path.endsWith(".htm")) {
                throw DaoYingException("此线路返回网页，不是可播放的视频直链")
            }
            return url
        }
    }
}

internal fun cmsPageCount(pageCount: Int, total: Long, limit: Int, fallbackPageSize: Int?): Int? {
    if (pageCount > 0) return pageCount
    val pageSize = limit.takeIf { it > 0 } ?: fallbackPageSize?.takeIf { it > 0 } ?: return null
    if (total <= 0) return null
    return ((total - 1) / pageSize + 1).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}

internal fun cmsEndpoint(source: HttpUrl, params: List<Pair<String, String>>): HttpUrl {
    val path = source.encodedPath.trimEnd('/')
    return source.newBuilder().encodedPath(when {
        path.endsWith("/provide/vod") -> path
        else -> path + "/api.php/provide/vod"
    }).apply { params.forEach { (name, value) -> setQueryParameter(name, value) } }.build()
}

internal fun parseCmsLines(names: String, urls: String): List<Line> {
    val separator = "$" + "$" + "$"
    val labels = names.split(separator)
    return urls.split(separator).mapIndexedNotNull { index, line ->
        val episodes = line.split('#').filter(String::isNotBlank).mapIndexedNotNull { ordinal, raw ->
            val split = raw.indexOf('$')
            val address = raw.substring(split + 1).trim()
            val title = (if (split < 0) "" else raw.substring(0, split)).trim()
            if (address.isEmpty()) null else Episode(title.ifBlank { "第${ordinal + 1}集" }, address, title.isNotBlank())
        }
        if (episodes.isEmpty()) null else Line(labels.getOrNull(index).orEmpty().trim().ifBlank { "线路${index + 1}" }, episodes)
    }
}
