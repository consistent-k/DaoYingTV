package com.daoyingtv.tv.data

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dispatcher
import okhttp3.Protocol
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class Profile(
    val server: HttpUrl,
    val serviceToken: String? = null,
    val onAuthRequired: (() -> Unit)? = null
)
data class TvSource(
    val id: String, val name: String, val url: HttpUrl, val enabled: Boolean = true, val subscriptionId: String? = null
)
data class Availability(val tmdb: Boolean, val ai: Boolean?) {
    companion object {
        internal fun fromFlags(tmdbEnabled: Boolean, tmdbHasToken: Boolean, aiEnabled: Any?): Availability =
            Availability(tmdbEnabled && tmdbHasToken, aiEnabled as? Boolean)
    }
}
data class Category(val id: String, val name: String)
data class Card(
    val id: String,
    val title: String,
    val poster: String? = null,
    val note: String = "",
    val backdrop: String? = null,
    val overview: String = "",
    val kind: String = "cms",
    val sourceId: String = "",
    val sourceName: String = "",
    val year: String = "",
    val group: String = "",
    val score: Double = 0.0,
    val original: String = ""
) {
    val key: String get() = kind + ":" + sourceId + ":" + id
}

data class Shelf(val name: String, val cards: List<Card>)
data class DiscoverHome(val featured: List<Card>, val shelves: List<Shelf>)
data class DiscoverFilter(
    val year: String? = null, val country: String? = null, val rating: String? = null, val sort: String = "popular"
)

data class Season(val number: Int, val title: String)
data class EpisodeInfo(
    val number: Int, val name: String, val synopsis: String, val airDate: String, val runtime: Int, val still: String?
)
data class SeasonInfo(val synopsis: String, val episodes: List<EpisodeInfo>)

data class Credit(val name: String, val role: String, val image: String?)
data class TmdbDetail(
    val card: Card, val genres: List<String>, val runtime: Int, val tagline: String,
    val seasons: List<Season>, val cast: List<Credit>, val related: List<Card>
)
data class Page(val items: List<Card>, val totalPages: Int?)
data class Episode(val name: String, val address: String, val hasExplicitName: Boolean = true)
data class Line(val name: String, val episodes: List<Episode>)
data class Detail(val title: String, val synopsis: String, val lines: List<Line>, val poster: String?, val year: String, val genre: String, val actors: String, val director: String)

open class DaoYingException(message: String) : IOException(message)
class ServiceAuthRequired : DaoYingException("请输入站点访问密码")
class SitePasswordRejected : DaoYingException("访问密码不正确")

// Only requests to the configured DaoYingTV API report password/session errors.
private data class TvServiceRequest(val onAuthRequired: (() -> Unit)?)

internal fun isTvRequestAllowed(url: HttpUrl): Boolean =
    url.username.isEmpty() && url.password.isEmpty()

internal fun shouldRetryArtwork(error: IOException): Boolean =
    generateSequence(error as Throwable) { it.cause }.none { it is DaoYingException || it is SSLException || it is UnknownHostException }

internal object TvNetwork {
    fun parseAddress(value: String): HttpUrl? =
        value.trim().toHttpUrlOrNull()?.takeIf { isTvRequestAllowed(it) && it.fragment == null }

    private fun requireAllowed(request: Request) {
        if (!isTvRequestAllowed(request.url)) throw DaoYingException("地址不能内嵌账号或密码。")
    }

    // Inspect the first request and follow-ups, including redirect destinations.
    private val clientBuilder = OkHttpClient.Builder()
        .addNetworkInterceptor { chain ->
            requireAllowed(chain.request())
            chain.proceed(chain.request())
        }
        .addInterceptor { chain ->
            requireAllowed(chain.request())
            chain.proceed(chain.request())
        }
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)

    private val baseClient = clientBuilder.build()

    // Never follow redirects with a site password or a bearer token.
    val summaryClient = baseClient.newBuilder().followRedirects(false)
        .readTimeout(65, TimeUnit.SECONDS).callTimeout(70, TimeUnit.SECONDS).build()
    val apiClient = baseClient.newBuilder().followRedirects(false).callTimeout(20, TimeUnit.SECONDS).build()

    internal val sourceListClient = baseClient.newBuilder().callTimeout(20, TimeUnit.SECONDS).build()

    private class MediaClients(val playback: OkHttpClient) {
        val cms = playback.newBuilder().callTimeout(20, TimeUnit.SECONDS).build()
        // Image bursts should not compete with CMS or video playback for request slots.
        val artwork = playback.newBuilder().dispatcher(Dispatcher().apply {
            maxRequests = 8
            maxRequestsPerHost = 4
        }).callTimeout(15, TimeUnit.SECONDS).build()
        val artworkFallback = artwork.newBuilder().protocols(listOf(Protocol.HTTP_1_1)).build()
    }

    fun cmsClient(resources: Resources): OkHttpClient = mediaClients(resources).cms

    private val systemMedia = MediaClients(baseClient)
    private var legacyMedia: MediaClients? = null

    @Synchronized
    private fun mediaClients(resources: Resources): MediaClients {
        if (!usesLegacyTls(Build.VERSION.SDK_INT)) return systemMedia
        return legacyMedia ?: MediaClients(
            baseClient.newBuilder().withTlsTrust(
                SupplementalServerTrust(trustManager(null), bundledRootTrustManager(resources))
            )
        ).also { legacyMedia = it }
    }

    fun playbackClient(resources: Resources): OkHttpClient = mediaClients(resources).playback

    suspend fun loadSourceList(address: HttpUrl): String =
        runRequest(sourceListClient, Request.Builder().url(address).header("Accept", "application/json").build()) { response ->
            boundedBytes(response, MAX_SOURCE_BYTES).toString(Charsets.UTF_8)
        }

    suspend fun loadPoster(resources: Resources, address: String, maxDimension: Int = 512): Bitmap? {
        val url = parseAddress(address) ?: return null
        val request = Request.Builder().url(url).build()
        val clients = mediaClients(resources)
        suspend fun fetch(client: OkHttpClient): Bitmap? = runRequest(client, request) { response ->
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            val bytes = boundedBytes(response, 2_000_000)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            if (options.outWidth <= 0 || options.outHeight <= 0) return@runRequest null
            if (options.outWidth > 8192 || options.outHeight > 8192) return@runRequest null
            options.inJustDecodeBounds = false
            while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize.coerceAtLeast(1) > maxDimension) {
                options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        }
        return try { fetch(clients.artwork) }
        catch (e: IOException) {
            // One bounded retry for transport failures, with HTTP/1.1 if HTTP/2 was reset.
            // Never retry certificate failures or relax hostname/trust validation.
            if (!shouldRetryArtwork(e)) throw e
            delay(250)
            fetch(clients.artworkFallback)
        }
    }
}

internal fun boundedBytes(response: Response, maximum: Long): ByteArray {
    val source = response.body?.source() ?: throw DaoYingException("服务返回空内容")
    if (source.request(maximum + 1)) throw DaoYingException("服务返回内容太大")
    return source.readByteArray()
}

internal suspend fun <T> runRequest(
    client: OkHttpClient,
    request: Request,
    acceptNotFound: Boolean = false,
    read: (Response) -> T
): T =
    suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    response.use {
                        if (!it.isSuccessful && !(acceptNotFound && it.code == 404)) {
                            val service = request.tag(TvServiceRequest::class.java)
                            if (service != null && it.code == 401) {
                                if (it.header("X-DaoYingTV-Auth-Required") == "1") {
                                    service.onAuthRequired?.invoke()
                                    throw ServiceAuthRequired()
                                }
                                if (request.url.pathSegments.takeLast(2) == listOf("auth", "login")) throw SitePasswordRejected()
                            }
                            if (service != null && it.code == 429) throw DaoYingException("尝试次数过多，请稍后再试")
                            throw DaoYingException("服务请求失败（HTTP " + it.code + "）")
                        }
                        val result = read(it)
                        if (continuation.isActive) continuation.resume(result)
                    }
                } catch (e: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }
            }
        })
    }

class DaoYingApi(private val profile: Profile) {
    suspend fun authenticate(password: String): String {
        val request = JSONObject().put("client", "tv").put("password", password)
        val token = get("auth/login", json = request).optString("token")
        if (token.isBlank() || token.length > 2048) throw DaoYingException("服务未返回有效令牌")
        return token
    }

    suspend fun verify(): Availability {
        val config = get("config")
        val tmdb = config.optJSONObject("tmdb")
        if (tmdb?.has("enabled") != true) throw DaoYingException("该地址没有返回有效的服务配置")
        return Availability.fromFlags(tmdb.optBoolean("enabled"), tmdb.optBoolean("hasToken", true),
            config.optJSONObject("ai")?.opt("enabled"))
    }

    suspend fun discoverHome(): DiscoverHome {
        val data = success(get("tmdb/home")).optJSONObject("data") ?: throw DaoYingException("片库没有返回内容")
        val shelves = listOf(
            "popularMovies" to "热门电影", "popularTvShows" to "热门剧集", "nowPlaying" to "正在上映",
            "upcoming" to "即将上映", "topRatedMovies" to "高分电影", "topRatedTv" to "高分剧集"
        ).mapNotNull { (key, title) ->
            data.optJSONArray(key).objects().mapNotNull { it.tmdbCard() }.takeIf { it.isNotEmpty() }?.let { Shelf(title, it) }
        }
        val featured = data.optJSONArray("trending").objects().mapNotNull { it.tmdbCard() }.filter { it.backdrop != null }
        return DiscoverHome(featured.ifEmpty { shelves.flatMap(Shelf::cards).filter { it.backdrop != null } }.distinctBy(Card::key).take(10), shelves)
    }

    suspend fun genres(mediaType: String): List<Category> =
        success(get("tmdb/discover/genres", params = listOf("mediaType" to mediaType))).items().mapNotNull {
            if (it.text("id").isBlank() || it.text("name").isBlank()) null else Category(it.text("id"), it.text("name"))
        }

    // Optional shelves use the already deployed discovery API instead of requiring a new server.
    suspend fun domesticShelves(): List<Shelf> {
        val today = domesticToday()
        val filter = domesticFilter(today)
        return loadDomesticShelves(today) { genre ->
            rankedTmdbPage(genre?.toString(), 1, filter).entries
        }
    }

    suspend fun tmdbPage(mediaType: String, genre: String?, query: String, page: Int, filter: DiscoverFilter = DiscoverFilter()): Page {
        if (mediaType == "tv" && genre == TMDB_VARIETY_CATEGORY && query.isBlank()) {
            return loadVarietyPage(page, filter.sort) { id, target -> rankedTmdbPage(id.toString(), target, filter) }
        }
        val data = tmdbPageData(mediaType, genre, query, page, filter) ?: return Page(emptyList(), null)
        return Page(data.optJSONArray("results").objects().mapNotNull { it.tmdbCard() }, data.optInt("totalPages").takeIf { it > 0 })
    }

    private suspend fun rankedTmdbPage(genre: String?, page: Int, filter: DiscoverFilter): RankedTmdbPage {
        val data = tmdbPageData("tv", genre, "", page, filter)
        val entries = data?.optJSONArray("results").objects().mapNotNull { item ->
            val card = item.tmdbCard() ?: return@mapNotNull null
            val genres = item.optJSONArray("genreIds")
            DomesticTmdbEntry(card, if (genres == null) emptySet() else
                (0 until genres.length()).map { genres.optInt(it) }.filter { it > 0 }.toSet(),
                item.optDouble("popularity", 0.0), item.text("releaseDate"))
        }
        return RankedTmdbPage(entries, data?.optInt("totalPages")?.takeIf { it > 0 })
    }

    private suspend fun tmdbPageData(mediaType: String, genre: String?, query: String, page: Int, filter: DiscoverFilter): JSONObject? {
        val params = if (query.isNotBlank()) listOf("query" to query) else
            listOf("mediaType" to mediaType, "sort" to filter.sort) + listOfNotNull(
                genre?.let { "genre" to it }, filter.year?.let { "year" to it },
                filter.country?.let { "country" to it }, filter.rating?.let { "rating" to it }
            )
        val path = if (query.isNotBlank()) "tmdb/search" else "tmdb/discover"
        return success(get(path, params = params + ("page" to page.toString()))).optJSONObject("data")
    }

    suspend fun tmdbDetail(card: Card): TmdbDetail {
        val data = success(get("tmdb/detail", params = listOf("id" to card.id, "mediaType" to card.kind))).optJSONObject("data")
            ?: throw DaoYingException("找不到作品资料")
        val detail = data.optJSONObject("detail") ?: throw DaoYingException("找不到作品资料")
        return TmdbDetail(
            detail.tmdbCard() ?: card,
            detail.optJSONArray("genres").objects().mapNotNull { it.text("name").ifBlank { null } },
            detail.optInt("runtime"), detail.text("tagline"),
            detail.optJSONArray("seasons").objects().map { Season(it.optInt("seasonNumber"), it.text("name")) }.distinctBy(Season::number),
            data.optJSONObject("credits")?.optJSONArray("cast").objects().take(16).map {
                Credit(it.text("name"), it.text("character"), tmdbImage(it.text("profilePath"), "w185"))
            },
            (data.optJSONArray("recommendations").objects() + data.optJSONArray("similar").objects())
                .mapNotNull { it.tmdbCard() }.distinctBy(Card::key).take(24)
        )
    }

    suspend fun tmdbSeason(card: Card, number: Int): SeasonInfo {
        val data = success(get("tmdb/season", params = listOf("id" to card.id, "season" to number.toString())))
            .optJSONObject("data") ?: throw DaoYingException("本季资料加载失败")
        return SeasonInfo(data.text("overview"), data.optJSONArray("episodes").objects().map {
            EpisodeInfo(it.optInt("episodeNumber"), it.text("name"), it.text("overview"), it.text("airDate"),
                it.optInt("runtime"), tmdbImage(it.text("stillPath"), "w342"))
        }.filter { it.number > 0 }.distinctBy(EpisodeInfo::number))
    }

    suspend fun recommended(card: Card): List<Card> {
        val data = success(get("tmdb/detail", params = listOf("id" to card.id, "mediaType" to card.kind))).optJSONObject("data")
        return data?.optJSONArray("recommendations").objects().mapNotNull { it.tmdbCard() }
    }

    fun summarize(detail: Detail): Flow<String> = channelFlow {
        val payload = JSONObject().put("title", detail.title.take(200)).put("content", detail.synopsis.take(8000))
            .put("year", detail.year.take(40)).put("actor", detail.actors.take(400)).put("director", detail.director.take(400))
        val request = serviceRequest("ai/summarize")
            .header("Accept", "text/event-stream").post(payload.toString().toRequestBody("application/json".toMediaType())).build()
        runRequest(TvNetwork.summaryClient, request) { response ->
            if (response.header("Content-Type")?.substringBefore(';')?.trim()?.equals("text/event-stream", ignoreCase = true) != true) {
                throw DaoYingException("未收到有效的总结，请重试")
            }
            val source = response.body?.source() ?: throw DaoYingException("未收到总结")
            val summary = StringBuilder()
            val completed = source.readSseEvents(maxEventBytes = 16_384) { event, data ->
                when (event) {
                    "done" -> data.trim() == "[DONE]" && summary.isNotBlank()
                    "error" -> throw DaoYingException("暂时无法生成总结，请重试")
                    "chunk" -> {
                        val chunk = JSONArray("[" + data + "]").opt(0) as? String
                            ?: throw DaoYingException("总结响应格式无效")
                        summary.append(chunk)
                        if (summary.length > 32_768) throw DaoYingException("总结内容过长")
                        trySend(summary.toString())
                        false
                    }
                    else -> false
                }
            }
            if (!completed) throw DaoYingException("总结未完成，请重试")
            trySend(summary.toString().trim())
        }
    }.buffer(Channel.CONFLATED)

    private fun success(result: JSONObject): JSONObject {
        when (result.optInt("code", Int.MIN_VALUE)) {
            0 -> return result
            -1 -> throw DaoYingException("视频源未返回有效结果，请检查来源或切换线路")
            -2 -> throw DaoYingException("视频源服务暂不可用，请稍后再试")
            else -> throw DaoYingException("视频源返回了无法识别的响应")
        }
    }

    private suspend fun get(path: String, params: List<Pair<String, String>> = emptyList(), json: JSONObject? = null): JSONObject {
        val request = serviceRequest(path, params).header("Accept", "application/json").apply {
            if (json != null) post(json.toString().toRequestBody("application/json".toMediaType()))
        }.build()
        return runRequest(TvNetwork.apiClient, request) { response ->
            try {
                JSONObject(boundedBytes(response, 4_000_000).toString(Charsets.UTF_8))
            } catch (e: org.json.JSONException) {
                throw DaoYingException("服务未返回有效 JSON")
            }
        }
    }

    private fun serviceRequest(path: String, params: List<Pair<String, String>> = emptyList()) =
        Request.Builder().url(endpoint(path, params)).tag(TvServiceRequest::class.java, TvServiceRequest(profile.onAuthRequired))
            .apply {
                if (path != "auth/login" && path != "auth/status") {
                    profile.serviceToken?.let { header("Authorization", "Bearer " + it) }
                }
            }

    private fun endpoint(path: String, params: List<Pair<String, String>> = emptyList()): HttpUrl {
        val builder = profile.server.newBuilder()
        if (profile.server.encodedPath.endsWith("/")) builder.removePathSegment(profile.server.pathSegments.lastIndex)
        return builder.addPathSegments("api/daoyingtv/" + path).apply {
            params.forEach { (key, value) -> addQueryParameter(key, value) }
        }.build()
    }

}

internal fun JSONObject.text(key: String): String = if (isNull(key)) "" else optString(key).trim()
private fun JSONObject.items() = optJSONArray("data").objects()
internal fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

private fun JSONObject.tmdbCard(): Card? {
    val id = text("id")
    val type = text("mediaType")
    val title = text("title")
    if (id.toIntOrNull() == null || title.isBlank() || type !in listOf("movie", "tv")) return null
    return Card(id, title, tmdbImage(text("posterPath"), "w342"), backdrop = tmdbImage(text("backdropPath"), "w780"),
        overview = text("overview"), kind = type, year = text("releaseDate").take(4), score = optDouble("voteAverage", 0.0),
        original = text("originalTitle"))
}

private const val TMDB_ARTWORK_BASE_URL = "https://image.tmdb.org/t/p/"

private fun tmdbImage(path: String, size: String): String? {
    if (path.startsWith("/") && !path.startsWith("//")) return TMDB_ARTWORK_BASE_URL + size + path
    return TvNetwork.parseAddress(path)?.toString()
}
