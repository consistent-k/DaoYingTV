package com.daoyingtv.tv.data

import com.daoyingtv.tv.BuildConfig
import com.daoyingtv.tv.TvModel
import org.json.JSONArray
import org.json.JSONObject

/** The phone page uses the same settings mutations and storage as the remote control. */
internal fun TvModel.phoneSettingsSnapshot(): JSONObject = JSONObject()
    .put("sources", JSONArray(sources.map { source ->
        val health = sourceHealthFor(source)
        JSONObject().put("id", source.id).put("name", source.name).put("host", source.url.host)
            .put("enabled", source.enabled).put("selected", source.id == activeSource?.id)
            .put("subscribed", source.subscriptionId != null)
            .put("health", when (health) {
                SourceHealth.Queued -> "排队中"
                SourceHealth.Checking -> "检测中"
                SourceHealth.Unreachable -> "不可达"
                is SourceHealth.Reachable -> "可达 · ${health.latencyMs} ms"
                null -> ""
            })
    }))
    .put("subscriptions", JSONArray(subscriptions.map {
        JSONObject().put("id", it.id).put("name", it.name).put("host", it.url.host)
    }))
    .put("sourceFeedback", sourceFeedback.orEmpty())
    .put("sourceBusy", busy)
    .put("scan", sourceScanProgress?.let { JSONObject().put("completed", it.completed).put("total", it.total) } ?: JSONObject.NULL)
    .put("canSort", canSortSourcesByLatency)
    .put("service", JSONObject().put("address", TvNetwork.parseAddress(serverInput)?.newBuilder()?.query(null)?.build()?.toString().orEmpty())
        .put("savedAddress", TvNetwork.parseAddress(savedServiceAddress)?.newBuilder()?.query(null)?.build()?.toString().orEmpty())
        .put("connected", connected).put("connecting", connecting).put("needsPassword", needsServicePassword)
        .put("error", serviceError.orEmpty()).put("tmdb", tmdb).put("ai", aiSummaryEnabled ?: JSONObject.NULL))
    .put("playback", JSONObject().put("autoplay", autoplay).put("autoNext", autoNext).put("rate", rate))
    .put("appearance", JSONObject().put("dark", dark))
    .put("about", JSONObject().put("version", BuildConfig.VERSION_NAME).put("repository", PROJECT_REPOSITORY))

internal fun TvModel.applyPhoneSettings(action: JSONObject): JSONObject {
    fun invalid(message: String): Nothing = throw DaoYingException(message)
    fun address(key: String = "address"): String {
        val value = action.getString(key).trim()
        if (value.length > 4096 || TvNetwork.parseAddress(value) == null) invalid("请输入有效的 HTTP 或 HTTPS 地址")
        return value
    }
    fun source() = sources.firstOrNull { it.id == action.getString("id") } ?: invalid("该视频源不存在")
    fun subscription() = subscriptions.firstOrNull { it.id == action.getString("id") } ?: invalid("该订阅不存在")
    when (action.getString("action")) {
        "saveSource" -> {
            val id = action.optString("id")
            val current = if (id.isBlank()) null else source()
            val url = if (current != null && action.optString("address").isBlank()) current.url.toString() else address()
            if (!saveSource(current?.id, action.optString("name").take(96), url)) invalid(error ?: "未能保存视频源")
        }
        "removeSource" -> {
            val current = source()
            if (current.subscriptionId != null) invalid("请在订阅处管理这个源")
            removeSource(current.id)
        }
        "moveSource" -> {
            val direction = action.getInt("direction")
            if (direction !in setOf(-1, 1)) invalid("无效的移动方向")
            moveSource(source().id, direction)
        }
        "toggleSource" -> toggleSource(source().id)
        "selectSource" -> {
            val current = source()
            if (!current.enabled) invalid("请先启用视频源")
            pickSource(current.id)
        }
        "scanSources" -> checkSources()
        "scanSource" -> checkSources(source())
        "cancelScan" -> cancelSourceScan()
        "sortSources" -> sortSourcesByLatency()
        "importJson" -> mergeSourceJson(action.getString("json"))
        "importUrl" -> importSourceUrl(address())
        "subscribe" -> subscribe(action.optString("name").take(96), address())
        "refreshSubscription" -> refreshSubscription(subscription())
        "removeSubscription" -> removeSubscription(subscription().id)
        "connect" -> connect(address())
        "login" -> {
            val target = address()
            val password = action.getString("password")
            if (!canSubmitPhonePassword(target, serverInput, needsServicePassword, connecting))
                invalid("请先连接这个服务，并等待电视提示需要密码")
            if (password.isEmpty() || password.length > 256) invalid("请输入有效的站点密码")
            connect(target, password)
        }
        "disconnect" -> disconnectService()
        "playback" -> {
            val speed = action.getDouble("rate").toFloat()
            if (speed !in TvPlaybackRates) invalid("无效的播放倍速")
            val autoplay = action.getBoolean("autoplay")
            val autoNext = action.getBoolean("autoNext")
            changeAutoplay(autoplay)
            changeAutoNext(autoNext)
            changeRate(speed)
        }
        "appearance" -> changeTheme(action.getBoolean("dark"))
        else -> invalid("不支持这个设置操作")
    }
    return phoneSettingsSnapshot()
}


internal fun canSubmitPhonePassword(target: String, challenged: String, needsPassword: Boolean, connecting: Boolean): Boolean {
    if (!needsPassword || connecting) return false
    val url = TvNetwork.parseAddress(target) ?: return false
    return url.query == null && url == TvNetwork.parseAddress(challenged)
}
