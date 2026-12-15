package com.aifusion.scanner

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.firebase.auth.FirebaseAuth
import com.aifusion.scanner.vision.AdaptiveVisionPolicy
import com.aifusion.scanner.vision.DepthAiVisionModule
import com.aifusion.scanner.vision.VisionCapability
import com.aifusion.scanner.vision.VisionCore
import com.aifusion.scanner.vision.VisionRequest
import java.io.File
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Clean scanner activity.
 * There is deliberately no target selection, target locking or legacy tracker UI.
 * Camera frames are sampled automatically and sent through Vision Core + AI depth.
 */
class MainActivity : ComponentActivity() {
    private lateinit var previewView: PreviewView
    private lateinit var deviceStatus: TextView
    private lateinit var scanStatus: TextView
    private lateinit var coverageText: TextView
    private lateinit var scanButton: Button
    private lateinit var exportActions: LinearLayout
    private lateinit var profile: DeviceProfile
    private lateinit var cameraProvider: ProcessCameraProvider
    private lateinit var imageCapture: ImageCapture
    private lateinit var depthEngine: DepthAiEngine
    private lateinit var visionCore: VisionCore
    private lateinit var tracking: CameraTracking
    private lateinit var coverage: ScanCoverage
    private lateinit var session: ScanSession

    private val mainHandler = Handler(Looper.getMainLooper())
    private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val reconstructionExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private var scanning = false
    private var captureInFlight = false
    private var finishRequested = false
    private var reconstructing = false
    private var frameCount = 0
    private var currentResult: ScanResult? = null
    private var pendingExport: File? = null
    private var lastThermalCheckMs = 0L

    private val objExport = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) {
        exportTo(it)
    }
    private val glbExport = registerForActivityResult(ActivityResultContracts.CreateDocument("model/gltf-binary")) {
        exportTo(it)
    }
    private val plyExport = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {
        exportTo(it)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        previewView = findViewById(R.id.preview)
        deviceStatus = findViewById(R.id.deviceStatus)
        scanStatus = findViewById(R.id.scanStatus)
        coverageText = findViewById(R.id.coverageText)
        scanButton = findViewById(R.id.startScan)
        exportActions = findViewById(R.id.exportActions)

        val signedInUser = GoogleAuthConfig.auth(this).currentUser
        findViewById<TextView>(R.id.accountInfo).text =
            signedInUser?.email ?: signedInUser?.displayName ?: "Google account"
        findViewById<Button>(R.id.switchAccount).setOnClickListener {
            GoogleAuthConfig.auth(this).signOut()
            startActivity(Intent(this, GoogleLoginActivity::class.java))
            finish()
        }

        profile = SmartDeviceEngine.detect(this)
        tracking = CameraTracking(this, profile)
        coverage = ScanCoverage()
        session = ScanSession(this, profile)
        depthEngine = DepthAiEngine(this, profile)
        visionCore = VisionCore.create(this)
        visionCore.registerModule(DepthAiVisionModule(depthEngine))

        findViewById<Button>(R.id.exportObj).setOnClickListener {
            currentResult?.let { requestExport(it.obj, objExport) } ?: showStatus("Complete a scan first")
        }
        findViewById<Button>(R.id.exportGlb).setOnClickListener {
            currentResult?.let { requestExport(it.glb, glbExport) } ?: showStatus("Complete a scan first")
        }
        findViewById<Button>(R.id.exportPly).setOnClickListener {
            currentResult?.let { requestExport(it.ply, plyExport) } ?: showStatus("Complete a scan first")
        }

        scanButton.setOnClickListener {
            if (scanning) stopScan() else startScan()
        }

        deviceStatus.text = "AI-FUSION • " + SmartDeviceEngine.summary(profile) +
            " • Depth: " + depthEngine.backend
        exportActions.visibility = View.GONE
        requestCameraOrStart()
    }

    private fun requestCameraOrStart() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), CAMERA_PERMISSION_REQUEST)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == CAMERA_PERMISSION_REQUEST &&
            grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            showStatus("Camera permission is required to scan.")
        }
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                cameraProvider = providerFuture.get()
                val preview = Preview.Builder().build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                }
                imageCapture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setJpegQuality(if (profile.mode == ScanMode.LOW_RAM) 68 else 84)
                    .build()
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    imageCapture
                )
                showStatus("Camera ready • automatic object detection and depth")
            } catch (error: Throwable) {
                showStatus("Camera startup failed: " + (error.message ?: "unknown error"))
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun startScan() {
        if (reconstructing || !::imageCapture.isInitialized) return
        try {
            session.start()
        } catch (error: Throwable) {
            showStatus("Cannot create scan session: " + (error.message ?: "storage error"))
            return
        }
        scanning = true
        captureInFlight = false
        finishRequested = false
        frameCount = 0
        currentResult = null
        exportActions.visibility = View.GONE
        coverage.reset()
        tracking.start()
        scanButton.text = "Stop 3D Scan"
        coverageText.text = "0% coverage"
        showStatus("Automatic scan started • point camera at the object")
        captureNextFrame()
    }

    private fun captureNextFrame() {
        if (!scanning || captureInFlight || reconstructing) return
        captureInFlight = true
        val file = File(session.framesDir, "frame_%04d.jpg".format(frameCount))
        val options = ImageCapture.OutputFileOptions.Builder(file).build()

        try {
            imageCapture.takePicture(
                options,
                ContextCompat.getMainExecutor(this),
                object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                        if (!scanning && !finishRequested) {
                            file.delete()
                            captureInFlight = false
                            return
                        }
                        analyzeCapturedFrame(file)
                    }

                    override fun onError(exception: ImageCaptureException) {
                        captureInFlight = false
                        file.delete()
                        showStatus("Camera frame failed: " + (exception.message ?: "capture error"))
                        if (finishRequested) finishReconstruction()
                        else if (scanning) mainHandler.postDelayed({ captureNextFrame() }, 900L)
                    }
                }
            )
        } catch (error: Throwable) {
            captureInFlight = false
            file.delete()
            showStatus("Capture error: " + (error.message ?: "unknown error"))
            if (scanning) mainHandler.postDelayed({ captureNextFrame() }, 1200L)
        }
    }

    private fun analyzeCapturedFrame(file: File) {
        if (!file.isFile || file.length() == 0L) {
            onFrameProcessed(null, null)
            return
        }

        val options = BitmapFactory.Options().apply {
            inSampleSize = when (profile.mode) {
                ScanMode.LOW_RAM -> 4
                ScanMode.BALANCED -> 2
                ScanMode.PERFORMANCE -> 2
            }
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = BitmapFactory.decodeFile(file.absolutePath, options)
        if (bitmap == null) {
            onFrameProcessed(null, "Image decode failed")
            return
        }

        val snapshot = tracking.snapshot()
        session.recordFrame(file)
        session.recordTracking(frameCount, snapshot)
        coverage.update(snapshot)

        val thermal = currentThermalStatus()
        val policy = AdaptiveVisionPolicy.forThermalStatus(thermal)
        if (policy.pauseInference) {
            bitmap.recycle()
            onFrameProcessed(null, "AI paused to protect device temperature")
            return
        }

        val request = VisionRequest(
            capabilities = setOf(
                VisionCapability.OBJECT_DETECTION,
                VisionCapability.DEPTH_ESTIMATION
            ),
            minimumConfidence = 0.45f,
            rotationDegrees = 0
        )

        try {
            visionCore.process(bitmap, request) { result ->
                try {
                    val depth = result.depth
                    if (depth != null && depth.width > 1 && depth.height > 1) {
                        session.recordDepthMap(frameCount, depth.depth, depth.width, depth.height)
                    }
                    val objectSummary = if (result.detections.isEmpty()) {
                        "no object labels"
                    } else {
                        result.detections.take(3).joinToString { it.label }
                    }
                    val depthSummary = depth?.let { "depth " + it.inferenceMs + " ms • " + it.backend }
                        ?: "depth unavailable"
                    bitmap.recycle()
                    onFrameProcessed("$objectSummary • $depthSummary", result.errors[VisionCapability.DEPTH_ESTIMATION])
                } catch (error: Throwable) {
                    if (!bitmap.isRecycled) bitmap.recycle()
                    onFrameProcessed(null, error.message ?: "frame processing failed")
                }
            }
        } catch (error: Throwable) {
            if (!bitmap.isRecycled) bitmap.recycle()
            onFrameProcessed(null, error.message ?: "Vision Core unavailable")
        }
    }

    private fun onFrameProcessed(summary: String?, error: String?) {
        captureInFlight = false
        frameCount++
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            coverageText.text = coverage.percent().toString() + "% coverage"
            val detail = summary ?: (error ?: "frame stored")
            scanStatus.text = "Frames: $frameCount • $detail"
            if (finishRequested) {
                finishRequested = false
                finishReconstruction()
            } else if (scanning) {
                val baseDelay = if (profile.mode == ScanMode.LOW_RAM) 1800L else 1100L
                val thermalDelay = AdaptiveVisionPolicy.frameIntervalMs(
                    baseDelay,
                    currentThermalStatus(),
                    profile.mode == ScanMode.LOW_RAM
                )
                mainHandler.postDelayed({ captureNextFrame() }, thermalDelay)
            }
        }
    }

    private fun stopScan() {
        if (!scanning && !captureInFlight) return
        scanning = false
        tracking.stop()
        scanButton.isEnabled = false
        scanButton.text = "Finishing…"
        if (captureInFlight) {
            finishRequested = true
            showStatus("Finishing current AI frame…")
        } else {
            finishReconstruction()
        }
    }

    private fun finishReconstruction() {
        if (reconstructing) return
        scanning = false
        finishRequested = false
        tracking.stop()
        if (frameCount <= 0) {
            scanButton.isEnabled = true
            scanButton.text = "Start 3D Scan"
            showStatus("No usable frames captured • try again in better lighting")
            return
        }

        reconstructing = true
        scanButton.text = "Building 3D…"
        showStatus("Building depth surface from saved AI depth maps…")
        val count = frameCount
        reconstructionExecutor.execute {
            try {
                val result = session.buildResult(count)
                runOnUiThread {
                    reconstructing = false
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    currentResult = result
                    exportActions.visibility = View.VISIBLE
                    scanButton.isEnabled = true
                    scanButton.text = "Start New Scan"
                    showStatus("3D surface ready • OBJ / GLB / PLY • $count frames")
                    Toast.makeText(this, "3D files created", Toast.LENGTH_LONG).show()
                }
            } catch (error: Throwable) {
                runOnUiThread {
                    reconstructing = false
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    scanButton.isEnabled = true
                    scanButton.text = "Start New Scan"
                    showStatus("Reconstruction failed: " + (error.message ?: "depth map unavailable") +
                        " • original frames preserved")
                }
            }
        }
    }

    private fun currentThermalStatus(): Int {
        if (android.os.Build.VERSION.SDK_INT < 29) return 0
        return getSystemService(PowerManager::class.java)?.currentThermalStatus ?: 0
    }

    private fun requestExport(file: File, launcher: androidx.activity.result.ActivityResultLauncher<String>) {
        if (!file.isFile || file.length() == 0L) {
            showStatus("Export file missing • scan again")
            return
        }
        pendingExport = file
        launcher.launch(file.name)
    }

    private fun exportTo(uri: Uri?) {
        val source = pendingExport
        pendingExport = null
        if (uri == null) return
        if (source == null || !source.isFile) {
            showStatus("Export source no longer exists")
            return
        }
        reconstructionExecutor.execute {
            try {
                val output = contentResolver.openOutputStream(uri, "w")
                    ?: throw IOException("Cannot open selected destination")
                source.inputStream().use { input ->
                    output.use { destination -> input.copyTo(destination) }
                }
                runOnUiThread { showStatus("Saved " + source.name) }
            } catch (error: Throwable) {
                runOnUiThread { showStatus("Export failed: " + (error.message ?: "write error")) }
            }
        }
    }

    private fun showStatus(message: String) {
        if (::scanStatus.isInitialized) scanStatus.text = message
    }

    override fun onDestroy() {
        scanning = false
        finishRequested = false
        tracking.stop()
        mainHandler.removeCallbacksAndMessages(null)
        cameraExecutor.shutdownNow()
        reconstructionExecutor.shutdown()
        if (::visionCore.isInitialized) visionCore.close()
        if (::depthEngine.isInitialized) depthEngine.close()
        super.onDestroy()
    }

    companion object {
        private const val CAMERA_PERMISSION_REQUEST = 10
    }
}
