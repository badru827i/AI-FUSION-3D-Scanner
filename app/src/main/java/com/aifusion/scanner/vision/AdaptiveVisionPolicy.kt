package com.aifusion.scanner.vision

/**
 * Thermal-aware inference pacing for sustained handheld scanning.
 *
 * Android thermal status values follow PowerManager.THERMAL_STATUS_*:
 * NONE=0, LIGHT=1, MODERATE=2, SEVERE=3, CRITICAL=4, EMERGENCY=5, SHUTDOWN=6.
 */
data class VisionThermalPolicy(
    val pauseInference: Boolean,
    val frameIntervalMs: Long
)

object AdaptiveVisionPolicy {
    fun forThermalStatus(status: Int): VisionThermalPolicy {
        return VisionThermalPolicy(
            pauseInference = status >= THERMAL_CRITICAL,
            frameIntervalMs = when {
                status >= THERMAL_SEVERE -> 4200L
                status >= THERMAL_MODERATE -> 2400L
                status >= THERMAL_LIGHT -> 1600L
                else -> 0L
            }
        )
    }

    fun frameIntervalMs(baseIntervalMs: Long, thermalStatus: Int, lowRam: Boolean): Long {
        val thermalFloor = forThermalStatus(thermalStatus).frameIntervalMs
        val ramFloor = if (lowRam) 1800L else 0L
        return maxOf(baseIntervalMs, thermalFloor, ramFloor)
    }

    private const val THERMAL_LIGHT = 1
    private const val THERMAL_MODERATE = 2
    private const val THERMAL_SEVERE = 3
    private const val THERMAL_CRITICAL = 4
}
