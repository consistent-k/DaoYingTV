package com.daoyingtv.tv

import android.app.Application
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.daoyingtv.tv.data.Card
import com.daoyingtv.tv.data.Category
import com.daoyingtv.tv.data.Detail
import com.daoyingtv.tv.data.DeviceLibrary
import com.daoyingtv.tv.data.DiscoverFilter
import com.daoyingtv.tv.data.DiscoverHome
import com.daoyingtv.tv.data.Episode
import com.daoyingtv.tv.data.FavoriteRecord
import com.daoyingtv.tv.data.HistoryEntry
import com.daoyingtv.tv.data.Line
import com.daoyingtv.tv.data.Profile
import com.daoyingtv.tv.data.Shelf
import com.daoyingtv.tv.data.SeasonInfo
import com.daoyingtv.tv.data.ServiceAuthRequired
import com.daoyingtv.tv.data.ServiceSession
import com.daoyingtv.tv.data.SitePasswordRejected
import com.daoyingtv.tv.data.SourceImport
import com.daoyingtv.tv.data.SourceHealth
import com.daoyingtv.tv.data.SourceProbe
import com.daoyingtv.tv.data.SourceScanProgress
import com.daoyingtv.tv.data.SourceSubscription
import com.daoyingtv.tv.data.SourceTransfer
import com.daoyingtv.tv.data.ProgressKeys
import com.daoyingtv.tv.data.TmdbDetail
import com.daoyingtv.tv.data.TMDB_VARIETY_CATEGORY
import com.daoyingtv.tv.data.VarietyCatalog
import com.daoyingtv.tv.data.TvNetwork
import com.daoyingtv.tv.data.TvPlaybackRates
import com.daoyingtv.tv.data.TvSource
import com.daoyingtv.tv.data.CmsClient
import com.daoyingtv.tv.data.CmsSearchSession
import com.daoyingtv.tv.data.matchLocalCms
import com.daoyingtv.tv.data.measuredLatency
import com.daoyingtv.tv.data.sortedByLatency
import com.daoyingtv.tv.data.DaoYingApi
import com.daoyingtv.tv.data.DaoYingException
import com.daoyingtv.tv.data.WatchStatus
import com.daoyingtv.tv.data.searchLocalCms
import com.daoyingtv.tv.data.recordTvSearch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl

enum class Screen { Home, Cms, Discover, Search, Favorites, History, Setup, Detail, Playback }
enum class SearchMode { Cms, Tmdb }

data class CatalogState(
    val categories: List<Category> = emptyList(),
    val category: String? = null,
    val cards: List<Card> = emptyList(),
    val page: Int = 1,
    val lastPage: Int? = null,
    val query: String = "",
    val feedback: String = "",
    val groups: Map<String, List<Card>> = emptyMap()
) {
    val hasNext: Boolean get() = lastPage?.let { page < it } ?: false
}

internal data class PlaybackSession(
    val title: String, val url: HttpUrl, val key: ProgressKeys?, val positionMs: Long, val record: HistoryEntry, val libraryKey: String
)

private data class Place(
    val screen: Screen,
    val card: Card? = null,
    val focusKey: String? = null,
    val episode: HistoryEntry? = null,
    val tmdbSeed: Card? = null,
    val requestedEpisode: Int? = null
)

class TvModel(application: Application) : AndroidViewModel(application) {
    private val library = DeviceLibrary(application)
    private val sessions = ServiceSession(application)
    private var serviceToken: String? = null
        private set
    var needsServicePassword by mutableStateOf(false)
        private set
    private val historyTrail = ArrayDeque<Place>()
    private var place by mutableStateOf(Place(Screen.Home))
    private val rememberedFocus = mutableMapOf<Screen, String>()
    private var server by mutableStateOf<HttpUrl?>(null)
    private val libraryKey = library.stableLibraryKey
    private var connectionJob: Job? = null
    private var started = false
    private var startupHomeEligible = true
    var connecting by mutableStateOf(false)
        private set
    var serviceError by mutableStateOf<String?>(null)
        private set
    var aiSummaryEnabled by mutableStateOf<Boolean?>(null)
        private set
    val aiSummary get() = connected && aiSummaryEnabled != false
    private var task: Job? = null
    private var cmsSearchSession: CmsSearchSession? = null
    private var previousCmsSearch: CmsSearchSession? = null
    private var searchPageRestorePending = false
    var failedSearchSources by mutableStateOf(emptyList<TvSource>())
        private set

    val screen: Screen get() = place.screen
    val card: Card? get() = place.card
    val focusKey: String? get() = place.focusKey
    val navigationScreen: Screen get() = if (screen == Screen.Detail)
        historyTrail.lastOrNull { it.screen != Screen.Detail }?.screen ?: Screen.Home else screen

    fun rememberFocus(key: String) {
        if (screen != Screen.Detail && screen != Screen.Playback) rememberedFocus[screen] = key
        if (screen == Screen.Search && key.startsWith("Search|")) {
            (cmsSearchSession ?: previousCmsSearch)?.lockOrder()
            searchPageRestorePending = false
        }
        if (place.focusKey == key) place = place.copy(focusKey = null)
    }

    fun restoreFocus(key: String) { place = place.copy(focusKey = key) }
    val connected: Boolean get() = server != null
    internal val savedServiceAddress: String get() = library.server

    var serverInput by mutableStateOf(library.server)
        private set
    var sources by mutableStateOf(library.sources())
        private set
    var sourceId by mutableStateOf(library.selected)
        private set
    val enabledSources get() = sources.filter { it.enabled }
    val activeSource get() = enabledSources.firstOrNull { it.id == sourceId } ?: enabledSources.firstOrNull()
    private var sourceHealth by mutableStateOf<Map<String, SourceProbe>>(emptyMap())
    var sourceScanProgress by mutableStateOf<SourceScanProgress?>(null)
        private set
    val checkingSources: Boolean get() = sourceScanProgress != null
    val canSortSourcesByLatency: Boolean get() = !checkingSources && sources.any { sourceHealth.measuredLatency(it) != null }

    internal fun sourceHealthFor(source: TvSource): SourceHealth? =
        sourceHealth[source.id]?.takeIf { it.url == source.url }?.health
    var subscriptions by mutableStateOf(library.subscriptions())
        private set
    var sourceFeedback by mutableStateOf<String?>(null)
        private set
    private var scanJob: Job? = null
    var dark by mutableStateOf(library.dark)
        private set
    var autoplay by mutableStateOf(library.autoplay)
        private set
    var autoNext by mutableStateOf(library.autoNext)
        private set
    var rate by mutableStateOf(library.rate)
        private set
    var tmdb by mutableStateOf(false)
        private set
    var recommendations by mutableStateOf(emptyList<Card>())
        private set
    private var recommendationJob: Job? = null
    private var recommendationKey: List<String> = emptyList()
    var discoverHome by mutableStateOf<DiscoverHome?>(null)
        private set
    var domesticShelves by mutableStateOf(emptyList<Shelf>())
        private set
    private var domesticJob: Job? = null
    private var domesticLoaded = false
    var homeCms by mutableStateOf(emptyList<Card>())
        private set
    var homeCmsBusy by mutableStateOf(false)
        private set
    var homeCmsError by mutableStateOf(false)
        private set
    private var homeCmsJob: Job? = null
    private var homeCmsSource: TvSource? = null
    var cms by mutableStateOf(CatalogState())
        private set
    private var varietyCatalog: VarietyCatalog? = null
    var discovery by mutableStateOf(CatalogState())
        private set
    var discoveryType by mutableStateOf("movie")
        private set
    var discoveryFilter by mutableStateOf(DiscoverFilter())
        private set
    var searchMode by mutableStateOf(SearchMode.Cms)
        private set
    var searchSourceId by mutableStateOf<String?>(null)
        private set
    var search by mutableStateOf(CatalogState())
        private set
    var searchHistory by mutableStateOf(library.searchHistory)
        private set
    var favorites by mutableStateOf(library.favorites(libraryKey))
        private set
    var history by mutableStateOf(library.history(libraryKey))
        private set
    var details by mutableStateOf<Detail?>(null)
        private set
    var tmdbDetails by mutableStateOf<TmdbDetail?>(null)
        private set
    var matches by mutableStateOf(emptyList<Card>())
        private set
    var matchBusy by mutableStateOf(false)
        private set
    var matchError by mutableStateOf<String?>(null)
        private set
    private var matchJob: Job? = null
    var season by mutableStateOf<Int?>(null)
        private set
    var seasonInfo by mutableStateOf<SeasonInfo?>(null)
        private set
    var seasonInfoError by mutableStateOf(false)
        private set
    var seasonInfoBusy by mutableStateOf(false)
        private set
    var requestedEpisode by mutableStateOf<Int?>(null)
        private set
    private var seasonJob: Job? = null
    var lineIndex by mutableStateOf(0)
        private set
    var selection by mutableStateOf<Selection?>(null)
        private set
    internal var playback by mutableStateOf<PlaybackSession?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun start(debugServer: String?, debugSource: String?) {
        if (started) return
        started = true
        if (BuildConfig.DEBUG && debugServer != null) serverInput = debugServer
        if (BuildConfig.DEBUG && debugSource != null) {
            TvNetwork.parseAddress(debugSource)?.let { url ->
                if (sources.none { it.url == url }) sources = sources + library.createSource("测试片源", url)
                sourceId = sources.first { it.url == url }.id
            }
        }
        refresh()
        if (serverInput.isNotBlank()) connect(serverInput, openHome = true)
    }

    fun settings() = navigate(Screen.Setup)

    fun changeTheme(value: Boolean) {
        dark = value
        library.dark = value
    }

    fun changeAutoplay(value: Boolean) {
        autoplay = value
        library.autoplay = value
    }

    fun changeAutoNext(value: Boolean) {
        autoNext = value
        library.autoNext = value
    }

    fun changeRate(value: Float) {
        if (value !in TvPlaybackRates) return
        rate = value
        library.rate = value
    }

    fun connect(address: String, password: String? = null, openHome: Boolean = false) {
        val target = address.trim()
        val url = TvNetwork.parseAddress(target)
        if (url == null || url.query != null) {
            serviceError = "请填写有效的服务地址"
            return
        }
        if (target != serverInput) needsServicePassword = false
        serverInput = target
        connectionJob?.cancel()
        serviceError = null
        connecting = true
        connectionJob = viewModelScope.launch {
            try {
                val saved = if (password == null) sessions.read(url.toString()) else null
                val token = if (password != null) DaoYingApi(Profile(url)).authenticate(password) else saved
                val config = DaoYingApi(Profile(url, serviceToken = token)).verify()
                if (token != null) sessions.save(url.toString(), token) else sessions.clear()
                resetServiceFeatures()
                serviceToken = token
                needsServicePassword = false
                server = url
                tmdb = config.tmdb
                if (tmdb) {
                    homeCmsJob?.cancel()
                    homeCmsBusy = false
                } else if (screen == Screen.Home) refreshHomeCms()
                aiSummaryEnabled = config.ai
                persistProfile()
                if (tmdb && screen == Screen.Home) { refreshDomestic(); load { loadHome() } }
                else if (openHome && startupHomeEligible && tmdb && screen == Screen.Cms) home()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is ServiceAuthRequired || e is SitePasswordRejected) {
                    needsServicePassword = true
                    if (server == null || server == url) {
                        sessions.clear()
                        resetServiceFeatures()
                    }
                }
                serviceError = if (e is DaoYingException) e.message else "无法连接倒映TV 服务，请检查地址和网络。"
            } finally {
                if (isActive) connecting = false
            }
        }
    }

    fun disconnectService() {
        connectionJob?.cancel()
        connecting = false
        sessions.clear()
        resetServiceFeatures()
        needsServicePassword = false
        serviceError = null
        serverInput = ""
        persistProfile()
    }

    private fun resetServiceFeatures() {
        if (screen == Screen.Home) cancelTask()
        server = null
        serviceToken = null
        tmdb = false
        aiSummaryEnabled = null
        if (searchMode == SearchMode.Tmdb) {
            if (screen == Screen.Search) cancelTask()
            searchMode = SearchMode.Cms
            search = CatalogState()
        }
        discoverHome = null
        domesticJob?.cancel()
        domesticShelves = emptyList()
        domesticLoaded = false
        discovery = CatalogState()
        varietyCatalog = null
        recommendations = emptyList()
        recommendationKey = emptyList()
        recommendationJob?.cancel()
        summaryCache.clear()
        if (screen == Screen.Discover || screen == Screen.Detail && card?.kind != "cms") home()
        if (screen == Screen.Home) refreshHomeCms()
    }

    fun saveSource(id: String?, name: String, address: String): Boolean {
        val url = TvNetwork.parseAddress(address)
        if (url == null) {
            error = "请填写有效的 CMS 视频源地址"
            return false
        }
        val sameAddress = sources.firstOrNull { it.url == url }
        if (id != null && sameAddress != null && sameAddress.id != id) {
            error = "该视频源已存在"
            return false
        }
        val existing = if (id != null) sources.firstOrNull { it.id == id } else sameAddress
        if (existing?.subscriptionId != null) { error = "订阅来源请通过刷新订阅更新"; return false }
        val source = existing?.takeIf { it.url == url }?.copy(name = name.trim().ifBlank { url.host }) ?: library.createSource(name.trim(), url)
        sources = if (existing == null) sources + source else sources.map { if (it.id == existing.id) source else it }
        if (searchSourceId == existing?.id && existing?.id != source.id) searchSourceId = null
        if (source.enabled && (activeSource == null || sourceId == existing?.id)) pickSource(source.id) else persistProfile()
        error = null
        return true
    }

    fun removeSource(id: String) {
        sources = sources.filterNot { it.id == id }
        if (searchSourceId == id) searchSourceId = null
        if (sourceId == id) pickSource(enabledSources.firstOrNull()?.id.orEmpty()) else persistProfile()
        search = CatalogState()
    }

    fun toggleSource(id: String) {
        val target = sources.firstOrNull { it.id == id } ?: return
        sources = sources.map { if (it.id == id) it.copy(enabled = !it.enabled) else it }
        if (target.enabled && searchSourceId == id) searchSourceId = null
        search = CatalogState()
        if (target.enabled && sourceId == id || sourceId.isBlank()) pickSource(enabledSources.firstOrNull()?.id.orEmpty())
        else persistProfile()
    }

    fun moveSource(id: String, delta: Int) {
        val i = sources.indexOfFirst { it.id == id }
        if (i < 0 || i + delta !in sources.indices) return
        sources = sources.toMutableList().apply { add(i + delta, removeAt(i)) }
        persistProfile()
    }

    fun sortSourcesByLatency() {
        if (!canSortSourcesByLatency) return
        val current = activeSource?.id
        sources = sources.sortedByLatency(sourceHealth)
        if (current != null) sourceId = current
        persistProfile()
        sourceFeedback = "已按接口延迟排序"
    }

    fun cancelSourceScan() {
        scanJob?.cancel()
        scanJob = null
        sourceScanProgress = null
        sourceHealth = sourceHealth.filterValues { it.health != SourceHealth.Queued && it.health != SourceHealth.Checking }
    }

    fun checkSources(one: TvSource? = null) {
        if (checkingSources) return
        val targets = one?.let(::listOf) ?: enabledSources
        if (targets.isEmpty()) return
        sourceScanProgress = SourceScanProgress(completed = 0, total = targets.size)
        sourceHealth = sourceHealth + targets.associate { it.id to SourceProbe(it.url, SourceHealth.Queued) }
        val scanStart = android.os.SystemClock.elapsedRealtime()
        scanJob = viewModelScope.launch {
            try {
                coroutineScope {
                    val limit = Semaphore(6)
                    targets.map { source ->
                        async {
                            limit.withPermit {
                                sourceHealth = sourceHealth + (source.id to SourceProbe(source.url, SourceHealth.Checking))
                                val start = android.os.SystemClock.elapsedRealtime()
                                val status = try {
                                    withTimeoutOrNull(10_000) {
                                        cmsClient(source).categories()
                                        SourceHealth.Reachable(android.os.SystemClock.elapsedRealtime() - start)
                                    } ?: SourceHealth.Unreachable
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    SourceHealth.Unreachable
                                }
                                sourceHealth = sourceHealth + (source.id to SourceProbe(source.url, status))
                                sourceScanProgress = sourceScanProgress?.let { it.copy(completed = it.completed + 1) }
                            }
                        }
                    }.awaitAll()
                }
                val reachable = targets.count { sourceHealth.measuredLatency(it) != null }
                val duration = android.os.SystemClock.elapsedRealtime() - scanStart
                probe("source scan complete total=${targets.size} reachable=$reachable elapsedMs=$duration")
            } finally {
                // A cancelled run must not overwrite a new scan or its results.
                if (isActive) sourceScanProgress = null
            }
        }
    }

    fun showSourceFeedback(message: String) { sourceFeedback = message }

    fun importSourceJson(raw: String) {
        try {
            mergeSourceJson(raw)
        } catch (e: DaoYingException) { sourceFeedback = e.message }
    }

    internal fun mergeSourceJson(raw: String) {
        val count = mergeSources(SourceTransfer.parse(raw))
        sourceFeedback = "已合并 " + count + " 个本地源，已保存到电视。"
    }

    fun importSourceUrl(address: String) {
        val url = TvNetwork.parseAddress(address) ?: run { sourceFeedback = "请输入有效的 JSON 地址"; return }
        fetchSourceList(url) {
            val count = mergeSources(it)
            sourceFeedback = "已合并 " + count + " 个本地源"
        }
    }

    fun exportSources(): String = SourceTransfer.export(sources.filter { it.subscriptionId == null })

    fun subscribe(name: String, address: String) {
        val url = TvNetwork.parseAddress(address) ?: run { sourceFeedback = "请输入有效的订阅地址"; return }
        val saved = subscriptions.firstOrNull { SourceTransfer.sameAddress(it.url, url) }
        val row = saved ?: SourceSubscription(java.util.UUID.randomUUID().toString(), url, name.trim().ifBlank { url.host }, 0)
        refreshSubscription(row)
    }

    fun refreshSubscription(row: SourceSubscription) {
        fetchSourceList(row.url) { entries ->
            val refreshed = row.copy(updatedAt = System.currentTimeMillis())
            val count = mergeSources(entries, row.id)
            subscriptions = subscriptions.filterNot { it.id == row.id } + refreshed
            library.saveSubscriptions(subscriptions)
            sourceFeedback = "订阅已同步 · " + count + " 个源"
        }
    }

    fun removeSubscription(id: String) {
        cancelTask()
        sources = sources.filterNot { it.subscriptionId == id }
        subscriptions = subscriptions.filterNot { it.id == id }
        library.saveSubscriptions(subscriptions)
        normalizeSources()
        sourceFeedback = "已移除订阅，其他来源不变"
    }

    private fun fetchSourceList(url: HttpUrl, complete: (List<SourceImport>) -> Unit) {
        sourceFeedback = "正在加载清单…"
        load {
            try { complete(SourceTransfer.parse(TvNetwork.loadSourceList(url))) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { sourceFeedback = if (e is DaoYingException) e.message else "无法读取来源清单，请检查地址" }
        }
    }

    private fun mergeSources(entries: List<SourceImport>, subscriptionId: String? = null): Int {
        val next = SourceTransfer.merge(sources, entries, subscriptionId)
        sources = next.first
        normalizeSources()
        return next.second
    }

    private fun normalizeSources() {
        if (enabledSources.none { it.id == sourceId }) sourceId = enabledSources.firstOrNull()?.id.orEmpty()
        if (enabledSources.none { it.id == searchSourceId }) searchSourceId = null
        cms = CatalogState()
        search = CatalogState()
        previousCmsSearch = null
        failedSearchSources = emptyList()
        homeCmsSource = null
        homeCmsJob?.cancel()
        homeCms = emptyList()
        homeCmsBusy = false
        homeCmsError = false
        rememberedFocus.remove(Screen.Cms)
        if (screen == Screen.Home) refreshHomeCms()
        persistProfile()
    }

    fun pickSource(id: String) {
        if (id.isNotEmpty() && enabledSources.none { it.id == id }) return
        startupHomeEligible = false
        sourceId = id
        cms = CatalogState()
        persistProfile()
        homeCmsSource = null
        homeCmsJob?.cancel()
        homeCms = emptyList()
        homeCmsBusy = false
        homeCmsError = false
        rememberedFocus.remove(Screen.Cms)
        if (screen == Screen.Cms) refresh()
        if (screen == Screen.Home) refreshHomeCms()
    }

    fun home() {
        if (screen == Screen.Home) return
        navigate(Screen.Home)
    }

    fun navigate(target: Screen, originKey: String? = null) {
        startupHomeEligible = false
        val actual = if (target == Screen.Discover && !tmdb) Screen.Cms else target
        if (screen == actual) return
        if (originKey != null) place = place.copy(focusKey = originKey)
        val entry = rememberedFocus[actual] ?: "entry".takeIf { originKey != null && !originKey.startsWith("nav:") }
        enter(Place(actual, focusKey = entry), rememberOrigin = originKey != null)
        ensurePageLoaded()
    }

    private fun ensurePageLoaded() {
        when (screen) {
            Screen.Home -> {
                refreshHomeCms()
                if (tmdb && discoverHome == null) refresh() else refreshRecommendations()
                if (tmdb && !domesticLoaded) refreshDomestic()
            }
            Screen.Cms -> if (cms.categories.isEmpty() && cms.cards.isEmpty()) refresh()
            Screen.Discover -> if (discovery.cards.isEmpty()) selectDiscovery(discoveryType, discovery.category)
            else -> Unit
        }
    }

    fun refresh() {
        if (screen == Screen.Home) {
            refreshHomeCms(force = true)
            if (tmdb) {
                refreshDomestic(force = true)
                load { loadHome() }
            }
        } else load { loadHome() }
    }

    fun refreshHomeCms(force: Boolean = false) {
        if (tmdb) return
        val source = activeSource
        if (source == null) {
            homeCmsJob?.cancel()
            homeCmsSource = null
            homeCms = emptyList()
            homeCmsBusy = false
            homeCmsError = false
            return
        }
        if (!force && source == homeCmsSource && (homeCms.isNotEmpty() || homeCmsBusy)) return
        if (source != homeCmsSource) homeCms = emptyList()
        homeCmsJob?.cancel()
        homeCmsSource = source
        homeCmsBusy = true
        homeCmsError = false
        homeCmsJob = viewModelScope.launch {
            try {
                val result = cmsClient(source).catalog(null, "", 1)
                if (homeCmsSource == source) homeCms = result.items.take(20)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (homeCmsSource == source) homeCmsError = true }
            finally { if (isActive && homeCmsSource == source) homeCmsBusy = false }
        }
    }

    private fun refreshDomestic(force: Boolean = false) {
        val client = api()?.takeIf { tmdb } ?: return
        if (!force && (domesticLoaded || domesticJob?.isActive == true)) return
        domesticJob?.cancel()
        domesticJob = viewModelScope.launch {
            try {
                domesticShelves = client.domesticShelves()
                domesticLoaded = domesticShelves.isNotEmpty()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* Other home sections stay usable. */ }
        }
    }

    private suspend fun loadHome() {
        when (screen) {
            Screen.Home -> if (tmdb) {
                discoverHome = api()?.discoverHome()
                refreshRecommendations()
            }
            Screen.Cms -> {
                val source = activeSource ?: return
                val client = cmsClient(source)
                val categories = client.categories()
                val data = client.catalog(null, "", 1)
                cms = CatalogState(categories = categories, cards = data.items, lastPage = data.totalPages)
                probe("CMS catalog loaded")
            }
            else -> Unit
        }
    }

    private fun refreshRecommendations() {
        val client = api() ?: return
        val seeds = (favorites.map { it.card } + history.mapNotNull { it.tmdb })
            .filter { it.kind == "tv" || it.kind == "movie" }.distinctBy(Card::key).take(3)
        val key = seeds.map(Card::key)
        if (key == recommendationKey) return
        recommendationKey = key
        recommendationJob?.cancel()
        recommendations = emptyList()
        if (seeds.isEmpty()) return
        recommendationJob = viewModelScope.launch {
            val all = coroutineScope {
                seeds.map { seed -> async {
                    try { client.recommended(seed) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { emptyList<Card>() }
                } }.awaitAll()
            }
            recommendations = all.flatten().filter { it.key !in key }.distinctBy(Card::key).take(12)
        }
    }

    fun browse(category: String?) {
        val source = activeSource ?: return
        startupHomeEligible = false
        val client = cmsClient(source)
        load {
            val result = client.catalog(category, "", 1)
            cms = cms.copy(category = category, cards = result.items, page = 1, lastPage = result.totalPages)
            place = place.copy(focusKey = null)
        }
    }

    fun selectDiscovery(type: String, genre: String? = null, filter: DiscoverFilter = discoveryFilter) {
        val client = api() ?: return
        val refreshGenres = type != discoveryType || discovery.categories.isEmpty()
        discoveryType = type
        discoveryFilter = filter
        val catalog = if (type == "tv" && genre == TMDB_VARIETY_CATEGORY) VarietyCatalog(filter) else null
        load {
            val genres = if (refreshGenres) {
                val remote = client.genres(type)
                if (type == "tv") listOf(Category(TMDB_VARIETY_CATEGORY, "综艺")) + remote else remote
            } else discovery.categories
            val page = if (catalog != null) client.tmdbVarietyPage(catalog, 1) else client.tmdbPage(type, genre, "", 1, filter)
            varietyCatalog = catalog
            discovery = CatalogState(genres, genre, page.items, 1, page.totalPages)
            place = place.copy(focusKey = null)
        }
    }

    fun changeSearchMode(mode: SearchMode) {
        if (mode == SearchMode.Tmdb && !tmdb || mode == searchMode) return
        cancelTask()
        searchMode = mode
        search = CatalogState()
        previousCmsSearch = null
        failedSearchSources = emptyList()
        rememberedFocus.remove(Screen.Search)
    }

    fun scopeSearch(id: String?) {
        searchSourceId = id
        if (search.query.isNotBlank()) search(search.query)
    }

    fun submitSearch(query: String) {
        updateSearchHistory(recordTvSearch(searchHistory, query))
        search(query)
    }

    fun deleteSearchRecord(query: String) = updateSearchHistory(searchHistory.filterNot { it == query })

    fun clearSearchHistory() = updateSearchHistory(emptyList())

    private fun updateSearchHistory(records: List<String>) {
        if (records == searchHistory) return
        searchHistory = records
        library.searchHistory = records
    }

    fun search(query: String, page: Int = 1, pageDirection: Int = 0) {
        val value = query.trim()
        cancelTask()
        previousCmsSearch = null
        failedSearchSources = emptyList()
        searchPageRestorePending = pageDirection != 0
        rememberedFocus.remove(Screen.Search)
        if (value.isBlank()) {
            search = CatalogState()
            return
        }
        val targets = enabledSources.filter { searchSourceId == null || it.id == searchSourceId }
        val mode = searchMode
        search = CatalogState(query = value, page = page)
        place = place.copy(focusKey = null)
        load {
            if (mode == SearchMode.Tmdb) {
                val client = api() ?: return@load
                val result = client.tmdbPage("movie", null, value, page)
                search = CatalogState(cards = result.items, page = page, lastPage = result.totalPages, query = value,
                    feedback = "找到 " + result.items.size + " 部作品")
                if (searchPageRestorePending) focusCatalogPage(search.cards, Screen.Search, pageDirection)
            } else {
                if (targets.isEmpty()) throw DaoYingException("请先在设置中添加视频源")
                val session = CmsSearchSession(value, page, targets)
                previousCmsSearch = session
                runCmsSearch(session, targets)
                if (searchPageRestorePending) focusCatalogPage(search.cards, Screen.Search, pageDirection)
                if (session.succeeded == 0) throw DaoYingException("全部 " + session.total + " 个视频源请求失败，请检查连接或更换来源")
            }
        }
    }

    private suspend fun runCmsSearch(session: CmsSearchSession, targets: List<TvSource>, retry: Boolean = false) {
        cmsSearchSession = session
        val activeLabel = if (retry) "重试中" else "搜索中"
        publishCmsSearch(session, activeLabel)
        searchLocalCms(targets) { target -> cmsClient(target).catalog(null, session.query, session.page) }.collect { result ->
            session.accept(result)
            publishCmsSearch(session, activeLabel)
        }
        cmsSearchSession = null
        publishCmsSearch(session, if (retry) "失败源重试完成" else "搜索完成")
    }

    fun retryFailedSources(sourceId: String? = null) {
        if (screen != Screen.Search || busy || searchMode != SearchMode.Cms) return
        val session = previousCmsSearch ?: return
        val targets = session.failedSources.filter { old ->
            (sourceId == null || old.id == sourceId) && enabledSources.any { it.id == old.id && it.url == old.url }
        }
        if (targets.isEmpty()) return
        session.lockOrder()
        session.retry(targets)
        load { runCmsSearch(session, targets, retry = true) }
    }

    private fun publishCmsSearch(session: CmsSearchSession, status: String) {
        val groups = session.groups()
        failedSearchSources = session.failedSources
        search = CatalogState(cards = groups.map { it.card }, page = session.page, lastPage = session.lastPage, query = session.query,
            feedback = "$status · 已处理 ${session.completed}/${session.total} 个源 · 成功 ${session.succeeded} · 失败 ${session.failed} · ${groups.size} 部作品 / ${session.itemCount} 条来源结果",
            groups = groups.filter { it.items.size > 1 }.associate { it.card.key to it.items })
    }

    fun cancelSearch() {
        if (screen != Screen.Search || !busy) return
        val wasCms = cmsSearchSession != null
        cancelTask()
        if (!wasCms) search = search.copy(feedback = "搜索已取消")
    }

    private fun focusCatalogPage(cards: List<Card>, target: Screen, direction: Int) {
        val first = if (direction > 0) cards.firstOrNull() else cards.lastOrNull()
        place = place.copy(focusKey = first?.let { target.name + "|" + it.key } ?: "entry")
    }

    fun page(delta: Int) {
        if (busy) return
        val current = when (screen) { Screen.Search -> search; Screen.Discover -> discovery; else -> cms }
        val target = current.page + delta
        if (target < 1 || delta > 0 && !current.hasNext) return
        startupHomeEligible = false
        if (screen == Screen.Search) { search(current.query, target, delta); return }
        val forDiscover = screen == Screen.Discover
        val browseSource = activeSource
        load {
            val result = if (forDiscover) {
                val client = api() ?: return@load
                if (current.category == TMDB_VARIETY_CATEGORY) {
                    val catalog = varietyCatalog ?: return@load
                    client.tmdbVarietyPage(catalog, target)
                } else client.tmdbPage(discoveryType, current.category, "", target, discoveryFilter)
            } else {
                val source = browseSource ?: return@load
                cmsClient(source).catalog(current.category, "", target)
            }
            val state = current.copy(cards = result.items, page = target, lastPage = result.totalPages)
            if (forDiscover) discovery = state else cms = state
            focusCatalogPage(state.cards, if (forDiscover) Screen.Discover else Screen.Cms, delta)
        }
    }

    fun open(item: Card, resume: HistoryEntry? = null, originKey: String = item.key) {
        val previousTmdb = card?.takeIf { screen == Screen.Detail && it.kind != "cms" }
        val episodeToFind = if (previousTmdb?.kind == "tv" && item.kind == "cms") requestedEpisode else null
        place = place.copy(focusKey = originKey)
        enter(Place(Screen.Detail, item, episode = resume, tmdbSeed = resume?.tmdb ?: previousTmdb, requestedEpisode = episodeToFind), rememberOrigin = true)
        fetchDetail()
    }

    fun fetchDetail() {
        val item = card ?: return
        details = null
        tmdbDetails = null
        matchJob?.cancel()
        matchBusy = false
        matches = emptyList()
        matchError = null
        season = null
        seasonInfo = null
        seasonInfoError = false
        seasonInfoBusy = false
        requestedEpisode = place.requestedEpisode
        selection = null
        lineIndex = 0
        if (item.kind != "cms") {
            val client = api()?.takeIf { tmdb }
            if (client == null) {
                error = "请在设置中连接启用了 TMDB 的倒映TV 服务"
                return
            }
            load {
                val result = client.tmdbDetail(item)
                tmdbDetails = result
                season = if (result.card.kind == "tv") result.seasons.firstOrNull { it.number > 0 }?.number ?: 1 else null
                startMatching(result.card)
            }
        } else {
            val source = enabledSources.firstOrNull { it.id == item.sourceId }
            if (source == null) { error = "该视频源已移除或停用，可前往设置检查"; return }
            val client = cmsClient(source)
            load {
                details = client.detail(item.id)
                lineIndex = preferredLineIndex(details?.lines.orEmpty())
                applyResume()
                applyRequestedEpisode()
                probe("CMS detail loaded")
            }
        }
    }

    private fun applyResume() {
        val previous = place.episode ?: return
        val lines = details?.lines ?: return
        val line = lines.withIndex().filter { it.value.name == previous.line }.singleOrNull() ?: return
        val episode = line.value.episodes.withIndex().filter { it.value.name == previous.episode }.singleOrNull() ?: return
        lineIndex = line.index
        selection = Selection(line.index, episode.index)
    }

    private fun applyRequestedEpisode() {
        val number = requestedEpisode ?: return
        val lines = details?.lines ?: return
        val pattern = Regex("(?i)^(?:第\\s*0*" + number + "\\s*[集话話]|(?:ep(?:isode)?\\s*)?0*" + number + ")$")
        val candidates = lines.mapIndexedNotNull { index, line ->
            val found = line.episodes.withIndex().filter { pattern.matches(it.value.name.trim()) }.singleOrNull() ?: return@mapIndexedNotNull null
            Selection(index, found.index)
        }
        val preferred = candidates.firstOrNull { candidate ->
            knownDirectVideo(lines[candidate.lineIndex].episodes[candidate.episodeIndex])
        } ?: candidates.firstOrNull() ?: return
        lineIndex = preferred.lineIndex
        selection = preferred
    }

    fun findEpisode(number: Int) {
        requestedEpisode = number
        place = place.copy(requestedEpisode = number)
    }

    fun fetchSeason() {
        val item = tmdbDetails?.card?.takeIf { it.kind == "tv" } ?: return
        val number = season ?: return
        val client = api() ?: return
        seasonJob?.cancel()
        seasonInfo = null
        seasonInfoError = false
        seasonInfoBusy = true
        seasonJob = viewModelScope.launch {
            try {
                seasonInfo = client.tmdbSeason(item, number)
                seasonInfoBusy = false
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { seasonInfoBusy = false; seasonInfoError = true }
        }
    }

    fun changeSeason(number: Int) {
        season = number
        requestedEpisode = null
        place = place.copy(requestedEpisode = null)
        val item = tmdbDetails?.card ?: return
        startMatching(item)
        fetchSeason()
    }

    private fun startMatching(item: Card) {
        matchJob?.cancel()
        matches = emptyList()
        matchError = null
        matchBusy = false
        val targets = enabledSources
        if (targets.isEmpty()) return
        val requestedSeason = season
        matchBusy = true
        matchJob = viewModelScope.launch {
            try {
                matchLocalCms(item, targets, requestedSeason, ::cmsClient).collect { matches = it }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                matchError = if (matches.isEmpty()) "播放源匹配失败，可到搜索中心找播放源"
                    else "部分源未完成匹配，已找到的源可以使用"
            } finally {
                if (isActive) matchBusy = false
            }
        }
    }

    fun chooseLine(index: Int) {
        cancelTask()
        lineIndex = index
        selection = null
    }

    fun resumePosition(line: Line, episode: Episode): Long = historyKey(line, episode)?.let(library::position) ?: 0L

    private val summaryCache = linkedMapOf<Triple<String, String, String>, String>()

    suspend fun summarize(detail: Detail, onText: (String) -> Unit) {
        val endpoint = server ?: throw DaoYingException("请先连接服务")
        if (aiSummaryEnabled == false) throw DaoYingException("请在倒映TV 服务端开启 AI 总结")
        val key = Triple(endpoint.toString(), card?.key.orEmpty(), detail.synopsis)
        summaryCache[key]?.let { onText(it); return }
        var result = ""
        DaoYingApi(serviceProfile(endpoint)).summarize(detail).collect {
            result = it
            onText(it)
        }
        if (summaryCache.size >= 12) summaryCache.remove(summaryCache.keys.first())
        summaryCache[key] = result
    }

    fun canStepEpisode(delta: Int): Boolean {
        val selected = selection ?: return false
        return details?.lines?.getOrNull(selected.lineIndex)?.episodes?.getOrNull(selected.episodeIndex + delta) != null
    }

    fun stepEpisode(delta: Int) {
        val selected = selection ?: return
        if (busy || !canStepEpisode(delta)) return
        play(selected.episodeIndex + delta)
    }

    internal fun playbackLineOptions(): List<PlaybackLineOption> = selection?.let { selected ->
        com.daoyingtv.tv.playbackLineOptions(details?.lines.orEmpty(), selected)
    } ?: emptyList()

    internal fun switchPlaybackLine(target: Selection) {
        if (screen != Screen.Playback || busy || playbackLineOptions().none { !it.selected && it.selection == target }) return
        lineIndex = target.lineIndex
        play(target.episodeIndex)
    }

    fun play(index: Int) {
        val item = card ?: return
        val detail = details ?: return
        val line = detail.lines.getOrNull(lineIndex) ?: return
        val episode = line.episodes.getOrNull(index) ?: return
        val key = historyKey(line, episode)
        load {
            val address = CmsClient.playback(episode)
            selection = Selection(lineIndex, index)
            playback = PlaybackSession(detail.title + " · " + episode.name, address, key,
                key?.let(library::position) ?: 0L, HistoryEntry(item.copy(poster = detail.poster ?: item.poster), line.name, episode.name, 0, 0, place.tmdbSeed), libraryKey)
            place = place.copy(screen = Screen.Playback)
        }
    }

    internal fun storeProgress(session: PlaybackSession, positionMs: Long, durationMs: Long, finished: Boolean) {
        val key = session.key ?: return
        if (!finished && positionMs < 2_000L) return
        val position = if (finished || durationMs > 0 && durationMs - positionMs < 1_500L) 0L else positionMs
        library.savePosition(key, position)
        val entry = session.record.copy(positionMs = position, durationMs = durationMs)
        val next = listOf(entry) + history.filterNot { it.card.key == entry.card.key }
        library.saveHistory(session.libraryKey, next)
        history = next.take(80)
    }

    fun favorite(): Boolean = card?.let { item -> favorites.any { it.card.key == item.key } } ?: false

    fun toggleFavorite() {
        val item = card ?: return
        val key = libraryKey
        val formatted = if (item.kind == "cms") item.copy(poster = details?.poster ?: item.poster) else tmdbDetails?.card ?: item
        val now = System.currentTimeMillis()
        favorites = if (favorite()) favorites.filterNot { it.card.key == item.key }
        else (listOf(FavoriteRecord(formatted, WatchStatus.Planned, now, now)) + favorites).take(150)
        library.saveFavorites(key, favorites)
    }

    fun removeFavorites(keys: Set<String>) {
        val endpoint = libraryKey
        favorites = favorites.filterNot { it.card.key in keys }
        library.saveFavorites(endpoint, favorites)
    }

    fun changeWatchStatus(keys: Set<String>, status: WatchStatus) {
        val endpoint = libraryKey
        val now = System.currentTimeMillis()
        favorites = favorites.map {
            if (it.card.key in keys) it.copy(status = status, changedAt = now) else it
        }
        library.saveFavorites(endpoint, favorites)
    }

    fun removeWatchRecord(card: Card) {
        val endpoint = libraryKey
        library.forgetHistory(endpoint, card)
        history = history.filterNot { it.card.key == card.key }
        library.saveHistory(endpoint, history)
    }

    fun clearWatchRecords() {
        val endpoint = libraryKey
        library.forgetHistory(endpoint)
        history = emptyList()
        library.saveHistory(endpoint, history)
    }

    fun back(): Boolean {
        if (screen == Screen.Playback) {
            playback = null
            place = place.copy(screen = Screen.Detail, focusKey = "episode")
            return true
        }
        val previous = historyTrail.removeLastOrNull()
        if (previous != null) {
            cancelTask()
            place = previous
            if (screen == Screen.Detail) fetchDetail()
            else ensurePageLoaded()
            return true
        }
        if (screen != Screen.Home) {
            home()
            return true
        }
        return false
    }

    private fun enter(next: Place, rememberOrigin: Boolean) {
        startupHomeEligible = false
        cancelTask()
        if (rememberOrigin) historyTrail.addLast(place) else historyTrail.clear()
        place = next
    }

    private fun cancelTask() {
        searchPageRestorePending = false
        task?.cancel()
        cmsSearchSession?.let { publishCmsSearch(it, "搜索已取消") }
        cmsSearchSession = null
        seasonJob?.cancel()
        matchJob?.cancel()
        seasonInfoBusy = false
        busy = false
        matchBusy = false
        error = null
    }

    private fun serviceProfile(endpoint: HttpUrl, attemptedToken: String? = serviceToken): Profile {
        return Profile(endpoint, attemptedToken) {
            viewModelScope.launch {
                if (server == endpoint && serviceToken == attemptedToken) {
                    sessions.clear()
                    resetServiceFeatures()
                    if (serverInput == endpoint.toString()) needsServicePassword = true
                    serviceError = "会话已过期，请在设置中重新验证。"
                }
            }
        }
    }

    private fun api() = server?.let { DaoYingApi(serviceProfile(it)) }

    private fun cmsClient(source: TvSource) = CmsClient(source, getApplication<Application>().resources)

    private fun persistProfile() = library.saveProfile(server?.toString() ?: library.server.takeIf { serverInput.isNotBlank() }.orEmpty(), sources, sourceId)

    private fun historyKey(line: Line, episode: Episode): ProgressKeys? {
        val item = card ?: return null
        val source = sources.firstOrNull { it.id == item.sourceId } ?: return null
        if (details?.lines?.count { it.name == line.name } != 1 || line.episodes.count { it.name == episode.name } != 1) return null
        return ProgressKeys(libraryKey, source.id, item.id, source.url.toString(), line.name, episode.name)
    }

    private fun load(block: suspend () -> Unit) {
        task?.cancel()
        error = null
        busy = true
        task = viewModelScope.launch {
            try {
                block()
                busy = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = when (e) {
                    is DaoYingException -> e.message
                    is java.net.SocketTimeoutException -> "请求超时，请检查地址和网络"
                    is javax.net.ssl.SSLException -> "无法建立安全连接，请检查目标地址和证书"
                    else -> "请求失败，请检查网络后重试"
                }
                busy = false
            }
        }
    }
}

internal fun probe(message: String) {
    if (BuildConfig.DEBUG) Log.i("DaoYingTV", message)
}
