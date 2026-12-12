package com.aifusion.scanner.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.qnnpluginep.getEpName as getQnnPluginEpName
import ai.onnxruntime.qnnpluginep.getLibraryPath as getQnnPluginEpLibraryPath
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * YOLOX-Nano ONNX provider.
 *
 * Backend order on supported Qualcomm ARM64 devices:
 * QNN HTP (Hexagon NPU) -> XNNPACK -> NNAPI -> CPU.
 * QNN is accepted only when the plugin exposes an HTP device and a session is created
 * with CPU EP fallback disabled. This prevents a CPU-only session being mislabeled as NPU.
 */
internal class YoloXNanoModule(context: Context) : VisionModule {
    override val capability = VisionCapability.OBJECT_DETECTION
    override val priority = 50

    private val env: OrtEnvironment
    private val session: OrtSession
    private val sessionOptions: OrtSession.SessionOptions
    private val qnnProviderRegistered: Boolean
    val runtimeLabel: String
    private val inputName: String
    private val outputName: String
    private var qnnUnavailableReason = "QNN is not supported on this Android ABI/API level"

    init {
        val appContext = context.applicationContext
        // QNN loads its Android runtime and DSP support libraries from the app's native lib dir.
        // Set this before creating the singleton ORT environment or registering the QNN plugin.
        runCatching {
            android.system.Os.setenv(
                "ADSP_LIBRARY_PATH",
                appContext.applicationInfo.nativeLibraryDir,
                true
            )
        }
        env = OrtEnvironment.getEnvironment()
        val modelBytes = appContext.assets.open(MODEL_ASSET).use { it.readBytes() }
        require(modelBytes.size in 2_000_000..5_000_000) {
            "YOLOX-Nano model asset has an unexpected size"
        }

        val qnn = createQnnSession(modelBytes)
        var selected: OrtSession? = qnn?.session
        var selectedOptions: OrtSession.SessionOptions? = qnn?.options
        var selectedRuntime = qnn?.runtime ?: "ONNX Runtime CPU"
        qnnProviderRegistered = qnn?.registered ?: false

        if (selected == null && Build.VERSION.SDK_INT >= 26) {
            val xnnOptions = OrtSession.SessionOptions()
            try {
                xnnOptions.setIntraOpNumThreads(2)
                xnnOptions.addXnnpack(emptyMap())
                selected = env.createSession(modelBytes, xnnOptions)
                selectedOptions = xnnOptions
                selectedRuntime = "ONNX Runtime XNNPACK"
            } catch (_: Throwable) {
                runCatching { xnnOptions.close() }
            }
        }
        if (selected == null && Build.VERSION.SDK_INT >= 27) {
            val nnapiOptions = OrtSession.SessionOptions()
            try {
                nnapiOptions.setIntraOpNumThreads(2)
                nnapiOptions.addNnapi()
                selected = env.createSession(modelBytes, nnapiOptions)
                selectedOptions = nnapiOptions
                selectedRuntime = "ONNX Runtime NNAPI requested"
            } catch (_: Throwable) {
                runCatching { nnapiOptions.close() }
            }
        }
        if (selected == null) {
            val cpuOptions = OrtSession.SessionOptions()
            try {
                cpuOptions.setIntraOpNumThreads(2)
                selected = env.createSession(modelBytes, cpuOptions)
                selectedOptions = cpuOptions
                selectedRuntime = "ONNX Runtime CPU"
            } catch (error: Throwable) {
                runCatching { cpuOptions.close() }
                if (qnnProviderRegistered) {
                    runCatching {
                        env.unregisterExecutionProviderLibrary(QNN_EP_REGISTRATION_NAME)
                    }
                }
                throw error
            }
        }
        session = selected ?: error("Could not initialize ONNX Runtime session")
        sessionOptions = selectedOptions ?: error("ONNX Runtime session options are missing")
        runtimeLabel = if (qnn == null) {
            "$selectedRuntime (QNN unavailable: $qnnUnavailableReason)"
        } else {
            selectedRuntime
        }
        inputName = session.inputNames.firstOrNull() ?: error("YOLOX model input is missing")
        outputName = session.outputNames.firstOrNull() ?: error("YOLOX model output is missing")
    }

    private data class QnnSessionSelection(
        val session: OrtSession,
        val options: OrtSession.SessionOptions,
        val runtime: String,
        val registered: Boolean
    )

    /**
     * QNN's Android package is ARM64-only and its HTP backend requires Android 8.1+.
     * A successful provider session with CPU EP fallback disabled is required before
     * reporting the NPU as selected. Unknown SoC/driver/operator failures fall through.
     */
    private fun createQnnSession(modelBytes: ByteArray): QnnSessionSelection? {
        if (Build.VERSION.SDK_INT < 27) {
            qnnUnavailableReason = "HTP requires Android 8.1/API 27 or newer"
            return null
        }
        if (Build.SUPPORTED_ABIS.none { it == "arm64-v8a" }) {
            qnnUnavailableReason = "QNN Android runtime is ARM64-only"
            return null
        }

        var registered = false
        var options: OrtSession.SessionOptions? = null
        try {
            env.registerExecutionProviderLibrary(
                QNN_EP_REGISTRATION_NAME,
                getQnnPluginEpLibraryPath()
            )
            registered = true

            val qnnDevices = env.epDevices.filter { it.epName == getQnnPluginEpName() }
            if (qnnDevices.isEmpty()) {
                qnnUnavailableReason = "QNN plugin loaded but no compatible HTP device was exposed"
                env.unregisterExecutionProviderLibrary(QNN_EP_REGISTRATION_NAME)
                return null
            }

            options = OrtSession.SessionOptions()
            options.setIntraOpNumThreads(2)
            options.addExecutionProvider(qnnDevices, mapOf("backend_type" to "htp"))
            // Do not silently accept a CPU-only or partially CPU-fallback session as NPU.
            options.addConfigEntry("session.disable_cpu_ep_fallback", "1")

            val qnnSession = env.createSession(modelBytes, options)
            return QnnSessionSelection(
                session = qnnSession,
                options = options,
                runtime = "Qualcomm QNN HTP (Hexagon NPU)",
                registered = true
            )
        } catch (error: Throwable) {
            qnnUnavailableReason = error.message?.take(180)
                ?: error.javaClass.simpleName
            runCatching { options?.close() }
            if (registered) {
                runCatching {
                    env.unregisterExecutionProviderLibrary(QNN_EP_REGISTRATION_NAME)
                }
            }
            return null
        }
    }

    @Synchronized
    override fun process(input: VisionInput, callback: (Result<VisionModuleOutput>) -> Unit) {
        try {
            val source = input.bitmap
            val scale = min(INPUT_SIZE.toFloat() / source.width, INPUT_SIZE.toFloat() / source.height)
            val resizedWidth = (source.width * scale).toInt().coerceIn(1, INPUT_SIZE)
            val resizedHeight = (source.height * scale).toInt().coerceIn(1, INPUT_SIZE)
            val letterboxed = Bitmap.createBitmap(INPUT_SIZE, INPUT_SIZE, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(letterboxed)
                canvas.drawColor(Color.rgb(114, 114, 114))
                val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                canvas.drawBitmap(source, null, Rect(0, 0, resizedWidth, resizedHeight), paint)

                val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
                letterboxed.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
                val inputBuffer = ByteBuffer.allocateDirect(INPUT_SIZE * INPUT_SIZE * 3 * 4)
                    .order(ByteOrder.nativeOrder())
                    .asFloatBuffer()
                // YOLOX expects raw 0..255 BGR in NCHW layout.
                for (channel in 0..2) {
                    for (pixel in pixels) {
                        val value = when (channel) {
                            0 -> pixel and 0xFF
                            1 -> (pixel shr 8) and 0xFF
                            else -> (pixel shr 16) and 0xFF
                        }
                        inputBuffer.put(value.toFloat())
                    }
                }
                inputBuffer.rewind()

                OnnxTensor.createTensor(
                    env,
                    inputBuffer,
                    longArrayOf(1, 3, INPUT_SIZE.toLong(), INPUT_SIZE.toLong())
                ).use { tensor ->
                    session.run(mapOf(inputName to tensor)).use { outputs ->
                        val output = outputs[outputName] as? OnnxTensor
                            ?: error("YOLOX output is not a tensor")
                        val outputBuffer = output.floatBuffer
                        val raw = FloatArray(outputBuffer.remaining())
                        outputBuffer.get(raw)
                        val detections = decode(
                            raw,
                            source.width,
                            source.height,
                            scale,
                            input.minimumConfidence
                        )
                        callback(Result.success(VisionModuleOutput(detections = detections)))
                    }
                }
            } finally {
                letterboxed.recycle()
            }
        } catch (error: Throwable) {
            callback(Result.failure(error))
        }
    }

    private fun decode(
        raw: FloatArray,
        sourceWidth: Int,
        sourceHeight: Int,
        scale: Float,
        threshold: Float
    ): List<VisionDetection> {
        val candidates = ArrayList<VisionDetection>()
        var index = 0
        for (stride in STRIDES) {
            val grid = INPUT_SIZE / stride
            for (gy in 0 until grid) {
                for (gx in 0 until grid) {
                    val base = index * OUTPUT_CHANNELS
                    if (base + OUTPUT_CHANNELS > raw.size) break
                    val objectness = raw[base + 4].coerceIn(0f, 1f)
                    var bestClass = 0
                    var bestClassScore = 0f
                    for (classIndex in LABELS.indices) {
                        val score = raw[base + 5 + classIndex].coerceIn(0f, 1f)
                        if (score > bestClassScore) {
                            bestClassScore = score
                            bestClass = classIndex
                        }
                    }
                    val confidence = objectness * bestClassScore
                    if (confidence >= threshold) {
                        val centerX = (raw[base] + gx) * stride
                        val centerY = (raw[base + 1] + gy) * stride
                        val boxWidth = exp(raw[base + 2].coerceIn(-10f, 10f)) * stride
                        val boxHeight = exp(raw[base + 3].coerceIn(-10f, 10f)) * stride
                        val left = ((centerX - boxWidth / 2f) / scale).coerceIn(0f, sourceWidth.toFloat())
                        val top = ((centerY - boxHeight / 2f) / scale).coerceIn(0f, sourceHeight.toFloat())
                        val right = ((centerX + boxWidth / 2f) / scale).coerceIn(0f, sourceWidth.toFloat())
                        val bottom = ((centerY + boxHeight / 2f) / scale).coerceIn(0f, sourceHeight.toFloat())
                        if (right > left && bottom > top) {
                            candidates += VisionDetection(
                                label = LABELS[bestClass],
                                confidence = confidence,
                                boundingBox = VisionBox(left, top, right, bottom)
                            )
                        }
                    }
                    index++
                }
            }
        }
        return nonMaximumSuppression(candidates).take(MAX_DETECTIONS)
    }

    private fun nonMaximumSuppression(input: List<VisionDetection>): List<VisionDetection> {
        val sorted = input.sortedByDescending { it.confidence }
        val kept = ArrayList<VisionDetection>()
        for (candidate in sorted) {
            if (kept.none { intersectionOverUnion(it.boundingBox, candidate.boundingBox) > NMS_IOU }) {
                kept += candidate
            }
        }
        return kept
    }

    private fun intersectionOverUnion(a: VisionBox, b: VisionBox): Float {
        val left = max(a.left, b.left)
        val top = max(a.top, b.top)
        val right = min(a.right, b.right)
        val bottom = min(a.bottom, b.bottom)
        val intersection = max(0f, right - left) * max(0f, bottom - top)
        val union = a.width * a.height + b.width * b.height - intersection
        return if (union <= 0f) 0f else intersection / union
    }

    override fun close() {
        // Session/options must be released before unloading the QNN plugin library.
        runCatching { session.close() }
        runCatching { sessionOptions.close() }
        if (qnnProviderRegistered) {
            runCatching {
                env.unregisterExecutionProviderLibrary(QNN_EP_REGISTRATION_NAME)
            }
        }
    }

    companion object {
        private const val QNN_EP_REGISTRATION_NAME = "QNNExecutionProvider"
        private const val MODEL_ASSET = "yolox_nano.onnx"
        private const val INPUT_SIZE = 416
        private const val OUTPUT_CHANNELS = 85
        private const val NMS_IOU = 0.45f
        private const val MAX_DETECTIONS = 20
        private val STRIDES = intArrayOf(8, 16, 32)
        private val LABELS = listOf(
            "person", "bicycle", "car", "motorcycle", "airplane", "bus", "train", "truck",
            "boat", "traffic light", "fire hydrant", "stop sign", "parking meter", "bench",
            "bird", "cat", "dog", "horse", "sheep", "cow", "elephant", "bear", "zebra",
            "giraffe", "backpack", "umbrella", "handbag", "tie", "suitcase", "frisbee",
            "skis", "snowboard", "sports ball", "kite", "baseball bat", "baseball glove",
            "skateboard", "surfboard", "tennis racket", "bottle", "wine glass", "cup",
            "fork", "knife", "spoon", "bowl", "banana", "apple", "sandwich", "orange",
            "broccoli", "carrot", "hot dog", "pizza", "donut", "cake", "chair", "couch",
            "potted plant", "bed", "dining table", "toilet", "tv", "laptop", "mouse",
            "remote", "keyboard", "cell phone", "microwave", "oven", "toaster", "sink",
            "refrigerator", "book", "clock", "vase", "scissors", "teddy bear", "hair drier",
            "toothbrush"
        )
    }
}