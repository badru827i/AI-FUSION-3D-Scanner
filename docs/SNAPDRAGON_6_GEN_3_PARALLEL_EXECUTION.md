# Snapdragon 6 Gen 3 Parallel Compute Engine

## Goal

Use the phone's heterogeneous compute resources instead of treating the CPU as the main inference engine:

- CPU: orchestration, camera/session state, task dispatch, result fusion and fallback.
- Qualcomm Hexagon: neural-network inference through QNN HTP when the Android runtime exposes a compatible device and the model graph is accepted.
- Adreno GPU: GPU inference or image-processing kernels through a verified GPU delegate/backend.
- Camera ISP: camera sensor processing before frames enter the app.
- System memory: bounded frame/result exchange; avoid copying full-resolution frames between every stage.

This is a capability-driven design. A chipset name alone is not proof that a particular app can execute a model on the NPU. Runtime probing and device testing remain mandatory.

## Proposed live pipeline

`Camera / ISP -> latest-frame slot -> task dispatcher`

The dispatcher may submit independent work from the same frame concurrently when the modules and memory budget allow:

| Work item | Preferred execution | Fallback |
| --- | --- | --- |
| Object detector (YOLOX) | Hexagon via QNN HTP, if verified | XNNPACK, NNAPI, CPU |
| Depth model | GPU or Hexagon, according to model/backend support | CPU |
| Resize, color conversion, optical flow | Adreno GPU where an efficient backend exists | CPU / platform image pipeline |
| OCR and QR | ML Kit's supported on-device runtime | Skip/defer under thermal pressure |
| Tracking and result fusion | CPU | CPU |

The table is a routing policy, not a claim that all listed accelerators are already integrated. ISP work is primarily performed by the camera platform before app-level inference.

## Scheduling rules

1. Keep one newest-frame slot per live stream; replace stale frames instead of building an unbounded queue.
2. Run independent capability jobs on bounded workers. Never start duplicate inference for a frame while the same module is still busy unless that module explicitly supports parallel sessions.
3. Prefer NPU for supported neural operators, GPU for supported parallel image/model workloads, and CPU for orchestration and unsupported operations.
4. Do not assume two backends can execute concurrently at full speed. They may contend for memory bandwidth, power and thermal budget.
5. Fuse results by frame timestamp. Discard late results that no longer match the current tracking window.
6. Adapt input resolution and inference cadence using measured latency, memory pressure, battery state and Android thermal status.
7. Keep CPU/XNNPACK as a reliable compatibility path.

## Backend integration

### Hexagon / QNN HTP

The Android detector path now attempts the Qualcomm standalone QNN plugin before the CPU-oriented paths:

- ONNX Runtime Android `1.30.0`.
- Qualcomm QNN plugin `com.qualcomm.qti:onnxruntime-android-qnn:2.9.0`.
- Qualcomm runtime `com.qualcomm.qti:qnn-runtime:2.53.0`.
- QNN attempt is restricted to Android API 27+ and ARM64.
- The app registers `QNNExecutionProvider`, probes `OrtEnvironment.epDevices`, and requests `backend_type=htp`.
- The detector disables ONNX Runtime CPU EP fallback for this QNN session. If the provider/device is missing or the graph cannot initialize without CPU fallback, it records the reason and tries the next backend.
- The optional `libcdsprpc.so` native-library declaration allows Qualcomm-capable Android builds to expose FastRPC without making that library mandatory on other phones.

The QNN label is selected only after the HTP session is created with CPU EP fallback disabled. It is still a runtime selection signal, not a replacement for on-device profiling or sustained inference validation. The Galaxy A27 5G has not yet been physically tested in this development environment.

### Adreno GPU

- Evaluate the TensorFlow Lite GPU delegate for compatible TFLite models and supported operators.
- Evaluate ONNX Runtime's GPU-capable Android path only when the required provider is actually packaged and supported.
- Do not describe NNAPI as a guaranteed Adreno route; NNAPI may select different vendor devices or fall back.
- Measure GPU delegate setup cost, frame latency, memory use and thermal behavior.

The depth model now prefers the TensorFlow Lite GPU delegate before NNAPI, allowing depth inference on the GPU while YOLOX detection is dispatched asynchronously through Vision Core's QNN HTP-first path. The GPU delegate is a generic TFLite GPU path; Adreno-specific hardware identity and sustained execution still need device-side confirmation. YOLOX falls back to XNNPACK/NNAPI/CPU if QNN HTP cannot initialize.

### CPU

- Keep XNNPACK/CPU as the compatibility path.
- Use a small bounded thread count so CPU preprocessing and orchestration remain responsive while accelerators run.

## Thermal and memory policy

- Android API 29+: read `PowerManager.currentThermalStatus` and register a thermal-status listener where available.
- Android API 26-28: use conservative frame-rate and memory policies without assuming the newer thermal API.
- Normal: allow detector plus one secondary model at the configured cadence.
- Moderate heat or memory pressure: reduce secondary-model cadence and image size.
- Severe heat: pause optional depth/OCR work, lower detector cadence and preserve camera responsiveness.
- Critical thermal state: stop optional inference and show a clear throttled state.

Thresholds must be tuned from device measurements; do not hardcode claims about safe temperatures or guaranteed FPS.

## Telemetry required on device

For each frame and capability, record:
- requested backend and actual backend/provider;
- inference duration and end-to-end frame age;
- dropped/replaced frame count;
- input dimensions and inference cadence;
- memory estimate and Android thermal status;
- provider initialization or delegate failure reason.

A developer diagnostics screen should show CPU, GPU, NPU and ISP as `available / active / not verified`, not as fabricated utilization percentages. Only show utilization if a trustworthy device API supplies it.

## Acceptance tests

1. Provider probe reports the actual available backends on the Galaxy A27 5G / Snapdragon 6 Gen 3.
2. A test model is run through QNN HTP and its provider assignment is verified from runtime diagnostics.
3. A compatible TFLite model is run through the Adreno GPU delegate and compared with CPU output within a defined tolerance.
4. Detector and depth tasks can overlap without unbounded queue growth or stale-result overlays.
5. Forced backend failures fall back to the next verified backend without crashing the camera.
6. Thermal throttling reduces optional work and recovers when the device cools.
7. Benchmark sustained FPS, p50/p95 latency, memory and thermal behavior over a repeatable device test; do not infer performance from chipset specifications.

## Implementation status (current branch)

Implemented in this branch:
- Vision Core dispatches independent requested capabilities to a bounded three-worker executor; provider fallback remains within each capability task.
- A pure thermal policy maps Android thermal status to a slower inference cadence and pauses inference at shutdown-level status.
- MainActivity reads Android thermal status on API 29+ and applies the adaptive cadence; older Android versions use the normal conservative baseline.
- Unit tests cover normal, severe, critical, low-RAM and maximum-cadence policy behavior.
- YOLOX now attempts Qualcomm QNN HTP first on Android API 27+ ARM64, then falls back to XNNPACK, NNAPI and CPU.
- The depth model now prefers the TFLite GPU delegate before NNAPI, so camera-frame depth work can overlap with asynchronous QNN detector work.
- QNN integration uses the official Android plugin helpers and optional FastRPC native-library declaration.
- Android minSdk is set to API 27 to match the standalone QNN Android plugin's manifest requirement.
- The scanner status line reports the selected detector runtime, selected depth delegate, CPU orchestration/fallback role, Android thermal status and camera capability summary without inventing utilization percentages.

Not yet verified:
- Full Android build and APK packaging after aligning minSdk with API 27.
- QNN HTP availability and real detector inference on the Galaxy A27 5G.
- Adreno hardware identity and sustained GPU delegate execution on the Galaxy A27 5G; the depth model now prefers TFLite GPU before NNAPI but has not been profiled on-device.
- Runtime backend telemetry, sustained device benchmarks and simultaneous end-to-end detection + depth validation.
- ISP telemetry; camera ISP remains managed by the camera platform.

Do not mark NPU or GPU acceleration as active until the corresponding device-side test and backend trace pass.
