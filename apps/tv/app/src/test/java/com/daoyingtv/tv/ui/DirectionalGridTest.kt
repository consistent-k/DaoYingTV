package com.daoyingtv.tv.ui

import org.junit.Assert.*
import org.junit.Test

class DirectionalGridTest {
    @Test
    fun sameColumnAcrossFullRows() {
        assertEquals(8, verticalGridNeighbor(20, 5, 3, 1))
        assertEquals(3, verticalGridNeighbor(20, 5, 8, -1))
    }

    @Test
    fun clampsFinalPartialRowWithoutJumpingToSidebar() {
        assertEquals(12, verticalGridNeighbor(13, 5, 9, 1))
        assertEquals(7, verticalGridNeighbor(13, 5, 12, -1))
    }

    @Test
    fun topBottomAndInvalidCoordinatesHaveNoGridNeighbor() {
        assertNull(verticalGridNeighbor(13, 5, 0, -1))
        assertNull(verticalGridNeighbor(13, 5, 12, 1))
        assertNull(verticalGridNeighbor(0, 5, 0, 1))
        assertNull(verticalGridNeighbor(3, 0, 0, 1))
    }
}
