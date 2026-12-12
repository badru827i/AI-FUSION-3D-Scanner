package com.aifusion.scanner.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * YOLOX-Nano ONNX provider. Uses the Apache-2.0 COCO-80 model asset when present.
 * XNNPACK is attempted first; NNAPI is a best-effort fallback on Android 8.1-14,
 * followed by the portable CPU execution provider.
 */
internal class YoloXNanoModule(context: Context) : VisionModule {
    override val capability = VisionCapability.OBJECT_DETECTION
    override val priority = 50

    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val sessionOptions: OrtSession.SessionOptions
    val runtimeLabel: String
    private val inputName: String
    private val outputName: String

    init {
        val modelBytes = context.applicationContext.assets.open(MODEL_ASSET).use { it.readBytes() }
        require(modelBytes.size in 2_000_000..5_000_000) { "YOLOX-Nano model asset has an unexpected size" }

        var selected: OrtSession? = null
        var selectedOptions: OrtSession.SessionOptions? = null
        var selectedRuntime = "ONNX Runtime CPU"
        if (android.os.Build.VERSION.SDK_INT >= 26) {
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
        if (selected == null && android.os.Build.VERSION.SDK_INT in 27..34) {
            val nnapiOptions = OrtSession.SessionOptions()
            try {
                nnapiOptions.setIntraOpNumThreads(2)
                nnapiOptions.addNnapi()
                selected = env.createSession(modelBytes, nnapiOptions)
                selectedOptions = nnapiOptions
                selectedRuntime = "ONNX Runtime NNAPI requested"
            } catch (_: Throwable) {
                // NNAPI may not be available on this device or Android release.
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
                throw error
            }
        }
        session = selected ?: error("Could not initialize ONNX Runtime session")
        sessionOptions = selectedOptions ?: error("ONNX Runtime session options are missing")
        runtimeLabel = selectedRuntime
        inputName = session.inputNames.firstOrNull() ?: error("YOLOX model input is missing")
        outputName = session.outputNames.firstOrNull() ?: error("YOLOX model output is missing")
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
                canvas.drawBitmap(
                    source,
                    null,
                    Rect(0, 0, resizedWidth, resizedHeight),
                    paint
                )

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
        // ONNX Runtime requires SessionOptions to outlive the session created from them.
        runCatching { session.close() }
        runCatching { sessionOptions.close() }
    }

    companion object {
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
