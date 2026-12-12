# AI-FUSION Vision Core

Vision Core is the app-facing computer-vision facade for AI-FUSION Scanner. It normalizes results from different model providers behind one API.

## Current built-in providers

- YOLOX-Nano (Apache-2.0 COCO-80 ONNX): preferred object detector when the model asset is present; XNNPACK is attempted first, NNAPI is best-effort on Android 8.1–14, and CPU is the portable fallback.
- Existing MiDaS depth engine: exposed through the same result contract as an optional depth-estimation module.
- ML Kit Object Detection: streaming-mode detection, labels, confidence and tracking IDs.
- ML Kit Text Recognition: Latin-script OCR blocks.
- ML Kit Barcode Scanning: all formats supported by the installed ML Kit barcode SDK.

These providers run on-device. No server is required for these tasks. Depth results are relative depth estimates, not calibrated metric measurements.

## API

```kotlin
val vision = VisionCore.create(context)

vision.process(
    bitmap,
    VisionRequest(
        capabilities = setOf(
            VisionCapability.OBJECT_DETECTION,
            VisionCapability.TEXT_RECOGNITION,
            VisionCapability.BARCODE_SCANNING
        ),
        minimumConfidence = 0.50f,
        rotationDegrees = 0
    )
) { result ->
    // One normalized result containing detections, OCR and barcodes.
}

vision.close()
```

The caller owns the Bitmap and must keep it alive until the callback is delivered. Do not recycle or mutate it while inference is in progress. Close VisionCore when its owner is destroyed.

## Extending with another model

YOLOX-Nano is registered as a higher-priority provider when its CI-downloaded asset is present. If it fails on a frame, Vision Core tries the next provider (ML Kit). The model is not open-vocabulary and recognizes its COCO-80 training classes.

Implement `VisionModule`, declare the capability it provides, and register it with `registerModule`. A higher-priority provider is selected ahead of the built-in fallback.

```kotlin
class MyYoloModule : VisionModule {
    override val capability = VisionCapability.OBJECT_DETECTION
    override val priority = 100

    override fun process(
        input: VisionInput,
        callback: (Result<VisionModuleOutput>) -> Unit
    ) {
        // Preprocess input.bitmap, run the model, map boxes/classes
        // to VisionDetection, then callback(Result.success(...)).
    }
}
```

The YOLOX-Nano model is downloaded during the Android CI build from a pinned Hugging Face revision, SHA-256 verified in CI, and packaged into the APK. Local builds without that optional asset continue to use ML Kit.

## Runtime behavior and current scope

- Requested capabilities are routed independently and can run concurrently.
- The default request only runs object detection to avoid starting OCR and barcode inference on every camera frame.
- Unsupported capabilities are reported in `unsupportedCapabilities`; per-module failures are reported in `errors`.
- Segmentation and depth are reserved extension points. They are not falsely reported as implemented providers yet.
- Hardware acceleration is selected by the model runtime adapter, not assumed by Vision Core. CPU fallback must remain available.
- The first release is an in-app Android library layer. A separately published reusable Android SDK can follow after API stability and tests.

## Known limitations

- The current object detector uses ML Kit's general on-device detector and its supported label set; it is not open-vocabulary recognition.
- OCR currently uses ML Kit's Latin recognizer.
- Live YOLOX-Nano detection is integrated; device benchmarking, adaptive thermal scheduling, segmentation and a dedicated depth provider remain follow-up work.
