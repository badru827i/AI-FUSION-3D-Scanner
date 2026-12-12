# AI-FUSION-3D-Scanner

AI-FUSION Universal Scanner is a camera-first Android app for object detection, recognition, 3D scanning and contextual research.

## Product direction
- One integrated live camera screen for all scanner modules.
- Research mode: offline-first local analysis plus optional online source-backed research.
- Local-first scan sessions and exports; no paid cloud/server required for core scanning.
- Target devices include Samsung Galaxy A27 5G and other Android phones, with adaptive quality profiles.

## Unified scanner modules
- Object detection and tracking through YOLOX-Nano ONNX with ML Kit fallback
- Object recognition (built-in categories first; custom local models later)
- 3D depth / point-cloud / mesh scanning and OBJ, GLB, PLY export
- Offline AI explanation and optional online research
- OCR and document text extraction
- QR and barcode recognition
- Compass, orientation, optional GPS/map tagging
- User-started audio notes
- Image/document import through Android system pickers

## Pipeline
CameraX → AI-FUSION Vision Core → capability router → YOLOX-Nano / ML Kit / MiDaS depth modules → unified result overlay → local scan session → optional export / online research.

## Runtime strategy
CPU is the baseline. YOLOX-Nano tries ONNX Runtime XNNPACK first, then best-effort NNAPI on supported older Android versions, with CPU fallback. ML Kit remains the object-detection fallback. Low-memory profiles skip the larger ONNX runtime. Resolution and inference cadence adapt to RAM; full thermal benchmarking is still pending.

## Current reconstruction limitation
The current depth output is monocular relative depth and produces a 2.5D surface. It is not calibrated metric depth or a complete fused 3D object. Multi-view pose tracking, alignment, surface fusion, texture projection and on-device validation remain explicit engineering milestones.

## Vision Core
See [Vision Core API and module guide](docs/VISION_CORE.md). The first integrated capabilities are object detection, OCR, QR/barcode and relative-depth output. Segmentation and open-vocabulary recognition are not implemented yet.

## Product specification
See [Universal Scanner v1.0 specification](docs/UNIVERSAL_SCANNER_V1_SPEC.md).
