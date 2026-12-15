package com.aifusion.scanner.vision

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import com.aifusion.scanner.DepthAiEngine
import com.aifusion.scanner.DepthResult
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import java.util.concurrent.Executors

enum class VisionCapability { OBJECT_DETECTION, DEPTH_ESTIMATION }

data class VisionRequest(
    val capabilities: Set<VisionCapability>,
    val minimumConfidence: Float = 0.45f,
    val rotationDegrees: Int = 0
)

data class VisionDetection(val label: String, val confidence: Float)

data class VisionResult(
    val detections: List<VisionDetection>,
    val depth: DepthResult?,
    val errors: Map<VisionCapability, String>
)

class DepthAiVisionModule(private val engine: DepthAiEngine) {
    fun estimate(bitmap: Bitmap): DepthResult = engine.estimate(bitmap)
}

/**
 * On-device vision coordinator: ML Kit object detection and the local TFLite
 * monocular depth engine. Processing is serialized off the UI thread.
 */
class VisionCore private constructor(context: Context) : AutoCloseable {
    private val appContext = context.applicationContext
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var depthModule: DepthAiVisionModule? = null
    private val detector by lazy {
        val options = ObjectDetectorOptions.Builder()
            .setDetectorMode(ObjectDetectorOptions.SINGLE_IMAGE_MODE)
            .enableMultipleObjects()
            .enableClassification()
            .build()
        ObjectDetection.getClient(options)
    }

    fun registerModule(module: DepthAiVisionModule) {
        depthModule = module
    }

    fun process(bitmap: Bitmap, request: VisionRequest, callback: (VisionResult) -> Unit) {
        worker.execute {
            val detections = mutableListOf<VisionDetection>()
            val errors = mutableMapOf<VisionCapability, String>()
            var depth: DepthResult? = null

            if (VisionCapability.OBJECT_DETECTION in request.capabilities) {
                try {
                    val image = InputImage.fromBitmap(bitmap, request.rotationDegrees)
                    val objects = Tasks.await(detector.process(image))
                    objects.forEach { item ->
                        val label = item.labels.maxByOrNull { it.confidence }
                        if (label != null && label.confidence >= request.minimumConfidence) {
                            detections += VisionDetection(label.text, label.confidence)
                        }
                    }
                } catch (error: Throwable) {
                    errors[VisionCapability.OBJECT_DETECTION] =
                        error.cause?.message ?: error.message ?: "ML Kit detection failed"
                }
            }

            if (VisionCapability.DEPTH_ESTIMATION in request.capabilities) {
                try {
                    depth = depthModule?.estimate(bitmap)
                        ?: throw IllegalStateException("Depth AI module is not registered")
                } catch (error: Throwable) {
                    errors[VisionCapability.DEPTH_ESTIMATION] =
                        error.cause?.message ?: error.message ?: "Depth estimation failed"
                }
            }

            val result = VisionResult(detections, depth, errors)
            main.post { callback(result) }
        }
    }

    override fun close() {
        try { detector.close() } catch (_: Throwable) {}
        worker.shutdown()
    }

    companion object {
        fun create(context: Context): VisionCore = VisionCore(context)
    }
}
