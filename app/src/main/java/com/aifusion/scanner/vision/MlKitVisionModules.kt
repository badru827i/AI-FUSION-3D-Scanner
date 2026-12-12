package com.aifusion.scanner.vision

import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.ObjectDetector
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

internal class MlKitObjectDetectionModule : VisionModule {
    override val capability = VisionCapability.OBJECT_DETECTION
    override val priority = 10

    private val detector: ObjectDetector = ObjectDetection.getClient(
        ObjectDetectorOptions.Builder()
            .setDetectorMode(ObjectDetectorOptions.STREAM_MODE)
            .enableMultipleObjects()
            .enableClassification()
            .build()
    )

    override fun process(input: VisionInput, callback: (Result<VisionModuleOutput>) -> Unit) {
        val image = InputImage.fromBitmap(input.bitmap, input.rotationDegrees)
        detector.process(image)
            .addOnSuccessListener { objects ->
                val detections = objects.mapNotNull { item ->
                    val box = VisionBox.fromRect(item.boundingBox) ?: return@mapNotNull null
                    val label = item.labels.maxByOrNull { it.confidence }
                    val confidence = label?.confidence ?: 1f
                    if (confidence < input.minimumConfidence) return@mapNotNull null
                    VisionDetection(
                        label = label?.text ?: "Object",
                        confidence = confidence,
                        boundingBox = box,
                        trackingId = item.trackingId
                    )
                }
                callback(Result.success(VisionModuleOutput(detections = detections)))
            }
            .addOnFailureListener { callback(Result.failure(it)) }
    }

    override fun close() = detector.close()
}

internal class MlKitTextRecognitionModule : VisionModule {
    override val capability = VisionCapability.TEXT_RECOGNITION
    override val priority = 10

    private val recognizer: TextRecognizer =
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    override fun process(input: VisionInput, callback: (Result<VisionModuleOutput>) -> Unit) {
        recognizer.process(InputImage.fromBitmap(input.bitmap, input.rotationDegrees))
            .addOnSuccessListener { result ->
                val blocks = result.textBlocks.map { block ->
                    VisionText(block.text, VisionBox.fromRect(block.boundingBox))
                }
                callback(Result.success(VisionModuleOutput(text = blocks)))
            }
            .addOnFailureListener { callback(Result.failure(it)) }
    }

    override fun close() = recognizer.close()
}

internal class MlKitBarcodeModule : VisionModule {
    override val capability = VisionCapability.BARCODE_SCANNING
    override val priority = 10

    private val scanner: BarcodeScanner = BarcodeScanning.getClient(
        BarcodeScannerOptions.Builder()
            .setBarcodeFormats(com.google.mlkit.vision.barcode.common.Barcode.FORMAT_ALL_FORMATS)
            .build()
    )

    override fun process(input: VisionInput, callback: (Result<VisionModuleOutput>) -> Unit) {
        scanner.process(InputImage.fromBitmap(input.bitmap, input.rotationDegrees))
            .addOnSuccessListener { results ->
                val codes = results.map { code ->
                    VisionBarcode(code.rawValue, code.format, VisionBox.fromRect(code.boundingBox))
                }
                callback(Result.success(VisionModuleOutput(barcodes = codes)))
            }
            .addOnFailureListener { callback(Result.failure(it)) }
    }

    override fun close() = scanner.close()
}
