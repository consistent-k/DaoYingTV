package com.daoyingtv.tv.playback

import com.daoyingtv.tv.playback.PlaybackControl.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackFocusTest {
    @Test
    fun horizontalNavigationStaysInLogicalRowAndSkipsDisabledControls() {
        val rows = PlaybackFocusRows(listOf(Next, Rate, Lines), listOf(Rewind, Play, Forward, Return), true)
        assertNull(rows.links(Next, Rate, Play).left)
        assertEquals(Rate, rows.links(Next, Rate, Play).right)
        assertNull(rows.links(Lines, Rate, Play).right)
        assertEquals(Return, rows.links(Forward, Rate, Play).right)
        assertNull(rows.links(Return, Rate, Play).right)
    }

    @Test
    fun timelineMovesBetweenRememberedControlsAndDoesNotLeaveOnSeek() {
        val rows = PlaybackFocusRows(listOf(Previous, Next, Rate, Lines), listOf(Rewind, Play, Forward, Return), true)
        assertEquals(Timeline, rows.links(Lines, Lines, Forward).down)
        assertEquals(Timeline, rows.links(Forward, Lines, Forward).up)
        assertEquals(PlaybackFocusLinks(up = Lines, down = Forward), rows.links(Timeline, Lines, Forward))
        assertNull(rows.links(Rate, Rate, Play).up)
        assertNull(rows.links(Return, Rate, Return).down)
    }

    @Test
    fun unavailableTimelineAndRemovedOptionsUseValidFallbacks() {
        val rows = PlaybackFocusRows(listOf(Rate), listOf(Return), false)
        assertEquals(Return, rows.links(Rate, Lines, Play).down)
        assertEquals(Rate, rows.links(Return, Lines, Play).up)
        assertEquals(Return, rows.restore(Play))
        assertEquals(Return, rows.restore(Timeline))
        assertEquals(Rate, rows.restore(Rate))
        assertEquals(PlaybackFocusLinks(), rows.links(Timeline, Rate, Return))
    }

    @Test
    fun errorStateRetainsExplicitRetryAndReturnNavigation() {
        val rows = PlaybackFocusRows(listOf(Rate, Lines, Retry), listOf(Play, Return), false)
        assertEquals(Play, rows.links(Retry, Retry, Rewind).down)
        assertEquals(Return, rows.links(Play, Lines, Play).right)
        assertEquals(Play, rows.restore(Rewind))
    }
}
