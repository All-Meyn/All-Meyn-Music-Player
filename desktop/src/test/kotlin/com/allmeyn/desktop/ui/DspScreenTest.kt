package com.allmeyn.desktop.ui

import com.allmeyn.desktop.engine.DspStore
import com.allmeyn.player.dsp.DspParams
import com.allmeyn.player.dsp.DspProcessor
import kotlin.test.Test
import kotlin.test.assertEquals

class DspScreenTest {
    // The chain runs in a fixed order (user's choice); an order saved when it was draggable is ignored.
    @Test fun savedOrderIsIgnoredTheChainIsFixed() {
        val read = DspStore.parseOrder("IMPACT,BASS,UNKNOWN,COMPANDER")
        assertEquals(listOf(DspProcessor.IMPACT, DspProcessor.BASS, DspProcessor.COMPANDER), read)
        val fixed = listOf(DspProcessor.VOCAL, DspProcessor.BASS, DspProcessor.IMPACT, DspProcessor.COMPANDER)
        assertEquals(fixed, DspParams().copy(order = read).sanitized().order)
        assertEquals(fixed, DspParams.CHAIN)
    }
}
