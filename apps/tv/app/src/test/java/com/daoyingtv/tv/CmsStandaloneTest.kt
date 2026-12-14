package com.daoyingtv.tv

import com.daoyingtv.tv.data.Card
import com.daoyingtv.tv.data.cmsEndpoint
import com.daoyingtv.tv.data.cmsPageCount
import com.daoyingtv.tv.data.matchesCmsCard
import com.daoyingtv.tv.data.parseCmsLines
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class CmsStandaloneTest {
    @Test fun sourceBaseAndFullEndpointUseTheSameContract() {
        val base = cmsEndpoint("https://example.com/mirror/".toHttpUrl(), listOf("ac" to "detail", "wd" to "片名 A&B"))
        assertEquals("/mirror/api.php/provide/vod", base.encodedPath)
        assertEquals("片名 A&B", base.queryParameter("wd"))
        val full = cmsEndpoint("https://example.com/api.php/provide/vod/?lang=zh&ac=list".toHttpUrl(), listOf("ac" to "detail"))
        assertEquals("/api.php/provide/vod", full.encodedPath)
        assertEquals(listOf("detail"), full.queryParameterValues("ac"))
        assertEquals("zh", full.queryParameter("lang"))
    }

    @Test fun splitLinesAndEpisodesWithoutBreakingDollarInAddress() {
        val d = '$'
        val lines = parseCmsLines("主线${d}${d}${d}备用", "第1集${d}https://example.com/a?x=${d}a#https://example.com/b${d}${d}${d}正片${d}https://example.com/c")
        assertEquals(listOf("主线", "备用"), lines.map { it.name })
        assertEquals("https://example.com/a?x=${d}a", lines[0].episodes[0].address)
        assertEquals("第2集", lines[0].episodes[1].name)
    }

    @Test fun rejectsWrongYearAndSeason() {
        val series = Card("1", "样片", kind = "tv")
        assertTrue(matchesCmsCard(series, Card("2", "样片 第二季"), 2))
        assertFalse(matchesCmsCard(series, Card("3", "样片 S3"), 2))
        assertFalse(matchesCmsCard(series, Card("4", "样片"), 2))
        val movie = Card("5", "样片", kind = "movie", year = "2025")
        assertFalse(matchesCmsCard(movie, Card("6", "样片", year = "2018"), null))
    }

    @Test fun fallsBackToTotalsWhenPageCountIsMissing() {
        assertEquals(7, cmsPageCount(7, 50, 24, null))
        assertEquals(3, cmsPageCount(0, 50, 24, null))
        assertEquals(3, cmsPageCount(-1, 50, 0, 24))
        assertEquals(2, cmsPageCount(0, 48, 24, null))
        assertNull(cmsPageCount(0, 50, 0, null))
        assertNull(cmsPageCount(0, 0, 24, null))
    }

    @Test fun acceptsKnownEditionsButNotOtherTitlesOrSeasons() {
        val series = Card("1", "样片", kind = "tv")
        assertTrue(matchesCmsCard(series, Card("2", "样片 第二季（国语版） 1080P"), 2))
        assertFalse(matchesCmsCard(series, Card("3", "样片 第三季 国语"), 2))
        assertFalse(matchesCmsCard(series, Card("4", "样片外传 第二季 国语"), 2))
        assertFalse(matchesCmsCard(series, Card("5", "样片 第二季 国语预告"), 2))
        val movie = Card("6", "样片", kind = "movie", year = "2025")
        assertTrue(matchesCmsCard(movie, Card("7", "样片粤语", year = "2025"), null))
        assertFalse(matchesCmsCard(movie, Card("8", "样片粤语", year = "2018"), null))
    }
}
