# Snapdragon 6 Gen 3 Parallel Compute Engine

## Goal

Use the phone's heterogeneous compute resources instead of treating the CPU as the main inference engine:

- CPU: orchestration, camera/session state, task dispatch, result fusion and fallback.
- Qualcomm Hexagon: neural-network inference through a verified Qualcomm QNN backend when the device runtime exposes a compatible backend.
- Adreno GPU: GPU inference or image-processing kernels through a verified GPU delegate/backend.
- Camera ISP: camera sensor processing before frames enter the app.
- System memory: bounded frame/result exchange; avoid copying full-resolution frames between every stage.

This is a capability-driven design. A Snapdragon 6 Gen 3 product brief identifies Hexagon AI hardware, but the Android app must still probe the installed driver/runtime. A chipset name alone is not proof that a particular app can execute a model on the NPU.

## Proposed live pipeline

`Camera / ISP -> latest-frame slot -> task dispatcher`

The dispatcher may submit independent work from the same frame concurrently when the modules and memory budget allow:

| Work item | Preferred execution | Fallback |
| --- | --- | --- |
| Object detector (YOLOX or replacement) | Hexagon via QNN, if verified | Adreno GPU delegate, then CPU/XNNPACK |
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

## Backend integration gates

### Hexagon / QNN

- Add a QNN execution provider only after confirming the exact ONNX Runtime/QNN package, ABI, QNN libraries and Qualcomm driver are compatible with the target phone.
- Probe provider availability at runtime and run a small model warm-up/inference.
- Record the actual provider used; a successful session creation alone is not sufficient proof that every graph node ran on the NPU.
- Inspect execution-provider partitioning/fallback so unsupported operators do not silently move most of the graph to CPU.
- If the QNN runtime or driver is missing/incompatible, report NPU unavailable and continue safely.

### Adreno GPU

- Evaluate the TensorFlow Lite GPU delegate for compatible TFLite models and supported operators.
- Evaluate ONNX Runtime's GPU-capable Android path only when the required provider is actually packaged and supported.
- Do not describe NNAPI as a guaranteed Adreno route; NNAPI may select different vendor devices or fall back.
- Measure GPU delegate setup cost, frame latency, memory use and thermal behavior.

### CPU

- Keep XNNPACK/CPU as the baseline and final fallback.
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
2. A test model is run through QNN and its provider assignment is verified from runtime diagnostics.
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

Not yet implemented or verified:
- Qualcomm QNN / Hexagon execution provider and actual NPU graph placement.
- Verified Adreno delegate execution for the object detector. The existing MiDaS depth engine already tries NNAPI and then the TFLite GPU delegate, but NNAPI does not prove NPU use.
- Runtime backend telemetry, sustained device benchmarks and simultaneous end-to-end detection + depth validation on the Galaxy A27 5G.
- ISP telemetry; camera ISP remains managed by the camera platform.

The current YOLOX ONNX path still attempts XNNPACK and then best-effort NNAPI/CPU according to its existing adapter. Do not label XNNPACK as NPU or GPU execution.
