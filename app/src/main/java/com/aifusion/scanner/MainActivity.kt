package com.aifusion.scanner

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.util.Size
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import com.aifusion.scanner.vision.VisionCapability
import com.aifusion.scanner.vision.VisionCore
import com.aifusion.scanner.vision.VisionRequest
import com.aifusion.scanner.vision.DepthAiVisionModule
import com.aifusion.scanner.vision.AdaptiveVisionPolicy

class MainActivity : ComponentActivity() {
    private lateinit var previewView: PreviewView
    private lateinit var deviceStatus: TextView
    private lateinit var scanStatus: TextView
    private lateinit var startButton: Button
    private lateinit var trackingLockButton: Button
    private lateinit var miniPreview: Scan3DPreviewView
    private lateinit var trackingOverlay: TrackingOverlayView
    private lateinit var hologramOverlay: HologramAnalysisOverlayView
    private lateinit var denseTrackingView: TrackingPointsView
    private lateinit var denseTrackingButton: Button
    private lateinit var visionModeButton: Button
    private lateinit var visionOverlay: VisionOverlayView
    private lateinit var visionCore: VisionCore
    @Volatile private var visionCapability = VisionCapability.OBJECT_DETECTION
    private var lastVisionMs = 0L
    private lateinit var exportActions: LinearLayout
    private lateinit var exportObjButton: Button
    private lateinit var exportGlbButton: Button
    private lateinit var exportPlyButton: Button
    @Volatile private var denseTrackingMode = false
    @Volatile private var lockSelectionArmed = false
    @Volatile private var lockRequested = false
    private val objectTracker = ObjectTracker()
    private val dataRouter = RealtimeDataRouter()
    @Volatile private var pendingTargetX: Float? = null
    @Volatile private var pendingTargetY: Float? = null
    private var currentResult: ScanResult? = null
    private var pendingExportFile: File? = null
    private val objExportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) {
        handleExportResult(it)
    }
    private val glbExportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("model/gltf-binary")) {
        handleExportResult(it)
    }
    private val plyExportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {
        handleExportResult(it)
    }
    private lateinit var coverageText: TextView
    private lateinit var profile: DeviceProfile
    private lateinit var imageCapture: ImageCapture
    private lateinit var imageAnalysis: ImageAnalysis
    private val previewHandler = Handler(Looper.getMainLooper())
    private val aiExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private var lastPreviewMs = 0L
    private lateinit var tracker: CameraTracking
    private lateinit var coverage: ScanCoverage
    private lateinit var scanSession: ScanSession
    private lateinit var depthAi: DepthAiEngine
    private val temporalDepth = TemporalDepthFilter()
    private var scanning = false
    private var frameCount = 0
    @Volatile private var captureInFlight = false
    private var finishRequested = false
    private var consecutiveCaptureErrors = 0
    private var reconstructing = false
    private val exportExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val visionModelExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val depthLock = Any()
    private var latestDepthData: FloatArray? = null
    private var latestDepthWidth = 0
    private var latestDepthHeight = 0
    private var latestDepthElapsedMs = 0L
    @Volatile private var detectorBackendLabel = "YOLOX loading"
    private var lastComputeStatusText = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        // Automatic vision pipeline and simplified scanner controls.
        findViewById<Button>(R.id.openMap).setOnClickListener {
            startActivity(Intent(this, LiveMapActivity::class.java))
        }
        trackingLockButton = findViewById(R.id.trackingLock)
        trackingLockButton.visibility = View.GONE
        findViewById<Button>(R.id.denseTrackingButton).visibility = View.GONE
        findViewById<Button>(R.id.visionModeButton).visibility = View.GONE
        findViewById<TrackingOverlayView>(R.id.trackingOverlay).isClickable = false
        previewView = findViewById(R.id.preview)
        deviceStatus = findViewById(R.id.deviceStatus)
        scanStatus = findViewById(R.id.scanStatus)
        startButton = findViewById(R.id.startScan)
        trackingLockButton = findViewById(R.id.trackingLock)
        exportActions = findViewById(R.id.exportActions)
        exportObjButton = findViewById(R.id.exportObj)
        exportGlbButton = findViewById(R.id.exportGlb)
        exportPlyButton = findViewById(R.id.exportPly)
        exportActions.visibility = View.GONE
        exportObjButton.setOnClickListener {
            val result = currentResult
            if (result == null) scanStatus.text = "Finish a scan first"
            else requestExport(result.obj, objExportLauncher)
        }
        exportGlbButton.setOnClickListener {
            val result = currentResult
            if (result == null) scanStatus.text = "Finish a scan first"
            else requestExport(result.glb, glbExportLauncher)
        }
        exportPlyButton.setOnClickListener {
            val result = currentResult
            if (result == null) scanStatus.text = "Finish a scan first"
            else requestExport(result.ply, plyExportLauncher)
        }
        trackingLockButton.setOnClickListener {
            if (objectTracker.isActive()) {
                objectTracker.clear()
                lockSelectionArmed = false
                lockRequested = false
                pendingTargetX = null
                pendingTargetY = null
                trackingOverlay.clearTarget()
                hologramOverlay.updateTarget(0.5f, 0.5f, false)
                trackingLockButton.text = "Lock Target"
                scanStatus.text = "Tracking unlocked • tap a target, then lock it again"
            } else if (!scanning) {
                scanStatus.text = "Start 3D Scan before locking a target"
            } else if (pendingTargetX != null && pendingTargetY != null) {
                lockRequested = true
                lockSelectionArmed = false
                trackingLockButton.text = "Locking…"
                scanStatus.text = "Lock requested • checking target features…"
            } else {
                lockSelectionArmed = true
                trackingLockButton.text = "Tap Object…"
                scanStatus.text = "Lock mode ready • tap the object area on the mesh"
            }
        }
        miniPreview = findViewById(R.id.miniPreview)
        miniPreview.visibility = View.GONE
        trackingOverlay = findViewById(R.id.trackingOverlay)
        visionOverlay = findViewById(R.id.visionOverlay)
        visionModeButton = findViewById(R.id.visionModeButton)
        visionModeButton.setOnClickListener {
            visionCapability = when (visionCapability) {
                VisionCapability.OBJECT_DETECTION -> VisionCapability.TEXT_RECOGNITION
                VisionCapability.TEXT_RECOGNITION -> VisionCapability.BARCODE_SCANNING
                else -> VisionCapability.OBJECT_DETECTION
            }
            visionModeButton.text = when (visionCapability) {
                VisionCapability.OBJECT_DETECTION -> "VISION: DETECT"
                VisionCapability.TEXT_RECOGNITION -> "VISION: OCR"
                else -> "VISION: QR"
            }
            lastVisionMs = 0L
            visionOverlay.clearResult()
            scanStatus.text = "Vision mode • " + visionModeButton.text
        }
        hologramOverlay = findViewById(R.id.hologramOverlay)
        denseTrackingView = findViewById(R.id.denseTrackingView)
        denseTrackingButton = findViewById(R.id.denseTrackingButton)
        denseTrackingView.visibility = View.GONE
        denseTrackingButton.setOnClickListener {
            denseTrackingMode = true
            lastPreviewMs = 0L
            denseTrackingView.visibility = View.VISIBLE
            denseTrackingButton.visibility = View.GONE
            scanStatus.text = "Dense tracking active • extracting live image features"
        }
        denseTrackingView.onClose = {
            denseTrackingMode = false
            denseTrackingView.visibility = View.GONE
            denseTrackingView.clearPoints()
            denseTrackingButton.visibility = View.VISIBLE
            scanStatus.text = if (scanning) "3D scan running" else "Camera ready • point at the object"
        }
        trackingOverlay.onTargetSelected = { x, y ->
            pendingTargetX = x
            pendingTargetY = y
            if (scanning && lockSelectionArmed) {
                lockSelectionArmed = false
                lockRequested = true
                trackingLockButton.text = "Locking…"
                scanStatus.text = "Target selected • locking on the next analyzed frame"
            } else {
                trackingLockButton.text = "Lock Target"
                scanStatus.text = if (scanning) {
                    "Target selected • press Lock Target to confirm"
                } else {
                    "Start 3D Scan first, then select and lock a target"
                }
            }
        }
        coverageText = findViewById(R.id.coverageText)
        coverageText.visibility = View.GONE

        profile = SmartDeviceEngine.detect(this)
        tracker = CameraTracking(this, profile)
        coverage = ScanCoverage()
        scanSession = ScanSession(this, profile)
        depthAi = DepthAiEngine(this, profile)
        visionCore = VisionCore.create(this)
        visionCore.registerModule(DepthAiVisionModule(depthAi))
        // Keep the larger ONNX runtime off constrained devices; ML Kit remains available there.
        if (profile.mode != ScanMode.LOW_RAM) {
            visionModelExecutor.execute {
                val yoloModule = runCatching { com.aifusion.scanner.vision.YoloXNanoModule(this) }.getOrNull()
                if (yoloModule != null) {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            visionCore.registerModule(yoloModule)
                            detectorBackendLabel = yoloModule.runtimeLabel
                            refreshComputeStatus()
                        } else {
                            yoloModule.close()
                        }
                    }
                } else {
                    detectorBackendLabel = "ML Kit fallback (YOLOX unavailable)"
                    runOnUiThread { if (!isFinishing && !isDestroyed) refreshComputeStatus() }
                }
            }
        } else {
            detectorBackendLabel = "ML Kit (low-RAM profile)"
        }
        hologramOverlay.setLowPowerMode(profile.mode == ScanMode.LOW_RAM)

        refreshComputeStatus()
        startButton.setOnClickListener { if (!scanning) startScan() else finishScan() }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 10)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 10 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) startCamera()
        else scanStatus.text = "Camera permission is required for 3D scanning."
    }

    private fun currentThermalStatus(): Int {
        if (android.os.Build.VERSION.SDK_INT < 29) return 0
        return getSystemService(PowerManager::class.java)?.currentThermalStatus ?: 0
    }

    private fun thermalStatusLabel(status: Int): String = when (status) {
        0 -> "normal"
        1 -> "light"
        2 -> "moderate"
        3 -> "severe"
        4 -> "critical"
        5 -> "emergency"
        else -> "shutdown"
    }

    /**
     * Report selected runtimes, not guessed hardware utilization. QNN HTP is shown
     * only when the QNN session initialized with CPU EP fallback disabled.
     */
    private fun refreshComputeStatus() {
        if (!::deviceStatus.isInitialized || !::profile.isInitialized || !::depthAi.isInitialized) return
        val thermal = thermalStatusLabel(currentThermalStatus())
        val npuStatus = if (detectorBackendLabel.contains("QNN HTP", ignoreCase = true)) {
            "QNN HTP selected"
        } else {
            "not selected (" + detectorBackendLabel + ")"
        }
        val status = "AI-FUSION • " + SmartDeviceEngine.summary(profile) +
            " • NPU: " + npuStatus +
            " • Depth backend: " + depthAi.backend +
            " • CPU: orchestration/fallback" +
            " • Thermal: " + thermal +
            " • " + CameraCapabilityProbe.summary(this)
        if (status != lastComputeStatusText) {
            lastComputeStatusText = status
            deviceStatus.text = status
        }
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build().also { it.surfaceProvider = previewView.surfaceProvider }
            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setJpegQuality(if (profile.mode == ScanMode.LOW_RAM) 65 else 85)
                .build()
            imageAnalysis = ImageAnalysis.Builder()
                .setTargetResolution(if (profile.mode == ScanMode.LOW_RAM) Size(480, 360) else Size(640, 480))
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setImageQueueDepth(1)
                .build()
                .also { analysis ->
                    analysis.setAnalyzer(aiExecutor) { image -> analyzeLiveFrame(image) }
                }
            provider.unbindAll()
            provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageCapture, imageAnalysis)
            scanStatus.text = "Camera ready • point at the object • " + CameraCapabilityProbe.summary(this)
        }, ContextCompat.getMainExecutor(this))
    }

    private fun startScan() {
        if (reconstructing || captureInFlight) return
        try {
            scanSession.start()
        } catch (t: Throwable) {
            scanStatus.text = "Cannot start scan: " + (t.message ?: "storage unavailable")
            return
        }
        scanning = true
        visionOverlay.visibility = View.GONE
        denseTrackingMode = false
        denseTrackingView.visibility = View.GONE
        denseTrackingView.clearPoints()
        currentResult = null
        exportActions.visibility = View.GONE
        lockSelectionArmed = false
        lockRequested = false
        pendingTargetX = null
        pendingTargetY = null
        hologramOverlay.setActive(true)
        finishRequested = false
        frameCount = 0
        lastPreviewMs = 0L
        consecutiveCaptureErrors = 0
        synchronized(depthLock) {
            latestDepthData = null
            latestDepthWidth = 0
            latestDepthHeight = 0
            latestDepthElapsedMs = 0L
        }
        coverage.reset()
        miniPreview.clear()
        miniPreview.visibility = View.VISIBLE
        previewView.visibility = View.INVISIBLE
        denseTrackingButton.visibility = View.GONE
        coverageText.visibility = View.GONE
        tracker.start()
        objectTracker.clear()
        lockSelectionArmed = false
        lockRequested = false
        pendingTargetX = null
        pendingTargetY = null
        trackingOverlay.clearTarget()
        trackingLockButton.text = "Lock Target"
        temporalDepth.reset()
        startButton.isEnabled = true
        startButton.text = "Stop 3D Scan"
        coverageText.text = "0% covered • LIVE"
        scanStatus.text = "Live mesh • " + depthAi.backend + " • tap a point on the mesh to lock • frames: 0"
        captureFrame()
    }

    private fun captureFrame() {
        if (!scanning || captureInFlight) return
        captureInFlight = true
        val file = File(scanSession.framesDir, "frame_%04d.jpg".format(frameCount))
        val options = ImageCapture.OutputFileOptions.Builder(file).build()
        try {
            imageCapture.takePicture(options, ContextCompat.getMainExecutor(this),
                object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                        captureInFlight = false
                        consecutiveCaptureErrors = 0
                        if (finishRequested) {
                            if (file.exists()) recordCapturedFrame(file)
                            finishRequested = false
                            finalizeScan()
                            return
                        }
                        if (!scanning) {
                            file.delete()
                            return
                        }
                        recordCapturedFrame(file)
                        if (scanning) {
                            val delay = if (profile.mode == ScanMode.LOW_RAM) 1200L else 850L
                            previewHandler.postDelayed({ captureFrame() }, delay)
                        }
                    }

                    override fun onError(exception: ImageCaptureException) {
                        captureInFlight = false
                        file.delete()
                        handleCaptureFailure(exception.message ?: "camera capture failed")
                    }
                })
        } catch (t: Throwable) {
            captureInFlight = false
            file.delete()
            handleCaptureFailure(t.message ?: "camera capture failed")
        }
    }

    private fun recordCapturedFrame(file: File) {
        if (!file.exists() || file.length() == 0L) {
            scanStatus.text = "Empty camera frame skipped"
            return
        }
        val snapshot = tracker.snapshot()
        if (snapshot.quality == "TOO_FAST") {
            file.delete()
            scanStatus.text = "Move slower • frame skipped • tracking"
            return
        }

        val frameIndex = frameCount
        scanSession.recordFrame(file)
        scanSession.recordTracking(frameIndex, snapshot)
        val depthSnapshot = synchronized(depthLock) {
            val data = latestDepthData
            if (data != null && latestDepthElapsedMs > 0L &&
                SystemClock.elapsedRealtime() - latestDepthElapsedMs <= 4000L) {
                Triple(data.copyOf(), latestDepthWidth, latestDepthHeight)
            } else null
        }
        var depthSaved = false
        var depthSaveError: String? = null
        if (depthSnapshot != null) {
            try {
                scanSession.recordDepthMap(frameIndex, depthSnapshot.first, depthSnapshot.second, depthSnapshot.third)
                depthSaved = true
            } catch (t: Throwable) {
                depthSaveError = t.message
            }
        }
        frameCount++
        coverage.update(snapshot)
        coverageText.text = coverage.percent().toString() + "% covered"
        scanStatus.text = when {
            depthSaved -> "Captured • depth map saved • " + coverage.guidance() + " • frames: " + frameCount
            depthSnapshot == null -> "Captured • waiting for stable AI depth • frames: " + frameCount
            else -> "Frame saved • depth map could not be stored" +
                (depthSaveError?.let { ": " + it } ?: "") + " • frames: " + frameCount
        }
    }

    private fun handleCaptureFailure(message: String) {
        if (finishRequested) {
            finishRequested = false
            finalizeScan()
            return
        }
        if (!scanning) return
        consecutiveCaptureErrors++
        scanStatus.text = "Camera capture failed (" + consecutiveCaptureErrors + "): " + message
        if (consecutiveCaptureErrors >= 5) {
            scanning = false
            scanStatus.text = "Camera capture repeatedly failed • preserving saved frames"
            finishScan()
            return
        }
        val exponent = (consecutiveCaptureErrors - 1).coerceIn(0, 3)
        val retryDelay = minOf(4000L, 500L * (1L shl exponent))
        previewHandler.postDelayed({ captureFrame() }, retryDelay)
    }

    private fun analyzeLiveFrame(image: ImageProxy) {
        refreshComputeStatus()
        val now = SystemClock.elapsedRealtime()
        val interval = when {
            profile.mode == ScanMode.LOW_RAM -> if (denseTrackingMode) 900L else 1200L
            denseTrackingMode -> 300L
            scanning -> 650L
            else -> 750L
        }
        if (now - lastPreviewMs < interval) {
            image.close()
            return
        }
        lastPreviewMs = now
        val processingStartNs = SystemClock.elapsedRealtimeNanos()
        val bitmap = imageToBitmap(image)
        image.close()
        if (bitmap == null) return
        submitVisionFrame(bitmap)
        if (denseTrackingMode) denseTrackingView.submitFrame(bitmap)
        if (!scanning) {
            bitmap.recycle()
            return
        }

        val requestX = pendingTargetX
        val requestY = pendingTargetY
        if (lockRequested && requestX != null && requestY != null) {
            val framePoint = previewPointToFrame(requestX, requestY, bitmap.width, bitmap.height)
            objectTracker.lock(bitmap, framePoint.first, framePoint.second)
            lockRequested = false
            pendingTargetX = null
            pendingTargetY = null
            val lockCreated = objectTracker.isActive()
            runOnUiThread {
                if (scanning && lockCreated) {
                    trackingLockButton.text = "Unlock Target"
                    scanStatus.text = "Target locked • confirming visual match…"
                } else if (scanning) {
                    trackingLockButton.text = "Lock Target"
                    scanStatus.text = "Target could not be locked • tap a textured edge"
                }
            }
        }
        val track = objectTracker.update(bitmap)
        val objectLockActive = objectTracker.isActive()
        val previewTrack = framePointToPreview(track.x, track.y, bitmap.width, bitmap.height)
        runOnUiThread { if (scanning) hologramOverlay.updateTarget(previewTrack.first, previewTrack.second, track.tracked) }
        runOnUiThread {
            if (scanning && track.tracked) {
                trackingOverlay.setTarget(previewTrack.first, previewTrack.second, active = true)
            } else if (scanning && objectTracker.isActive()) {
                trackingOverlay.setTracking(false)
                if (track.misses >= 3) {
                    scanStatus.text = "Tracking limited • keep the target visible while AI searches"
                }
            }
        }

        val snapshot = tracker.snapshot()
        if (snapshot.quality == "TOO_FAST") {
            val motionBlock = dataRouter.publish(
                frameWidth = bitmap.width,
                frameHeight = bitmap.height,
                tracking = snapshot,
                target = track,
                depth = null,
                inferenceMs = 0L,
                processingMs = (SystemClock.elapsedRealtimeNanos() - processingStartNs) / 1_000_000L
            )
            bitmap.recycle()
            runOnUiThread {
                if (scanning) scanStatus.text = "Move slower • motion packet #${motionBlock.sequence} • AI depth paused"
            }
            return
        }

        try {
            val result = depthAi.estimate(bitmap)
            val stableDepth = temporalDepth.filter(
                result.depth,
                result.width,
                result.height,
                snapshot.motion,
                snapshot.quality
            )
            val dataBlock = dataRouter.publish(
                frameWidth = bitmap.width,
                frameHeight = bitmap.height,
                tracking = snapshot,
                target = track,
                depth = RoutedDepthData(
                    values = stableDepth,
                    width = result.width,
                    height = result.height,
                    capturedAtElapsedMs = SystemClock.elapsedRealtime()
                ),
                inferenceMs = result.inferenceMs,
                processingMs = (SystemClock.elapsedRealtimeNanos() - processingStartNs) / 1_000_000L
            )
            if (scanning) synchronized(depthLock) {
                latestDepthData = dataBlock.depth?.values?.copyOf()
                latestDepthWidth = dataBlock.depth?.width ?: 0
                latestDepthHeight = dataBlock.depth?.height ?: 0
                latestDepthElapsedMs = dataBlock.depth?.capturedAtElapsedMs ?: 0L
            }
            val routedDepth = dataBlock.depth
            val depthBitmap = depthToBitmap(routedDepth?.values ?: stableDepth, result.width, result.height)
            bitmap.recycle()
            runOnUiThread {
                if (scanning) {
                    coverage.update(dataBlock.tracking)
                    miniPreview.setDepthPreview(
                        depthBitmap,
                        coverage,
                        dataBlock.target?.x ?: 0.5f,
                        dataBlock.target?.y ?: 0.5f,
                        objectLockActive,
                        dataBlock.target?.tracked == true
                    )
                    coverageText.visibility = View.VISIBLE
                    coverageText.text = coverage.percent().toString() + "% • " +
                        dataBlock.processingMs + "ms pipeline"
                    scanStatus.text = "AI Depth " + dataBlock.sequence + " • " +
                        dataBlock.inferenceMs + "ms inference • " + dataRouter.stats().latestAgeMs + "ms packet age"
                } else {
                    depthBitmap.recycle()
                }
            }
        } catch (t: Throwable) {
            val fallbackBlock = dataRouter.publish(
                frameWidth = bitmap.width,
                frameHeight = bitmap.height,
                tracking = snapshot,
                target = track,
                depth = null,
                inferenceMs = 0L,
                processingMs = (SystemClock.elapsedRealtimeNanos() - processingStartNs) / 1_000_000L
            )
            bitmap.recycle()
            runOnUiThread {
                if (scanning) scanStatus.text = "Depth fallback • packet " + fallbackBlock.sequence +
                    " • " + (t.message ?: "inference unavailable")
            }
        }
    }

    /**
     * Feed a small owned bitmap copy to Vision Core. Camera/depth processing can recycle
     * the original immediately; ML Kit owns the copy until its asynchronous callback.
     */
    private fun submitVisionFrame(source: Bitmap) {
        val now = SystemClock.elapsedRealtime()
        val baseInterval = when {
            profile.mode == ScanMode.LOW_RAM -> 1600L
            visionCapability != VisionCapability.OBJECT_DETECTION -> 1400L
            else -> 850L
        }
        val powerManager = getSystemService(PowerManager::class.java)
        val thermalStatus = if (android.os.Build.VERSION.SDK_INT >= 29) {
            powerManager?.currentThermalStatus ?: 0
        } else {
            0
        }
        val workPolicy = AdaptiveVisionPolicy.forThermalStatus(thermalStatus)
        if (workPolicy.pauseInference) return
        val interval = AdaptiveVisionPolicy.frameIntervalMs(
            baseInterval,
            thermalStatus,
            profile.mode == ScanMode.LOW_RAM
        )
        if (now - lastVisionMs < interval) return
        lastVisionMs = now

        val frameWidth = source.width
        val frameHeight = source.height
        val input = try {
            source.copy(Bitmap.Config.ARGB_8888, false)
        } catch (t: Throwable) {
            null
        } ?: return

        try {
            visionCore.process(
                input,
                VisionRequest(
                    capabilities = setOf(
                        VisionCapability.OBJECT_DETECTION,
                        VisionCapability.TEXT_RECOGNITION,
                        VisionCapability.BARCODE_SCANNING
                    ),
                    minimumConfidence = 0.35f,
                    rotationDegrees = 0
                )
            ) { result ->
                if (!input.isRecycled) input.recycle()
                if (isFinishing || isDestroyed) return@process
                visionOverlay.setResult(result, frameWidth, frameHeight)
                if (!scanning) {
                    val summary = result.detections.size.toString() + " objects • " +
                        result.text.size.toString() + " text • " +
                        result.barcodes.size.toString() + " QR/barcodes"
                    scanStatus.text = "AI Auto • " + summary + " • " +
                        result.processingTimeMs + "ms"
                }
            }
        } catch (t: Throwable) {
            if (!input.isRecycled) input.recycle()
            if (!isFinishing && !isDestroyed) {
                runOnUiThread { scanStatus.text = "Vision Core • " + (t.message ?: "inference error") }
            }
        }
    }

    private fun depthToBitmap(depth: FloatArray, width: Int, height: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(width * height)
        for (i in pixels.indices) {
            val v = (depth[i].coerceIn(0f, 1f) * 255f).toInt()
            pixels[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        return bitmap
    }

    private fun imageToBitmap(image: ImageProxy): Bitmap? {
        if (image.format != ImageFormat.YUV_420_888) return null
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0) return null

        // YUV_420_888 planes may have padded row strides and interleaved chroma.
        // Read each plane using its own strides instead of assuming contiguous data.
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]
        val yBuffer = yPlane.buffer.duplicate()
        val uBuffer = uPlane.buffer.duplicate()
        val vBuffer = vPlane.buffer.duplicate()
        val nv21 = ByteArray(width * height + 2 * ((width + 1) / 2) * ((height + 1) / 2))
        val yBase = yBuffer.position()
        var target = 0
        for (row in 0 until height) {
            val rowBase = yBase + row * yPlane.rowStride
            for (col in 0 until width) {
                nv21[target++] = yBuffer.get(rowBase + col * yPlane.pixelStride)
            }
        }

        val chromaWidth = (width + 1) / 2
        val chromaHeight = (height + 1) / 2
        val uBase = uBuffer.position()
        val vBase = vBuffer.position()
        for (row in 0 until chromaHeight) {
            val uRow = uBase + row * uPlane.rowStride
            val vRow = vBase + row * vPlane.rowStride
            for (col in 0 until chromaWidth) {
                nv21[target++] = vBuffer.get(vRow + col * vPlane.pixelStride)
                nv21[target++] = uBuffer.get(uRow + col * uPlane.pixelStride)
            }
        }

        val out = ByteArrayOutputStream()
        YuvImage(nv21, ImageFormat.NV21, width, height, null)
            .compressToJpeg(
                Rect(0, 0, width, height),
                if (profile.mode == ScanMode.LOW_RAM) 40 else 50,
                out
            )
        val bytes = out.toByteArray()
        val opts = BitmapFactory.Options().apply {
            // Keep enough image detail for live Vision Core detection while remaining
            // adaptive on low-memory phones. Depth AI resizes internally to its model input.
            inSampleSize = if (profile.mode == ScanMode.LOW_RAM) 4 else 2
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        val rotationDegrees = image.imageInfo.rotationDegrees % 360
        if (rotationDegrees == 0) return decoded
        val matrix = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
        val upright = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        if (upright !== decoded) decoded.recycle()
        return upright
    }

    /**
     * PreviewView uses FILL_CENTER. Convert touch coordinates into the visible
     * camera-frame rectangle so target locking matches the pixels seen on screen.
     */
    private fun previewPointToFrame(x: Float, y: Float, frameWidth: Int, frameHeight: Int): Pair<Float, Float> {
        val viewWidth = previewView.width.coerceAtLeast(1).toFloat()
        val viewHeight = previewView.height.coerceAtLeast(1).toFloat()
        val frameAspect = frameWidth.coerceAtLeast(1).toFloat() / frameHeight.coerceAtLeast(1).toFloat()
        val viewAspect = viewWidth / viewHeight
        return when {
            frameAspect > viewAspect -> {
                val visibleFraction = (viewAspect / frameAspect).coerceIn(0.01f, 1f)
                (0.5f + (x - 0.5f) * visibleFraction).coerceIn(0f, 1f) to y.coerceIn(0f, 1f)
            }
            frameAspect < viewAspect -> {
                val visibleFraction = (frameAspect / viewAspect).coerceIn(0.01f, 1f)
                x.coerceIn(0f, 1f) to (0.5f + (y - 0.5f) * visibleFraction).coerceIn(0f, 1f)
            }
            else -> x.coerceIn(0f, 1f) to y.coerceIn(0f, 1f)
        }
    }

    /** Convert tracker coordinates back into the on-screen FILL_CENTER overlay space. */
    private fun framePointToPreview(x: Float, y: Float, frameWidth: Int, frameHeight: Int): Pair<Float, Float> {
        val viewWidth = previewView.width.coerceAtLeast(1).toFloat()
        val viewHeight = previewView.height.coerceAtLeast(1).toFloat()
        val frameAspect = frameWidth.coerceAtLeast(1).toFloat() / frameHeight.coerceAtLeast(1).toFloat()
        val viewAspect = viewWidth / viewHeight
        return when {
            frameAspect > viewAspect -> {
                val visibleFraction = (viewAspect / frameAspect).coerceIn(0.01f, 1f)
                (0.5f + (x - 0.5f) / visibleFraction).coerceIn(0f, 1f) to y.coerceIn(0f, 1f)
            }
            frameAspect < viewAspect -> {
                val visibleFraction = (frameAspect / viewAspect).coerceIn(0.01f, 1f)
                x.coerceIn(0f, 1f) to (0.5f + (y - 0.5f) / visibleFraction).coerceIn(0f, 1f)
            }
            else -> x.coerceIn(0f, 1f) to y.coerceIn(0f, 1f)
        }
    }

    private fun requestExport(file: File, launcher: ActivityResultLauncher<String>) {
        if (!file.isFile || file.length() <= 0L) {
            scanStatus.text = "Export file is missing • scan again"
            return
        }
        pendingExportFile = file
        launcher.launch(file.name)
    }

    private fun handleExportResult(uri: Uri?) {
        val source = pendingExportFile
        pendingExportFile = null
        if (uri == null) return
        if (source == null || !source.isFile) {
            scanStatus.text = "Export source no longer exists"
            return
        }
        exportExecutor.execute {
            try {
                val output = contentResolver.openOutputStream(uri, "w")
                    ?: throw IOException("Cannot open selected destination")
                source.inputStream().use { input ->
                    output.use { destination -> input.copyTo(destination) }
                }
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        scanStatus.text = "Exported " + source.name
                        Toast.makeText(this, "Saved " + source.name, Toast.LENGTH_LONG).show()
                    }
                }
            } catch (t: Throwable) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        scanStatus.text = "Export failed • " + (t.message ?: "write error")
                    }
                }
            }
        }
    }

    private fun finishScan() {
        if (reconstructing) return
        scanning = false
        lockSelectionArmed = false
        lockRequested = false
        pendingTargetX = null
        pendingTargetY = null
        hologramOverlay.setActive(false)
        trackingLockButton.text = "Lock Target"
        if (captureInFlight) {
            finishRequested = true
            tracker.stop()
            objectTracker.clear()
            trackingOverlay.clearTarget()
            temporalDepth.reset()
            startButton.isEnabled = false
            startButton.text = "Finishing…"
            scanStatus.text = "Finishing current camera frame…"
            return
        }
        finalizeScan()
    }

    private fun finalizeScan() {
        scanning = false
        denseTrackingMode = false
        denseTrackingView.visibility = View.GONE
        denseTrackingView.clearPoints()
        denseTrackingButton.visibility = View.VISIBLE
        hologramOverlay.setActive(false)
        tracker.stop()
        temporalDepth.reset()
        objectTracker.clear()
        trackingOverlay.clearTarget()
        trackingLockButton.text = "Lock Target"
        miniPreview.setCompleted()
        finishRequested = false

        if (frameCount <= 0) {
            visionOverlay.visibility = View.VISIBLE
            reconstructing = false
            startButton.isEnabled = true
            startButton.text = "Start 3D Scan"
            miniPreview.clear()
            previewView.visibility = View.VISIBLE
            denseTrackingButton.visibility = View.VISIBLE
            scanStatus.text = "No frames saved • improve lighting and try again"
            return
        }

        reconstructing = true
        visionOverlay.visibility = View.GONE
        currentResult = null
        exportActions.visibility = View.GONE
        startButton.isEnabled = false
        startButton.text = "Building 3D…"
        scanStatus.text = "Saved " + frameCount + " frames • building depth mesh…"
        val savedFrameCount = frameCount
        val savedCoverage = coverage.percent()
        exportExecutor.execute {
            try {
                val result = scanSession.buildResult(savedFrameCount)
                runOnUiThread {
                    reconstructing = false
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    startButton.isEnabled = true
                    startButton.text = "Start 3D Scan"
                    currentResult = result
                    exportActions.visibility = View.VISIBLE
                    scanStatus.text = "Model ready • OBJ / GLB / PLY • " + savedFrameCount +
                        " frames • " + savedCoverage + "% guide coverage"
                    Toast.makeText(this, "Created 3D files: " + result.name + " • tap an export button to save", Toast.LENGTH_LONG).show()
                }
            } catch (t: Throwable) {
                runOnUiThread {
                    reconstructing = false
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    startButton.isEnabled = true
                    startButton.text = "Start 3D Scan"
                    currentResult = null
                    exportActions.visibility = View.GONE
                    scanStatus.text = "Frames preserved • mesh export failed: " +
                        (t.message ?: "AI depth unavailable")
                    Toast.makeText(this, "Scan saved, but no valid depth mesh was exported", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onDestroy() {
        scanning = false
        denseTrackingMode = false
        denseTrackingView.clearPoints()
        hologramOverlay.setActive(false)
        tracker.stop()
        temporalDepth.reset()
        objectTracker.clear()
        trackingOverlay.clearTarget()
        previewHandler.removeCallbacksAndMessages(null)
        exportExecutor.shutdownNow()
        visionModelExecutor.shutdownNow()
        aiExecutor.shutdownNow()
        depthAi.close()
        visionCore.close()
        miniPreview.clear()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Android API")
    override fun onBackPressed() {
        if (scanning) finishScan() else super.onBackPressed()
    }
}
