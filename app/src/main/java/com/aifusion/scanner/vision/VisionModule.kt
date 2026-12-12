package com.aifusion.scanner.vision

import android.graphics.Bitmap

/** Input frame shared with a module. The caller must keep the bitmap alive until completion. */
data class VisionInput(
    val bitmap: Bitmap,
    val rotationDegrees: Int,
    val minimumConfidence: Float
)

/**
 * Adapter contract for ML Kit, YOLO/ONNX, segmentation, depth or future custom models.
 * Higher priority wins when more than one module provides the same capability.
 */
interface VisionModule : AutoCloseable {
    val capability: VisionCapability
    val priority: Int get() = 0

    fun process(input: VisionInput, callback: (Result<VisionModuleOutput>) -> Unit)

    override fun close() = Unit
}

internal class VisionModuleRouter(modules: Collection<VisionModule> = emptyList()) {
    private val registered = mutableListOf<VisionModule>()

    init {
        modules.forEach(::register)
    }

    @Synchronized
    fun register(module: VisionModule) {
        registered.removeAll { it === module }
        registered += module
    }

    @Synchronized
    fun resolve(capability: VisionCapability): VisionModule? = resolveAll(capability).firstOrNull()

    @Synchronized
    fun resolveAll(capability: VisionCapability): List<VisionModule> =
        registered.filter { it.capability == capability }.sortedByDescending { it.priority }

    @Synchronized
    fun allModules(): List<VisionModule> = registered.toList()
}
