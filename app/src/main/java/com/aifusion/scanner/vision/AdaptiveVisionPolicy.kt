package com.aifusion.scanner.vision

/**
 * Converts Android thermal status into conservative camera-inference scheduling guidance.
 * Status values match PowerManager.THERMAL_STATUS_* (0..6). Kept pure for unit testing.
 */
data class VisionWorkPolicy(
    val frameIntervalMultiplier: Int,
    val allowOptionalInference: Boolean,
    val pauseInference: Boolean
)

object AdaptiveVisionPolicy {
    fun forThermalStatus(status: Int): VisionWorkPolicy = when (status.coerceIn(0, 6)) {
        0, 1 -> VisionWorkPolicy(1, true, false)       // NONE / LIGHT
        2 -> VisionWorkPolicy(2, true, false)          // MODERATE
        3 -> VisionWorkPolicy(3, false, false)         // SEVERE
        4, 5 -> VisionWorkPolicy(5, false, false)      // CRITICAL / EMERGENCY
        else -> VisionWorkPolicy(8, false, true)       // SHUTDOWN
    }

    fun frameIntervalMs(
        baseIntervalMs: Long,
        thermalStatus: Int,
        lowRamDevice: Boolean
    ): Long {
        val policy = forThermalStatus(thermalStatus)
        val lowRamMultiplier = if (lowRamDevice) 2L else 1L
        return (baseIntervalMs.coerceAtLeast(1L) * policy.frameIntervalMultiplier * lowRamMultiplier)
            .coerceAtMost(15_000L)
    }
}
