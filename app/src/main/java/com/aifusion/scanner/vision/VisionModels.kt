package com.aifusion.scanner.vision

import android.graphics.Rect

/** Vision tasks exposed by the unified AI-FUSION Vision Core API. */
enum class VisionCapability {
    OBJECT_DETECTION,
    TEXT_RECOGNITION,
    BARCODE_SCANNING,
    SEGMENTATION,
    DEPTH_ESTIMATION
}

/** Per-frame work selection. Keep the default lightweight for continuous camera use. */
data class VisionRequest(
    val capabilities: Set<VisionCapability> = setOf(VisionCapability.OBJECT_DETECTION),
    val minimumConfidence: Float = 0.45f,
    val rotationDegrees: Int = 0
) {
    init {
        require(minimumConfidence in 0f..1f) { "minimumConfidence must be between 0 and 1" }
        require(rotationDegrees in setOf(0, 90, 180, 270)) { "rotationDegrees must be 0, 90, 180 or 270" }
    }
}

/** Immutable rectangle in source-image pixel coordinates. */
data class VisionBox(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)

    companion object {
        fun fromRect(rect: Rect?): VisionBox? = rect?.let {
            VisionBox(it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat())
        }
    }
}

data class VisionDetection(
    val label: String,
    val confidence: Float,
    val boundingBox: VisionBox,
    val trackingId: Int? = null
)

data class VisionText(
    val text: String,
    val boundingBox: VisionBox? = null
)

data class VisionBarcode(
    val rawValue: String?,
    val format: Int,
    val boundingBox: VisionBox? = null
)

/** One normalized output contract regardless of which model/backend produced it. */
data class VisionDepth(
    val values: FloatArray,
    val width: Int,
    val height: Int,
    val backend: String,
    val inferenceMs: Long
)

data class VisionModuleOutput(
    val detections: List<VisionDetection> = emptyList(),
    val text: List<VisionText> = emptyList(),
    val barcodes: List<VisionBarcode> = emptyList(),
    val depth: VisionDepth? = null
)

data class VisionFrameResult(
    val timestampElapsedMs: Long,
    val processingTimeMs: Long,
    val detections: List<VisionDetection> = emptyList(),
    val text: List<VisionText> = emptyList(),
    val barcodes: List<VisionBarcode> = emptyList(),
    val depth: VisionDepth? = null,
    val unsupportedCapabilities: Set<VisionCapability> = emptySet(),
    val errors: Map<VisionCapability, String> = emptyMap()
)
