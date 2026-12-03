package com.allmeyn.player.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SplitLayoutTest {
    // Open Fold (inner screen, either way round) and tablets split; phones never do.
    @Test fun whoGetsTheSplit() {
        assertTrue(WindowSize(841.dp, 701.dp).splits)   // open Fold
        assertTrue(WindowSize(701.dp, 841.dp).splits)   // open Fold turned
        assertTrue(WindowSize(1280.dp, 800.dp).splits)  // tablet
        assertFalse(WindowSize(411.dp, 891.dp).splits)  // phone / closed Fold
        assertFalse(WindowSize(891.dp, 411.dp).splits)  // phone turned sideways (short)
        assertFalse(WindowSize(599.dp, 900.dp).splits)
    }
}
