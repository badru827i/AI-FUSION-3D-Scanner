package com.aifusion.scanner.vision

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class YoloXNanoSmokeTest {
    @Test
    fun bundledYoloModelLoadsAndRunsOnDevice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val modelAvailable = runCatching {
            context.assets.open("yolox_nano.onnx").use { it.read() }
            true
        }.getOrDefault(false)
        assumeTrue("YOLOX model is supplied by CI or the local build", modelAvailable)

        val module = YoloXNanoModule(context)
        val bitmap = Bitmap.createBitmap(416, 416, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.DKGRAY)
        try {
            val output = AtomicReference<Result<VisionModuleOutput>?>(null)
            module.process(
                VisionInput(
                    bitmap = bitmap,
                    rotationDegrees = 0,
                    minimumConfidence = 0.25f
                )
            ) { output.set(it) }

            val result = output.get()
            assertNotNull("YOLOX inference callback was not invoked", result)
            assertTrue(
                "YOLOX inference failed: ${result?.exceptionOrNull()?.message}",
                result?.isSuccess == true
            )
            assertNotNull(result?.getOrNull())
        } finally {
            bitmap.recycle()
            module.close()
        }
    }
}
