package com.daoyingtv.tv

import com.daoyingtv.tv.ui.verticalGridNeighbor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DetailNavigationTest {
    @Test fun verticalMovesKeepColumnWhenPossible() {
        assertEquals(8, verticalGridNeighbor(20, 5, 3, 1))
        assertEquals(3, verticalGridNeighbor(20, 5, 8, -1))
    }

    @Test fun incompleteLastRowClampsToRealEpisode() {
        assertEquals(16, verticalGridNeighbor(17, 5, 14, 1))
        assertEquals(11, verticalGridNeighbor(17, 5, 16, -1))
        assertEquals(15, verticalGridNeighbor(17, 5, 10, 1))
    }

    @Test fun verticalBoundaryLeavesGridForAdjacentSectionOrPager() {
        assertNull(verticalGridNeighbor(17, 5, 4, -1))
        assertNull(verticalGridNeighbor(17, 5, 15, 1))
        assertNull(verticalGridNeighbor(1, 5, 0, 1))
        assertNull(verticalGridNeighbor(0, 5, 0, 1))
        assertNull(verticalGridNeighbor(20, 0, 0, 1))
    }
}
