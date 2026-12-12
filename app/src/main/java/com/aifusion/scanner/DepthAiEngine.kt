package com.aifusion.scanner

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import org.tensorflow.lite.nnapi.NnApiDelegate
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

data class DepthResult(
    val depth: FloatArray,
    val width: Int,
    val height: Int,
    val backend: String,
    val inferenceMs: Long
)

class DepthAiEngine(
    private val context: Context,
    private val profile: DeviceProfile
) : AutoCloseable {

    companion object {
        private const val MODEL = "midas_small_256_fp16.tflite"
        private const val SIZE = 256
    }

    private var gpuDelegate: GpuDelegate? = null
    private var nnApiDelegate: NnApiDelegate? = null
    private lateinit var interpreter: Interpreter
    var backend: String = "CPU"
        private set

    init {
        val cpuOptions = Interpreter.Options().apply {
            setNumThreads(if (profile.mode == ScanMode.LOW_RAM) 2 else 4)
        }

        val model = loadModel()

        // Prefer the TFLite GPU delegate for depth so QNN HTP detection can run alongside it.
        if (!::interpreter.isInitialized && profile.mode != ScanMode.LOW_RAM) {
            try {
                val compatibility = CompatibilityList()
                if (compatibility.isDelegateSupportedOnThisDevice) {
                    val delegate = GpuDelegate()
                    try {
                        val gpuOptions = Interpreter.Options().apply {
                            setNumThreads(4)
                            addDelegate(delegate)
                        }
                        model.rewind()
                        val candidate = Interpreter(model, gpuOptions)
                        candidate.allocateTensors()
                        interpreter = candidate
                        gpuDelegate = delegate
                        backend = "GPU (TFLite delegate)"
                    } catch (_: Throwable) {
                        try {
                            delegate.close()
                        } catch (_: Throwable) {
                        }
                    }
                }
            } catch (_: Throwable) {
                // Fall through to CPU.
            }
        }

        // If the GPU delegate is unavailable, try Android's generic NNAPI interface.
        // Drivers may route to an NPU, DSP or GPU; NNAPI does not guarantee either.
        if (android.os.Build.VERSION.SDK_INT >= 27 && profile.mode != ScanMode.LOW_RAM) {
            var delegate: NnApiDelegate? = null
            try {
                val nnDelegate = NnApiDelegate()
                delegate = nnDelegate
                val nnOptions = Interpreter.Options().apply {
                    setNumThreads(4)
                    addDelegate(nnDelegate)
                }
                model.rewind()
                val candidate = Interpreter(model, nnOptions)
                candidate.allocateTensors()
                interpreter = candidate
                nnApiDelegate = nnDelegate
                backend = "Android NNAPI (device-selected)"
            } catch (_: Throwable) {
                try { delegate?.close() } catch (_: Throwable) {}
            }
        }


        if (!::interpreter.isInitialized) {
            model.rewind()
            val candidate = Interpreter(model, cpuOptions)
            candidate.allocateTensors()
            interpreter = candidate
            backend = "CPU"
        }
    }

    private fun loadModel(): ByteBuffer {
        val bytes = context.assets.open(MODEL).use { it.readBytes() }
        require(bytes.size > 1_000_000) { "Depth model asset is invalid or incomplete." }
        return ByteBuffer.allocateDirect(bytes.size)
            .order(ByteOrder.nativeOrder())
            .apply {
                put(bytes)
                rewind()
            }
    }

    fun estimate(bitmap: Bitmap): DepthResult {
        val start = SystemClock.elapsedRealtime()
        val input = ByteBuffer.allocateDirect(SIZE * SIZE * 3 * 4)
            .order(ByteOrder.nativeOrder())

        val scaled = Bitmap.createScaledBitmap(bitmap, SIZE, SIZE, true)
        try {
            val pixels = IntArray(SIZE * SIZE)
            scaled.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
            for (pixel in pixels) {
                input.putFloat((((pixel shr 16) and 255) / 255f - 0.485f) / 0.229f)
                input.putFloat((((pixel shr 8) and 255) / 255f - 0.456f) / 0.224f)
                input.putFloat(((pixel and 255) / 255f - 0.406f) / 0.225f)
            }
            input.rewind()

            val outputTensor = interpreter.getOutputTensor(0)
            val outputCount = outputTensor.numElements()
            require(outputTensor.dataType() == org.tensorflow.lite.DataType.FLOAT32) {
                "Unsupported depth output type: " + outputTensor.dataType()
            }
            val output = ByteBuffer.allocateDirect(outputCount * 4)
                .order(ByteOrder.nativeOrder())

            interpreter.run(input, output)
            output.rewind()

            val raw = FloatArray(outputCount)
            for (i in raw.indices) raw[i] = output.float

            val shape = outputTensor.shape()
            val spatial = shape.filter { it > 1 }
            val outHeight = if (spatial.size >= 2) spatial[spatial.size - 2] else SIZE
            val outWidth = if (spatial.size >= 1) spatial[spatial.size - 1] else SIZE
            val planeSize = (outWidth * outHeight).coerceAtMost(raw.size)

            val depth = FloatArray(planeSize)
            val offset = (raw.size - planeSize).coerceAtLeast(0)
            var minV = Float.POSITIVE_INFINITY
            var maxV = Float.NEGATIVE_INFINITY

            for (i in depth.indices) {
                val value = raw[offset + i]
                depth[i] = value
                minV = min(minV, value)
                maxV = max(maxV, value)
            }

            val range = max(1e-6f, maxV - minV)
            for (i in depth.indices) {
                depth[i] = (depth[i] - minV) / range
            }

            return DepthResult(
                depth = depth,
                width = outWidth,
                height = outHeight,
                backend = backend,
                inferenceMs = SystemClock.elapsedRealtime() - start
            )
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }

    override fun close() {
        interpreter.close()
        gpuDelegate?.close()
        nnApiDelegate?.close()
    }
}
