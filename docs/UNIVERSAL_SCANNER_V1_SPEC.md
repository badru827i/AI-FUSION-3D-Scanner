# AI-FUSION Universal Scanner — v1.0 product specification

## Product decision
- Product name: AI-FUSION Universal Scanner.
- Main experience: one full-screen live camera with an integrated result/overlay layer. Feature controls are contextual chips or a compact bottom tool rail; do not force navigation away from the camera for routine scans.
- Research mode: BOTH. Run bundled/on-device analysis first; when internet is available and the user requests research, retrieve external sources and clearly distinguish sourced facts from model interpretation. Offline mode must remain useful.
- Design target: clean, readable scanner HUD; restrained indigo/blue accents; camera content remains dominant.

## Unified camera capabilities
1. Object detection and tracking — bounding boxes, stable track IDs, category/confidence where the detector supports them.
2. Object recognition — coarse built-in categories initially; custom local models for domain-specific labels later. Never invent an exact identity from a generic detector label.
3. 3D scanning — depth preview, point cloud, mesh, texture projection, OBJ/GLB/PLY export. Current monocular relative-depth output is a relief surface, not metric reconstruction. Multi-view pose estimation, alignment and fusion are separate milestones.
4. AI research — offline explanation from local model/knowledge; optional online research with citations, source timestamps and connectivity state.
5. OCR and document understanding — extract text from camera frames or selected images; preserve original image and editable text.
6. QR/barcode — decode supported symbologies and display parsed payload safely; do not auto-open links.
7. Spatial context — compass/orientation and optional GPS/map pin attached to a scan session. Location is opt-in and only requested when the user invokes location features.
8. Audio notes — optional microphone capture linked to a scan session; no background recording.
9. File intelligence — Android Photo Picker / Storage Access Framework for importing images, videos and documents; app-private storage for sessions and exports.

## Runtime architecture
- CameraX capture and analysis share a bounded latest-frame pipeline.
- A task router schedules only enabled modules and drops stale frames rather than queueing unbounded work.
- CPU is the compatibility baseline. GPU/NPU/ISP/DSP acceleration is capability-probed and optional; unsupported delegates fall back safely.
- Keep camera, ML inference, OCR and export off the main thread.
- Adapt frame size, inference cadence and mesh density to memory, thermal state and battery.
- Store scan sessions locally; no paid cloud/server is required for core scanning.
- Online research is an optional network feature, never a dependency for camera capture or local analysis.

## Permissions and privacy
- CAMERA: ask when entering live scanning.
- INTERNET: used only for online research.
- ACCESS_COARSE_LOCATION / ACCESS_FINE_LOCATION: request contextually only when the user enables a location tag/map feature.
- RECORD_AUDIO: request only when the user starts an audio note.
- Use Photo Picker and Storage Access Framework instead of broad storage permissions.
- Do not record audio or location in the background.

## Delivery phases
- Foundation: product identity, permissions declaration, core on-device vision dependencies.
- Next: wire object detector, OCR and barcode analyzers into the existing CameraX frame router and expose unified result models.
- Then: camera overlay/result panel, user-triggered online research, compass/location, audio notes and file import.
- Reconstruction track: validated depth model, multi-view pose/alignment/fusion, texture projection, metric calibration and device test matrix.

## Acceptance gates
- Camera preview remains responsive while optional analyzers run.
- No unbounded frame queue; stale frames are discarded.
- Each module reports unavailable/permission-needed/offline states explicitly.
- Online claims include source links; offline answers are labeled as local-model output.
- Export files reopen in independent 3D viewers.
- Build, unit tests, lint and on-device tests pass before a release is called complete.
