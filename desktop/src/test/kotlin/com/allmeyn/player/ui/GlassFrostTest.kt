package com.allmeyn.player.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class GlassFrostTest {
    @Test fun scaleGoesThroughTheStandardLook() {
        assertEquals(3f, GlassFrost.scale(0, 3f, 12f, 28f))
        assertEquals(12f, GlassFrost.scale(GlassFrost.DEFAULT, 3f, 12f, 28f))
        assertEquals(28f, GlassFrost.scale(100, 3f, 12f, 28f))
    }

    @Test fun labels() {
        assertEquals("Clearest", GlassFrost.label(0))
        assertEquals("Standard", GlassFrost.label(35))
        assertEquals("55 %", GlassFrost.label(55))
        assertEquals("Frosted", GlassFrost.label(100))
    }
}
