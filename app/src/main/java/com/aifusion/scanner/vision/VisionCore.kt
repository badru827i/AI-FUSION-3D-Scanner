package com.aifusion.scanner.vision

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.core.content.ContextCompat
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Unified on-device vision facade. Independent capabilities are dispatched to a bounded
 * worker pool so synchronous model adapters do not serialize otherwise independent work.
 * The caller owns the Bitmap and must not recycle it before callback.
 */
class VisionCore private constructor(
    context: Context,
    initialModules: List<VisionModule>
) : AutoCloseable {
    private val callbackExecutor: Executor = ContextCompat.getMainExecutor(context.applicationContext)
    private val workerPool: ExecutorService = ThreadPoolExecutor(
        PARALLEL_CAPABILITY_WORKERS,
        PARALLEL_CAPABILITY_WORKERS,
        0L,
        TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(MAX_QUEUED_CAPABILITY_TASKS),
        { runnable ->
            Thread(runnable, "AI-FUSION-Vision").apply { priority = Thread.NORM_PRIORITY }
        },
        ThreadPoolExecutor.AbortPolicy()
    )
    private val router = VisionModuleRouter(initialModules)
    @Volatile private var closed = false

    /** Register a custom model adapter, for example a YOLO/ONNX detector. */
    fun registerModule(module: VisionModule) {
        check(!closed) { "VisionCore is closed" }
        router.register(module)
    }

    /**
     * Independent requested capabilities are dispatched concurrently. A capability uses
     * its priority-ordered provider chain; fallback stays on that capability's worker.
     * Completion is delivered once on the main thread after all capabilities finish.
     */
    fun process(
        bitmap: Bitmap,
        request: VisionRequest = VisionRequest(),
        callback: (VisionFrameResult) -> Unit
    ) {
        check(!closed) { "VisionCore is closed" }
        val startedAt = SystemClock.elapsedRealtime()
        val providers = request.capabilities.associateWith { router.resolveAll(it) }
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

        fun runProvider(
            capability: VisionCapability,
            candidates: List<VisionModule>,
            index: Int
        ) {
            val module = candidates[index]
            try {
                module.process(
                    VisionInput(bitmap, request.rotationDegrees, request.minimumConfidence)
                ) { result ->
                    if (result.isSuccess || index == candidates.lastIndex) {
                        finishOne(capability, result)
                    } else {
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

        active.forEach { (capability, candidates) ->
            try {
                workerPool.execute { runProvider(capability, candidates, 0) }
            } catch (_: RejectedExecutionException) {
                finishOne(
                    capability,
                    Result.failure(IllegalStateException("Vision worker queue is unavailable"))
                )
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        workerPool.shutdownNow()
        router.allModules().distinct().forEach {
            runCatching { it.close() }
        }
    }

    companion object {
        private const val PARALLEL_CAPABILITY_WORKERS = 3
        private const val MAX_QUEUED_CAPABILITY_TASKS = 3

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
