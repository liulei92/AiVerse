package com.aiverse.core.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ModalDrawerScrimTest {
    @Test
    fun startDrawerScrimFollowsSheetOffset() {
        val width = 300f
        assertEquals(0f, modalDrawerScrimFraction(offset = -width, closedOffset = -width), 0.0001f)
        assertEquals(0.5f, modalDrawerScrimFraction(offset = -width / 2f, closedOffset = -width), 0.0001f)
        assertEquals(1f, modalDrawerScrimFraction(offset = 0f, closedOffset = -width), 0.0001f)
        assertEquals(1f, modalDrawerScrimFraction(offset = 30f, closedOffset = -width), 0.0001f)
        assertEquals(0f, modalDrawerScrimFraction(offset = -width * 2f, closedOffset = -width), 0.0001f)
    }

    @Test
    fun endDrawerScrimKeepsExistingProgression() {
        val width = 300f
        assertEquals(0f, modalDrawerScrimFraction(offset = width, closedOffset = width), 0.0001f)
        assertEquals(0.5f, modalDrawerScrimFraction(offset = width / 2f, closedOffset = width), 0.0001f)
        assertEquals(1f, modalDrawerScrimFraction(offset = 0f, closedOffset = width), 0.0001f)
    }

    @Test
    fun uninitializedOrUnmeasuredDrawerDoesNotFlashScrim() {
        assertEquals(0f, modalDrawerScrimFraction(offset = Float.NaN, closedOffset = -300f), 0.0001f)
        assertEquals(0f, modalDrawerScrimFraction(offset = 0f, closedOffset = 0f), 0.0001f)
    }
}