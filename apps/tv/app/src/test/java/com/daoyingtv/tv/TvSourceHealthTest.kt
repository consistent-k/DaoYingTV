package com.daoyingtv.tv

import com.daoyingtv.tv.data.SourceHealth
import com.daoyingtv.tv.data.SourceProbe
import com.daoyingtv.tv.data.TvSource
import com.daoyingtv.tv.data.sortedByLatency
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Test

class TvSourceHealthTest {
    @Test fun ranksMeasuredSourcesAndKeepsUnrankedSourcesInTheirOriginalOrder() {
        fun source(id: String) = TvSource(id, id, "https://example.com/$id".toHttpUrl())
        val untested = source("untested")
        val slow = source("slow")
        val unreachable = source("unreachable")
        val fast = source("fast")
        val tied = source("tied")
        val changed = source("changed")
        val checking = source("checking")
        val queued = source("queued")
        val probes = mapOf(
            slow.id to SourceProbe(slow.url, SourceHealth.Reachable(2000)),
            unreachable.id to SourceProbe(unreachable.url, SourceHealth.Unreachable),
            fast.id to SourceProbe(fast.url, SourceHealth.Reachable(200)),
            tied.id to SourceProbe(tied.url, SourceHealth.Reachable(200)),
            changed.id to SourceProbe("https://example.com/old".toHttpUrl(), SourceHealth.Reachable(10)),
            checking.id to SourceProbe(checking.url, SourceHealth.Checking),
            queued.id to SourceProbe(queued.url, SourceHealth.Queued)
        )
        assertEquals(listOf(fast, tied, slow, untested, unreachable, changed, checking, queued),
            listOf(untested, slow, unreachable, fast, tied, changed, checking, queued).sortedByLatency(probes))
    }
}
