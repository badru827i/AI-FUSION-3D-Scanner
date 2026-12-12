package com.aifusion.scanner.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveVisionPolicyTest {
    @Test
    fun normalThermalStatusKeepsBaseCadence() {
        val policy = AdaptiveVisionPolicy.forThermalStatus(0)
        assertEquals(1, policy.frameIntervalMultiplier)
        assertTrue(policy.allowOptionalInference)
        assertFalse(policy.pauseInference)
        assertEquals(850L, AdaptiveVisionPolicy.frameIntervalMs(850L, 0, false))
    }

    @Test
    fun severeThermalStatusReducesWork() {
        val policy = AdaptiveVisionPolicy.forThermalStatus(3)
        assertEquals(3, policy.frameIntervalMultiplier)
        assertFalse(policy.allowOptionalInference)
        assertEquals(2550L, AdaptiveVisionPolicy.frameIntervalMs(850L, 3, false))
    }

    @Test
    fun lowRamAndCriticalThermalMultiplyCadenceAndClamp() {
        assertEquals(8500L, AdaptiveVisionPolicy.frameIntervalMs(850L, 4, true))
        assertEquals(15000L, AdaptiveVisionPolicy.frameIntervalMs(10_000L, 6, true))
    }
}
