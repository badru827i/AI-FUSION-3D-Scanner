package com.aifusion.scanner.vision

import com.aifusion.scanner.DepthAiEngine

/** Adapter that exposes the scanner's existing on-device depth engine through Vision Core. */
internal class DepthAiVisionModule(
    private val engine: DepthAiEngine
) : VisionModule {
    override val capability = VisionCapability.DEPTH_ESTIMATION
    override val priority = 100

    override fun process(input: VisionInput, callback: (Result<VisionModuleOutput>) -> Unit) {
        try {
            val result = engine.estimate(input.bitmap)
            callback(
                Result.success(
                    VisionModuleOutput(
                        depth = VisionDepth(
                            values = result.depth,
                            width = result.width,
                            height = result.height,
                            backend = result.backend,
                            inferenceMs = result.inferenceMs
                        )
                    )
                )
            )
        } catch (error: Throwable) {
            callback(Result.failure(error))
        }
    }

    // The DepthAiEngine lifecycle is owned by MainActivity and closed there.
}
