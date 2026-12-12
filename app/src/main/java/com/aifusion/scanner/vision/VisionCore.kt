package com.aifusion.scanner.vision

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.core.content.ContextCompat
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Unified on-device vision facade. Modules can be replaced or extended without changing
 * the calling app. The caller owns the Bitmap and must not recycle it before callback.
 */
class VisionCore private constructor(
    context: Context,
    initialModules: List<VisionModule>
) : AutoCloseable {
    private val callbackExecutor: Executor = ContextCompat.getMainExecutor(context.applicationContext)
    private val router = VisionModuleRouter(initialModules)
    @Volatile private var closed = false

    /** Register a custom model adapter, for example a YOLO/ONNX detector. */
    fun registerModule(module: VisionModule) {
        check(!closed) { "VisionCore is closed" }
        router.register(module)
    }

    /**
     * Runs the highest-priority provider for each requested capability, falling back when it fails.
     * Asynchronous providers may overlap; completion is delivered once on the main thread.
     */
    fun process(
        bitmap: Bitmap,
        request: VisionRequest = VisionRequest(),
        callback: (VisionFrameResult) -> Unit
    ) {
        check(!closed) { "VisionCore is closed" }
        val startedAt = SystemClock.elapsedRealtime()
        val requested = request.capabilities
        if (requested.isEmpty()) {
            callbackExecutor.execute {
                callback(VisionFrameResult(SystemClock.elapsedRealtime(), 0L))
            }
            return
        }

        val providers = requested.associateWith { router.resolveAll(it) }
        val unsupported = providers.filterValues { it.isEmpty() }.keys
        val active = providers.filterValues { it.isNotEmpty() }
        if (active.isEmpty()) {
            callbackExecutor.execute {
                callback(
                    VisionFrameResult(
                        timestampElapsedMs = SystemClock.elapsedRealtime(),
                        processingTimeMs = SystemClock.elapsedRealtime() - startedAt,
                        unsupportedCapabilities = unsupported
                    )
                )
            }
            return
        }

        val lock = Any()
        val completed = AtomicBoolean(false)
        var remaining = active.size
        val detections = mutableListOf<VisionDetection>()
        val text = mutableListOf<VisionText>()
        val barcodes = mutableListOf<VisionBarcode>()
        var depth: VisionDepth? = null
        val errors = mutableMapOf<VisionCapability, String>()
        val finishedCapabilities = mutableSetOf<VisionCapability>()

        fun finishOne(capability: VisionCapability, result: Result<VisionModuleOutput>) {
            var finalResult: VisionFrameResult? = null
            synchronized(lock) {
                if (!finishedCapabilities.add(capability)) return
                result.fold(
                    onSuccess = { output ->
                        detections += output.detections
                        text += output.text
                        barcodes += output.barcodes
                        if (output.depth != null) depth = output.depth
                    },
                    onFailure = { error ->
                        errors[capability] = error.message ?: error.javaClass.simpleName
                    }
                )
                remaining--
                if (remaining == 0 && completed.compareAndSet(false, true)) {
                    finalResult = VisionFrameResult(
                        timestampElapsedMs = SystemClock.elapsedRealtime(),
                        processingTimeMs = SystemClock.elapsedRealtime() - startedAt,
                        detections = detections.toList(),
                        text = text.toList(),
                        barcodes = barcodes.toList(),
                        depth = depth,
                        unsupportedCapabilities = unsupported,
                        errors = errors.toMap()
                    )
                }
            }
            finalResult?.let { value -> callbackExecutor.execute { callback(value) } }
        }

        fun runProvider(capability: VisionCapability, candidates: List<VisionModule>, index: Int) {
            val module = candidates[index]
            try {
                module.process(
                    VisionInput(bitmap, request.rotationDegrees, request.minimumConfidence)
                ) { result ->
                    if (result.isSuccess || index == candidates.lastIndex) {
                        finishOne(capability, result)
                    } else {
                        // If a preferred model fails on this device/frame, try the next provider.
                        runProvider(capability, candidates, index + 1)
                    }
                }
            } catch (error: Throwable) {
                if (index < candidates.lastIndex) {
                    runProvider(capability, candidates, index + 1)
                } else {
                    finishOne(capability, Result.failure(error))
                }
            }
        }

        active.forEach { (capability, candidates) -> runProvider(capability, candidates, 0) }
    }

    override fun close() {
        if (closed) return
        closed = true
        router.allModules().distinct().forEach {
            runCatching { it.close() }
        }
    }

    companion object {
        /** Creates the built-in ML Kit modules. Heavy optional models are not loaded by default. */
        fun create(context: Context): VisionCore = VisionCore(
            context.applicationContext,
            listOf(
                MlKitObjectDetectionModule(),
                MlKitTextRecognitionModule(),
                MlKitBarcodeModule()
            )
        )
    }
}
