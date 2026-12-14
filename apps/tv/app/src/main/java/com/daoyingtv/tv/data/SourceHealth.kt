package com.daoyingtv.tv.data

import okhttp3.HttpUrl

internal sealed interface SourceHealth {
    object Queued : SourceHealth
    object Checking : SourceHealth
    object Unreachable : SourceHealth
    data class Reachable(val latencyMs: Long) : SourceHealth
}

data class SourceScanProgress(val completed: Int, val total: Int)

internal data class SourceProbe(val url: HttpUrl, val health: SourceHealth)

internal fun Map<String, SourceProbe>.measuredLatency(source: TvSource): Long? =
    (get(source.id)?.takeIf { it.url == source.url }?.health as? SourceHealth.Reachable)?.latencyMs

internal fun List<TvSource>.sortedByLatency(probes: Map<String, SourceProbe>): List<TvSource> =
    sortedBy { probes.measuredLatency(it) ?: Long.MAX_VALUE }
