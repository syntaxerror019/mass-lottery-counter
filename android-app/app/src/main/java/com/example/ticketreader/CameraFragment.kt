package com.example.ticketreader

import android.Manifest
import android.animation.ValueAnimator
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.doOnLayout
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.navigation.fragment.findNavController
import com.example.ticketreader.databinding.FragmentCameraBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.max

class CameraFragment : Fragment() {

    private var _binding: FragmentCameraBinding? = null
    private val binding get() = _binding!!

    private val viewModel: ScanViewModel by activityViewModels()

    private lateinit var settingsRepository: SettingsRepository

    @Volatile
    private var settings = AppSettings()

    private var cameraExecutor: ExecutorService? = null
    private var captureExecutor: ExecutorService? = null

    private val detectorLock = Any()

    private var detector: YoloDetector? = null

    private var stillDetector: YoloDetector? = null

    private var imageCapture: ImageCapture? = null
    private lateinit var textRecognizer: TextRecognizer
    private var captureInProgress = false
    private var captureFailure: String? = null
    private var captureFailureUntil = 0L

    @Volatile
    private var guideViewWidth = 0
    @Volatile
    private var guideViewHeight = 0

    private var capturePulse: ValueAnimator? = null

    @Volatile
    private var fps = 0f
    private var lastFrameAt = 0L
    private var analyzedFrames = 0

    private data class LiveTarget(
        val detection: Detection,
        val imageWidth: Int,
        val imageHeight: Int,
        val at: Long
    )

    @Volatile
    private var lastLiveTarget: LiveTarget? = null

    private var analysisBitmap: Bitmap? = null
    private var rowBuffer: ByteBuffer? = null
    private var loggedImageFormat = false

    private val requestCameraPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                startCamera()
            } else {
                _binding?.statusHint?.text = "Camera permission is required"
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cameraExecutor = Executors.newSingleThreadExecutor()
        captureExecutor = Executors.newSingleThreadExecutor()
        textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentCameraBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        settingsRepository = SettingsRepository(requireContext())
        settings = settingsRepository.load()

        binding.previewView.scaleType = PreviewView.ScaleType.FILL_CENTER
        binding.root.keepScreenOn = settings.keepScreenOn
        binding.statsRow.visibility = if (settings.showStats) View.VISIBLE else View.GONE
        binding.engineDetail.visibility = if (settings.showStats) View.VISIBLE else View.GONE
        binding.statusHint.text = "Starting…"
        binding.subtitleView.text = "Point at the ticket number"

        binding.scanGuideView.doOnLayout { guideView ->
            guideViewWidth = guideView.width
            guideViewHeight = guideView.height
        }

        applyInsets()
        binding.bottomPanel.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (top != oldTop || bottom != oldBottom) updateCaptureButtonMargin()
        }
        refreshTally()

        binding.helpButton.setOnClickListener {
            findNavController().navigate(R.id.action_camera_to_about)
        }
        binding.settingsButton.setOnClickListener {
            findNavController().navigate(R.id.action_camera_to_settings)
        }
        binding.captureButton.setOnClickListener { captureTicket() }
        binding.finishButton.setOnClickListener {
            findNavController().navigate(R.id.action_camera_to_review)
        }
        binding.resetTallyButton.setOnClickListener { confirmResetTally() }

        loadDetector()
        ensureCameraPermission()
    }

    override fun onResume() {
        super.onResume()
        if (::settingsRepository.isInitialized) {
            val previous = settings
            val latest = settingsRepository.load()
            settings = latest
            val b = _binding ?: return
            b.root.keepScreenOn = latest.keepScreenOn
            b.statsRow.visibility = if (latest.showStats) View.VISIBLE else View.GONE
            b.engineDetail.visibility = if (latest.showStats) View.VISIBLE else View.GONE
            if (previous.modelSize != latest.modelSize ||
                previous.confidence != latest.confidence ||
                previous.acceleration != latest.acceleration
            ) {
                loadDetector()
            }
        }
        refreshTally()

        val added = viewModel.lastAdded ?: return
        viewModel.lastAdded = null
        val b = _binding ?: return
        val countText = resources.getQuantityString(
            R.plurals.ticket_count,
            viewModel.tally.count(),
            viewModel.tally.count()
        )
        Snackbar.make(b.root, "Added #${added.number} · \$${added.value} · $countText", Snackbar.LENGTH_LONG)
            .setAnchorView(b.bottomPanel)
            .setActionTextColor(ContextCompat.getColor(requireContext(), R.color.text_primary))
            .setAction("UNDO") {
                viewModel.tally.removeLast()
                refreshTally()
            }
            .show()
    }

    private fun refreshTally() {
        val b = _binding ?: return
        val count = viewModel.tally.count()
        val total = viewModel.tally.rollTotal()
        val countText = resources.getQuantityString(R.plurals.ticket_count, count, count)
        b.tallyValue.text = "\$" + String.format(Locale.US, "%,d", total)
        b.tallyCount.text = "$countText scanned"
    }

    private fun confirmResetTally() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Clear tally?")
            .setMessage("This removes all counted tickets.")
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton("Clear") { _, _ ->
                viewModel.tally.reset()
                refreshTally()
            }
            .show()
    }

    private fun loadDetector() {
        val b = _binding ?: return
        val modelAsset = SettingsRepository.modelAssetFor(settings.modelSize)
        val threadCount = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
        val newDetector = try {
            YoloDetector(
                requireContext(),
                YoloDetector.Config(
                    modelAsset = modelAsset,
                    inputSize = settings.modelSize,
                    confidenceThreshold = settings.confidence,
                    acceleration = settings.acceleration,
                    numThreads = threadCount
                )
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load detector", e)
            b.statusHint.text = "Model failed to load"
            b.subtitleView.text = "Try a different model in Settings"
            b.engineDetail.text = "—"
            return
        }

        synchronized(detectorLock) {
            detector?.close()
            detector = newDetector
        }
        val precision = if (modelAsset.contains("int8")) "INT8" else "FP32"
        b.engineDetail.text =
            "${newDetector.engineLabel} · ${settings.modelSize}px · $precision"
        b.statusHint.text = "Detector ready — scanning"
    }

    private fun ensureCameraPermission() {
        if (ContextCompat.checkSelfPermission(
                requireContext(),
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            requestCameraPermission.launch(Manifest.permission.CAMERA)
        }
    }

    private fun startCamera() {
        val context = context ?: return
        val executor = cameraExecutor ?: return
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)

        cameraProviderFuture.addListener({
            val b = _binding ?: return@addListener
            try {
                val provider = cameraProviderFuture.get()
                val aspectStrategy = AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY

                val preview = Preview.Builder()
                    .setResolutionSelector(
                        ResolutionSelector.Builder()
                            .setAspectRatioStrategy(aspectStrategy)
                            .build()
                    )
                    .build()
                    .also { it.setSurfaceProvider(b.previewView.surfaceProvider) }

                val analysisSize =
                    if (settings.modelSize <= 320) Size(480, 360) else Size(640, 480)
                val analysisSelector = ResolutionSelector.Builder()
                    .setAspectRatioStrategy(aspectStrategy)
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            analysisSize,
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                        )
                    )
                    .build()

                val imageAnalysis = ImageAnalysis.Builder()
                    .setResolutionSelector(analysisSelector)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()
                    .also { it.setAnalyzer(executor, ::analyzeImage) }

                val captureUseCase = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setResolutionSelector(
                        ResolutionSelector.Builder()
                            .setAspectRatioStrategy(aspectStrategy)
                            .build()
                    )
                    .build()

                provider.unbindAll()
                var boundCapture: ImageCapture? = null
                try {
                    provider.bindToLifecycle(
                        viewLifecycleOwner,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview,
                        imageAnalysis,
                        captureUseCase
                    ).also { boundCapture = captureUseCase }
                } catch (e: Exception) {
                    Log.w(TAG, "Three use cases unavailable, retrying without still capture", e)
                    provider.bindToLifecycle(
                        viewLifecycleOwner,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview,
                        imageAnalysis
                    )
                }
                imageCapture = boundCapture
                b.captureButton.isEnabled = boundCapture != null
                b.captureButton.alpha = if (boundCapture != null) 1f else 0.4f
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start camera", e)
                b.statusHint.text = "Camera error: ${e.message}"
            }
        }, ContextCompat.getMainExecutor(context))
    }

    private fun analyzeImage(imageProxy: ImageProxy) {
        val startedAt = SystemClock.elapsedRealtime()
        try {
            val copyStartNs = System.nanoTime()
            val source = imageToBitmap(imageProxy)
            val copyMs = (System.nanoTime() - copyStartNs) / 1_000_000
            val rotation = imageProxy.imageInfo.rotationDegrees

            val result = synchronized(detectorLock) {
                detector?.detect(source, rotation)
            } ?: return

            val roi = guideRoiInImage(result.imageWidth, result.imageHeight)
            val detections = result.detections.filter { detectionCenterIn(it, roi) }

            val now = SystemClock.elapsedRealtime()
            val liveTarget = detections.maxByOrNull { it.confidence }
            if (liveTarget != null) {
                lastLiveTarget = LiveTarget(liveTarget, result.imageWidth, result.imageHeight, now)
            } else if (lastLiveTarget?.let { now - it.at > 1500L } == true) {
                lastLiveTarget = null
            }
            val elapsed = (now - startedAt).toInt()
            if (lastFrameAt > 0L) {
                val instant = 1000f / (now - lastFrameAt).coerceAtLeast(1L)
                fps = if (fps <= 0f) instant else fps * 0.85f + instant * 0.15f
            }
            lastFrameAt = now
            val snapshotFps = fps
            val showStats = settings.showStats

            analyzedFrames++
            if (analyzedFrames <= 3 || analyzedFrames % 30 == 0) {
                Log.d(
                    TAG,
                    String.format(
                        Locale.US,
                        "fps=%.1f latency=%dms copy=%dms hits=%d",
                        snapshotFps,
                        elapsed,
                        copyMs,
                        detections.size
                    )
                )
            }

            _binding?.root?.post {
                val b = _binding ?: return@post
                b.overlayView.setResults(detections, result.imageWidth, result.imageHeight)

                if (showStats) {
                    b.fpsValue.text = "%.0f".format(snapshotFps)
                    b.latencyValue.text = "${elapsed}ms"
                    b.hitsValue.text = detections.size.toString()
                }

                val found = detections.isNotEmpty()
                val failure = captureFailure
                when {
                    found -> {
                        captureFailure = null
                        b.statusHint.text = "Hold steady"
                        b.subtitleView.text = "Locked on"
                    }
                    captureInProgress -> {
                        b.statusHint.text = "Looking for ticket number…"
                        b.subtitleView.text = "Hold still"
                    }
                    failure != null && System.currentTimeMillis() < captureFailureUntil -> {
                        b.statusHint.text = failure
                        b.subtitleView.text = "Try another angle"
                    }
                    else -> {
                        captureFailure = null
                        b.statusHint.text = "Searching…"
                        b.subtitleView.text = "Point at the ticket number"
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Frame analysis failed", e)
        } finally {
            imageProxy.close()
        }
    }

    private fun imageToBitmap(imageProxy: ImageProxy): Bitmap {
        if (!loggedImageFormat) {
            val plane = imageProxy.planes.firstOrNull()
            Log.d(
                TAG,
                "image format=${imageProxy.format} size=${imageProxy.width}x${imageProxy.height} " +
                    "planes=${imageProxy.planes.size} rowStride=${plane?.rowStride} " +
                    "pixelStride=${plane?.pixelStride} pos=${plane?.buffer?.position()} " +
                    "cap=${plane?.buffer?.capacity()}"
            )
            loggedImageFormat = true
        }
        if (imageProxy.format != PixelFormat.RGBA_8888 || imageProxy.planes.isEmpty()) {
            return imageProxy.toBitmap()
        }

        val width = imageProxy.width
        val height = imageProxy.height
        val plane = imageProxy.planes[0]
        val buffer = plane.buffer
        if (plane.pixelStride != 4) return imageProxy.toBitmap()

        val bitmap = ensureAnalysisBitmap(width, height)
        if (plane.rowStride == width * 4) {
            buffer.rewind()
            bitmap.copyPixelsFromBuffer(buffer)
        } else {
            val packed = ensureRowBuffer(width * height * 4)
            for (row in 0 until height) {
                buffer.position(row * plane.rowStride)
                buffer.limit(row * plane.rowStride + width * 4)
                packed.put(buffer)
            }
            packed.flip()
            bitmap.copyPixelsFromBuffer(packed)
        }
        return bitmap
    }

    private fun ensureAnalysisBitmap(width: Int, height: Int): Bitmap {
        val current = analysisBitmap
        if (current != null && !current.isRecycled &&
            current.width == width && current.height == height
        ) {
            return current
        }
        current?.recycle()
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            analysisBitmap = it
        }
    }

    private fun ensureRowBuffer(size: Int): ByteBuffer {
        val current = rowBuffer
        if (current == null || current.capacity() < size) {
            return ByteBuffer.allocateDirect(size)
                .order(ByteOrder.nativeOrder())
                .also { rowBuffer = it }
        }
        current.clear()
        return current
    }

    private fun captureTicket() {
        val b = _binding ?: return
        val capture = imageCapture
        val executor = captureExecutor
        if (capture == null || executor == null || captureInProgress) return

        val target = lastLiveTarget?.takeIf {
            SystemClock.elapsedRealtime() - it.at <= 2000L
        }
        captureInProgress = true
        captureFailure = null
        b.captureButton.isEnabled = false
        b.captureButton.alpha = 0.5f
        b.statusHint.text = "Looking for ticket number…"
        startCapturePulse()

        capture.takePicture(executor, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val rotation = image.imageInfo.rotationDegrees
                val still = try {
                    decodeCapture(image)
                } catch (e: Exception) {
                    Log.e(TAG, "Could not decode capture", e)
                    null
                } finally {
                    image.close()
                }
                if (still == null) {
                    failCapture("Could not capture")
                } else {
                    processStill(still, rotation, target)
                }
            }

            override fun onError(exception: ImageCaptureException) {
                Log.e(TAG, "Still capture failed", exception)
                failCapture("Could not capture")
            }
        })
    }

    private fun decodeCapture(image: ImageProxy): Bitmap? {
        if (image.format != ImageFormat.JPEG) return image.toBitmap()

        val buffer = image.planes.firstOrNull()?.buffer ?: return null
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 2000) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    private fun uprightBitmap(source: Bitmap, rotationDegrees: Int): Bitmap {
        val rotation = ((rotationDegrees % 360) + 360) % 360
        if (rotation == 0) return source
        val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
        val rotated = Bitmap.createBitmap(
            source,
            0,
            0,
            source.width,
            source.height,
            matrix,
            true
        )
        if (rotated !== source) source.recycle()
        return rotated
    }

    private fun cropForOcr(source: Bitmap, detection: Detection): Bitmap {
        val padX = detection.width * 0.10f
        val padY = detection.height * 0.10f

        val left = (detection.x1 - padX).coerceIn(0f, source.width - 1f).toInt()
        val top = (detection.y1 - padY).coerceIn(0f, source.height - 1f).toInt()
        val right = (detection.x2 + padX)
            .coerceIn(left + 1f, source.width.toFloat())
            .toInt()
        val bottom = (detection.y2 + padY)
            .coerceIn(top + 1f, source.height.toFloat())
            .toInt()

        return scaleCropForOcr(
            Bitmap.createBitmap(source, left, top, right - left, bottom - top)
        )
    }

    private fun scaleCropForOcr(crop: Bitmap): Bitmap {
        val scale = (1400f / max(crop.width, crop.height)).coerceIn(0.05f, 3f)
        if (scale in 0.99f..1.01f) return crop

        val scaled = Bitmap.createScaledBitmap(
            crop,
            (crop.width * scale).toInt().coerceAtLeast(1),
            (crop.height * scale).toInt().coerceAtLeast(1),
            true
        )
        if (scaled !== crop) crop.recycle()
        return scaled
    }

    private fun obtainStillDetector(): YoloDetector? {
        synchronized(detectorLock) {
            val live = detector
            if (settings.modelSize >= 416) return live
            stillDetector?.let { return it }

            val ctx = context ?: return live
            val created = try {
                YoloDetector(
                    ctx,
                    YoloDetector.Config(
                        modelAsset = "ticket_yolo11n_416.onnx",
                        inputSize = 416,
                        confidenceThreshold = settings.confidence,
                        acceleration = settings.acceleration,
                        numThreads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
                    )
                )
            } catch (e: Exception) {
                Log.e(TAG, "Failed to load still detector", e)
                null
            }
            stillDetector = created
            return created ?: live
        }
    }

    private fun guideRoiInImage(imageWidth: Int, imageHeight: Int): RectF {
        val normalized = normalizedGuideRoi(imageWidth, imageHeight)
        val viewWidth = guideViewWidth
        val viewHeight = guideViewHeight
        if (viewWidth <= 0 || viewHeight <= 0) return normalized

        val guide = ScanGuideView.guideRectFor(viewWidth, viewHeight)
        val scale = max(viewWidth / imageWidth.toFloat(), viewHeight / imageHeight.toFloat())
        val offsetX = (viewWidth - imageWidth * scale) / 2f
        val offsetY = (viewHeight - imageHeight * scale) / 2f

        val left = ((guide.left - offsetX) / scale).coerceIn(0f, imageWidth - 1f)
        val top = ((guide.top - offsetY) / scale).coerceIn(0f, imageHeight - 1f)
        val right = ((guide.right - offsetX) / scale).coerceIn(left + 1f, imageWidth.toFloat())
        val bottom = ((guide.bottom - offsetY) / scale).coerceIn(top + 1f, imageHeight.toFloat())
        if (right - left < 2f || bottom - top < 2f) return normalized
        return RectF(left, top, right, bottom)
    }

    private fun normalizedGuideRoi(imageWidth: Int, imageHeight: Int): RectF =
        RectF(
            imageWidth * 0.26f,
            imageHeight * 0.35f,
            imageWidth * 0.74f,
            imageHeight * 0.57f
        )

    private fun detectionCenterIn(detection: Detection, roi: RectF): Boolean {
        val cx = (detection.x1 + detection.x2) / 2f
        val cy = (detection.y1 + detection.y2) / 2f
        return cx in roi.left..roi.right && cy in roi.top..roi.bottom
    }

    private fun guideCropForImage(source: Bitmap): Bitmap {
        val roi = guideRoiInImage(source.width, source.height)
        val left = roi.left.toInt().coerceIn(0, source.width - 1)
        val top = roi.top.toInt().coerceIn(0, source.height - 1)
        val right = roi.right.toInt().coerceIn(left + 1, source.width)
        val bottom = roi.bottom.toInt().coerceIn(top + 1, source.height)
        return Bitmap.createBitmap(source, left, top, right - left, bottom - top)
    }

    private fun processStill(source: Bitmap, rotationDegrees: Int, target: LiveTarget?) {
        val upright = uprightBitmap(source, rotationDegrees)
        var guideRegion: Bitmap? = null
        var ocrCrop: Bitmap? = null
        try {
            val roi = guideRoiInImage(upright.width, upright.height)
            val expected = target?.scaledTo(upright.width, upright.height)

            guideRegion = guideCropForImage(upright)
            val guideCandidates = detectionsIn(guideRegion, STILL_GUIDE_CONFIDENCE)
                .map { it.offset(roi.left, roi.top) }
            val fullCandidates = detectionsIn(
                upright,
                STILL_FRAME_CONFIDENCE,
                expandedRoi(roi, 0.10f)
            )

            val best = chooseStillCandidate(guideCandidates, fullCandidates, expected)
            Log.d(
                TAG,
                "still=${upright.width}x${upright.height} target=${expected != null} " +
                    "guide=${guideCandidates.size} full=${fullCandidates.size} chosen=${best != null}"
            )
            if (best == null) {
                failCapture("Not quite — line up the number in the box and tap again")
                return
            }

            val crop = cropForOcr(upright, best)
            ocrCrop = crop
            recognize(crop)
        } catch (e: Exception) {
            Log.e(TAG, "Still processing failed", e)
            ocrCrop?.takeIf { !it.isRecycled }?.recycle()
            failCapture("Could not read ticket")
        } finally {
            if (!upright.isRecycled) upright.recycle()
            guideRegion?.takeIf { !it.isRecycled && it !== ocrCrop }?.recycle()
        }
    }

    private fun chooseStillCandidate(
        guideCandidates: List<Detection>,
        fullCandidates: List<Detection>,
        expected: Detection?
    ): Detection? {
        val candidates = guideCandidates + fullCandidates
        if (expected != null) {
            val matching = candidates.filter { matchesExpected(it, expected) }
            if (matching.isNotEmpty()) return matching.maxByOrNull { it.confidence }
            return expected
        }
        return guideCandidates.maxByOrNull { it.confidence }
            ?: fullCandidates.maxByOrNull { it.confidence }
    }

    private fun matchesExpected(candidate: Detection, expected: Detection): Boolean {
        val expectedCx = (expected.x1 + expected.x2) / 2f
        val expectedCy = (expected.y1 + expected.y2) / 2f
        val candidateCx = (candidate.x1 + candidate.x2) / 2f
        val candidateCy = (candidate.y1 + candidate.y2) / 2f
        val tolerance = max(expected.width, expected.height) * 0.85f
        return kotlin.math.abs(candidateCx - expectedCx) <= tolerance &&
            kotlin.math.abs(candidateCy - expectedCy) <= tolerance
    }

    private fun detectionsIn(
        source: Bitmap,
        threshold: Float,
        roi: RectF? = null
    ): List<Detection> {
        val result = synchronized(detectorLock) {
            obtainStillDetector()?.detect(source, 0, threshold)
        } ?: return emptyList()
        return result.detections.filter { roi == null || detectionCenterIn(it, roi) }
    }

    private fun LiveTarget.scaledTo(width: Int, height: Int): Detection {
        val scaleX = width.toFloat() / imageWidth.coerceAtLeast(1)
        val scaleY = height.toFloat() / imageHeight.coerceAtLeast(1)
        val d = detection
        return Detection(
            x1 = d.x1 * scaleX,
            y1 = d.y1 * scaleY,
            x2 = d.x2 * scaleX,
            y2 = d.y2 * scaleY,
            confidence = d.confidence
        )
    }

    private fun Detection.offset(dx: Float, dy: Float): Detection =
        copy(x1 = x1 + dx, y1 = y1 + dy, x2 = x2 + dx, y2 = y2 + dy)

    private fun expandedRoi(roi: RectF, fraction: Float): RectF {
        val padX = roi.width() * fraction
        val padY = roi.height() * fraction
        return RectF(roi.left - padX, roi.top - padY, roi.right + padX, roi.bottom + padY)
    }

    private fun recognize(crop: Bitmap) {
        val input = InputImage.fromBitmap(crop, 0)
        textRecognizer.process(input)
            .addOnSuccessListener { text ->
                if (!isAdded || _binding == null) {
                    crop.recycle()
                    return@addOnSuccessListener
                }
                val parsed = TicketNumberParser.parse(text, crop.width, crop.height)
                finishScan(parsed, crop, text.text)
            }
            .addOnFailureListener { e ->
                Log.e(TAG, "OCR failed", e)
                if (!isAdded || _binding == null) {
                    crop.recycle()
                    return@addOnFailureListener
                }
                finishScan(null, crop, null)
            }
    }

    private fun finishScan(parsed: ParsedTicket?, crop: Bitmap, rawText: String?) {
        if (!isAdded || _binding == null) {
            crop.recycle()
            return
        }
        viewModel.pendingScan = PendingScan(
            countedNumber = parsed?.countedNumber,
            readNumber = parsed?.readNumber,
            crop = crop,
            rawText = rawText
        )
        resetCaptureUi()
        findNavController().navigate(R.id.action_camera_to_value)
    }

    private fun resetCaptureUi() {
        captureInProgress = false
        stopCapturePulse()
        val b = _binding ?: return
        b.captureButton.isEnabled = imageCapture != null
        b.captureButton.alpha = if (imageCapture != null) 1f else 0.4f
    }

    private fun startCapturePulse() {
        stopCapturePulse()
        val button = _binding?.captureButton ?: return
        capturePulse = ValueAnimator.ofFloat(1f, 1.14f).apply {
            duration = 420L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            addUpdateListener { animation ->
                val scale = animation.animatedValue as Float
                button.scaleX = scale
                button.scaleY = scale
            }
            start()
        }
    }

    private fun stopCapturePulse() {
        capturePulse?.cancel()
        capturePulse = null
        _binding?.captureButton?.apply {
            scaleX = 1f
            scaleY = 1f
        }
    }

    private fun failCapture(message: String) {
        captureFailure = message
        captureFailureUntil = System.currentTimeMillis() + 4000L
        val b = _binding ?: return
        b.root.post {
            val current = _binding ?: return@post
            if (!isAdded) return@post
            resetCaptureUi()
            current.statusHint.text = message
            Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun applyInsets() {
        val b = _binding ?: return
        val topBarParams = b.topBar.layoutParams as ViewGroup.MarginLayoutParams
        val bottomParams = b.bottomPanel.layoutParams as ViewGroup.MarginLayoutParams

        val baseTop = topBarParams.topMargin
        val baseBottom = bottomParams.bottomMargin

        ViewCompat.setOnApplyWindowInsetsListener(b.root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())

            b.topBar.layoutParams = (b.topBar.layoutParams as ViewGroup.MarginLayoutParams).apply {
                topMargin = baseTop + bars.top
            }
            b.bottomPanel.layoutParams =
                (b.bottomPanel.layoutParams as ViewGroup.MarginLayoutParams).apply {
                    bottomMargin = baseBottom + bars.bottom
                }
            b.captureButton.post { updateCaptureButtonMargin() }
            insets
        }
        ViewCompat.requestApplyInsets(b.root)
    }

    private fun updateCaptureButtonMargin() {
        val b = _binding ?: return
        val panel = b.bottomPanel
        if (panel.height <= 0) return
        val panelParams = panel.layoutParams as ViewGroup.MarginLayoutParams
        val desired = panel.height + panelParams.bottomMargin + dp(12)
        val captureParams = b.captureButton.layoutParams as ViewGroup.MarginLayoutParams
        if (captureParams.bottomMargin != desired) {
            captureParams.bottomMargin = desired
            b.captureButton.layoutParams = captureParams
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroyView() {
        synchronized(detectorLock) {
            detector?.close()
            detector = null
            stillDetector?.close()
            stillDetector = null
        }
        stopCapturePulse()
        analysisBitmap?.recycle()
        analysisBitmap = null
        rowBuffer = null
        imageCapture = null
        captureInProgress = false
        _binding = null
        super.onDestroyView()
    }

    override fun onDestroy() {
        captureExecutor?.shutdown()
        captureExecutor = null
        if (::textRecognizer.isInitialized) {
            textRecognizer.close()
        }
        cameraExecutor?.shutdown()
        cameraExecutor = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "CameraFragment"
        private const val STILL_GUIDE_CONFIDENCE = 0.10f
        private const val STILL_FRAME_CONFIDENCE = 0.05f
    }
}
