package com.example.ticketreader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.util.Log
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Detection result in the coordinate space of the upright camera image (pixels).
 */
data class DetectionResult(
    val detections: List<Detection>,
    val imageWidth: Int,
    val imageHeight: Int,
    val preprocessMs: Long = 0,
    val inferenceMs: Long = 0,
    val postprocessMs: Long = 0
)

/**
 * YOLO11n ticket-number detector backed by ONNX Runtime.
 *
 * Supported acceleration:
 *  - AUTO  : XNNPACK (CPU acceleration), falls back to plain CPU
 *  - NNAPI : device NPU/DSP where available, falls back to XNNPACK/CPU
 *  - CPU   : plain ONNX Runtime CPU kernels
 *
 * Model contract: input float32 [1,3,S,S] (RGB, 0..1, letterboxed with gray 114)
 *                 output float32 [1,5,N]  (cx, cy, w, h, confidence)
 *
 * Preprocessing (rotation + letterbox) is fused into a single draw so no
 * intermediate bitmaps are allocated per frame.
 */
class YoloDetector(
    context: Context,
    private val config: Config
) : Closeable {

    data class Config(
        val modelAsset: String,
        val inputSize: Int,
        val confidenceThreshold: Float,
        val iouThreshold: Float = 0.45f,
        val acceleration: Acceleration = Acceleration.AUTO,
        val numThreads: Int = defaultThreadCount()
    ) {
        companion object {
            fun defaultThreadCount(): Int =
                Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
        }
    }

    companion object {
        private const val TAG = "YoloDetector"
        private const val PAD_VALUE = 114
    }

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val inputName: String

    @Volatile
    var engineLabel: String = "CPU"
        private set

    private var frameCounter = 0

    private val inputSize = config.inputSize
    private val inputShape = longArrayOf(1, 3, inputSize.toLong(), inputSize.toLong())
    private val inputBuffer: FloatBuffer =
        ByteBuffer.allocateDirect(3 * inputSize * inputSize * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
    private val inputPlanes = FloatArray(3 * inputSize * inputSize)
    private val channelLut = FloatArray(256) { it / 255f }

    private val paddedBitmap =
        Bitmap.createBitmap(inputSize, inputSize, Bitmap.Config.ARGB_8888)
    private val paddedCanvas = Canvas(paddedBitmap)
    private val drawPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val pixels = IntArray(inputSize * inputSize)

    private val rotationMatrix = Matrix()
    private val sourceBounds = RectF()
    private val transform = Matrix()

    init {
        val modelBytes = context.assets.open(config.modelAsset).use { it.readBytes() }
        val built = buildSession(modelBytes)
        session = built.first
        engineLabel = built.second
        inputName = session.inputNames.iterator().next()
        warmUp()
    }

    /**
     * Runs detection on a raw camera bitmap, applying the given clockwise
     * rotation so the network sees an upright frame.
     */
    fun detect(
        source: Bitmap,
        rotationDegrees: Int,
        confidenceThreshold: Float = config.confidenceThreshold
    ): DetectionResult {
        val sourceWidth = source.width
        val sourceHeight = source.height
        val rotation = ((rotationDegrees % 360) + 360) % 360

        // Rotate around the source center, then read the resulting bounds.
        rotationMatrix.reset()
        rotationMatrix.postRotate(rotation.toFloat(), sourceWidth / 2f, sourceHeight / 2f)
        sourceBounds.set(0f, 0f, sourceWidth.toFloat(), sourceHeight.toFloat())
        rotationMatrix.mapRect(sourceBounds)

        val uprightWidth = sourceBounds.width()
        val uprightHeight = sourceBounds.height()

        val letterScale = min(inputSize / uprightWidth, inputSize / uprightHeight)
        val padX = (inputSize - uprightWidth * letterScale) / 2f
        val padY = (inputSize - uprightHeight * letterScale) / 2f

        transform.set(rotationMatrix)
        transform.postScale(letterScale, letterScale)
        transform.postTranslate(
            padX - sourceBounds.left * letterScale,
            padY - sourceBounds.top * letterScale
        )

        val drawStartNs = System.nanoTime()
        paddedCanvas.drawColor(Color.rgb(PAD_VALUE, PAD_VALUE, PAD_VALUE))
        paddedCanvas.drawBitmap(source, transform, drawPaint)
        val drawMs = (System.nanoTime() - drawStartNs) / 1_000_000

        val pixelsStartNs = System.nanoTime()
        paddedBitmap.getPixels(pixels, 0, inputSize, 0, 0, inputSize, inputSize)
        val pixelsMs = (System.nanoTime() - pixelsStartNs) / 1_000_000

        val fillStartNs = System.nanoTime()
        fillInputBuffer()
        val fillMs = (System.nanoTime() - fillStartNs) / 1_000_000

        val inferenceStartNs = System.nanoTime()
        OnnxTensor.createTensor(env, inputBuffer, inputShape).use { input ->
            session.run(mapOf(inputName to input)).use { result ->
                val inferenceMs = (System.nanoTime() - inferenceStartNs) / 1_000_000
                val postStartNs = System.nanoTime()
                @Suppress("UNCHECKED_CAST")
                val prediction = result.get(0).value as Array<Array<FloatArray>>
                val detections = postProcess(
                    prediction[0],
                    letterScale,
                    padX,
                    padY,
                    uprightWidth.roundToInt(),
                    uprightHeight.roundToInt(),
                    confidenceThreshold
                )
                val postprocessMs = (System.nanoTime() - postStartNs) / 1_000_000
                logTimings(drawMs, pixelsMs, fillMs, inferenceMs, postprocessMs)
                return DetectionResult(
                    detections = detections,
                    imageWidth = uprightWidth.roundToInt(),
                    imageHeight = uprightHeight.roundToInt(),
                    preprocessMs = drawMs + pixelsMs + fillMs,
                    inferenceMs = inferenceMs,
                    postprocessMs = postprocessMs
                )
            }
        }
    }

    private fun logTimings(
        drawMs: Long,
        pixelsMs: Long,
        fillMs: Long,
        inferenceMs: Long,
        postprocessMs: Long
    ) {
        frameCounter++
        if (frameCounter <= 3 || frameCounter % 30 == 0) {
            val preprocessMs = drawMs + pixelsMs + fillMs
            Log.d(
                TAG,
                "engine=$engineLabel draw=${drawMs}ms px=${pixelsMs}ms fill=${fillMs}ms " +
                    "pre=${preprocessMs}ms infer=${inferenceMs}ms post=${postprocessMs}ms " +
                    "total=${preprocessMs + inferenceMs + postprocessMs}ms"
            )
        }
    }

    private fun fillInputBuffer() {
        val pixelCount = inputSize * inputSize
        val plane = inputPlanes
        val lut = channelLut

        var i = 0
        while (i < pixelCount) {
            val p = pixels[i]
            plane[i] = lut[(p shr 16) and 0xFF]
            plane[i + pixelCount] = lut[(p shr 8) and 0xFF]
            plane[i + 2 * pixelCount] = lut[p and 0xFF]
            i++
        }

        inputBuffer.rewind()
        inputBuffer.put(plane)
        inputBuffer.rewind()
    }

    private fun postProcess(
        prediction: Array<FloatArray>,
        scale: Float,
        padX: Float,
        padY: Float,
        sourceWidth: Int,
        sourceHeight: Int,
        confidenceThreshold: Float
    ): List<Detection> {
        val count = prediction[0].size
        val candidates = ArrayList<Detection>(32)
        val maxX = sourceWidth.toFloat()
        val maxY = sourceHeight.toFloat()

        for (i in 0 until count) {
            val confidence = prediction[4][i]
            if (confidence < confidenceThreshold) continue

            val cx = prediction[0][i]
            val cy = prediction[1][i]
            val w = prediction[2][i]
            val h = prediction[3][i]

            val x1 = ((cx - w / 2f) - padX) / scale
            val y1 = ((cy - h / 2f) - padY) / scale
            val x2 = ((cx + w / 2f) - padX) / scale
            val y2 = ((cy + h / 2f) - padY) / scale

            candidates.add(
                Detection(
                    x1 = x1.coerceIn(0f, maxX),
                    y1 = y1.coerceIn(0f, maxY),
                    x2 = x2.coerceIn(0f, maxX),
                    y2 = y2.coerceIn(0f, maxY),
                    confidence = confidence
                )
            )
        }
        return nonMaxSuppression(candidates)
    }

    private fun nonMaxSuppression(candidates: List<Detection>): List<Detection> {
        val sorted = candidates.sortedByDescending { it.confidence }
        val suppressed = BooleanArray(sorted.size)
        val kept = ArrayList<Detection>()

        for (i in sorted.indices) {
            if (suppressed[i]) continue
            val a = sorted[i]
            kept.add(a)
            for (j in i + 1 until sorted.size) {
                if (!suppressed[j] && intersectionOverUnion(a, sorted[j]) > config.iouThreshold) {
                    suppressed[j] = true
                }
            }
        }
        return kept
    }

    private fun intersectionOverUnion(a: Detection, b: Detection): Float {
        val interLeft = max(a.x1, b.x1)
        val interTop = max(a.y1, b.y1)
        val interRight = min(a.x2, b.x2)
        val interBottom = min(a.y2, b.y2)

        val interWidth = (interRight - interLeft).coerceAtLeast(0f)
        val interHeight = (interBottom - interTop).coerceAtLeast(0f)
        val intersection = interWidth * interHeight
        if (intersection <= 0f) return 0f

        val union = a.width * a.height + b.width * b.height - intersection
        return if (union <= 0f) 0f else intersection / union
    }

    private fun buildSession(modelBytes: ByteArray): Pair<OrtSession, String> {
        if (config.acceleration == Acceleration.NNAPI) {
            try {
                val session = createSession(modelBytes, intraThreads = 1) { addNnapi() }
                return session to "NNAPI"
            } catch (e: Exception) {
                Log.w(TAG, "NNAPI unavailable, trying XNNPACK", e)
            }
        }
        if (config.acceleration != Acceleration.CPU) {
            try {
                val threads = config.numThreads
                // XNNPACK owns its own pthread pool. Keep ORT's intra-op pool
                // single-threaded so the two pools don't fight for cores.
                val session = createSession(modelBytes, intraThreads = 1) {
                    addXnnpack(mapOf("intra_op_num_threads" to threads.toString()))
                }
                return session to "XNNPACK · ${threads}t"
            } catch (e: Exception) {
                Log.w(TAG, "XNNPACK unavailable, falling back to CPU", e)
            }
        }
        val session = createSession(modelBytes, intraThreads = config.numThreads) { }
        return session to "CPU · ${config.numThreads}t"
    }

    private inline fun createSession(
        modelBytes: ByteArray,
        intraThreads: Int,
        provider: OrtSession.SessionOptions.() -> Unit
    ): OrtSession {
        val options = OrtSession.SessionOptions()
        return try {
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            options.setIntraOpNumThreads(intraThreads)
            options.setInterOpNumThreads(1)
            options.setMemoryPatternOptimization(true)
            options.setCPUArenaAllocator(true)
            options.provider()
            env.createSession(modelBytes, options)
        } finally {
            options.close()
        }
    }

    private fun warmUp() {
        try {
            val startNs = System.nanoTime()
            repeat(3) { fillInputBuffer() }
            inputBuffer.rewind()
            OnnxTensor.createTensor(env, inputBuffer, inputShape).use { input ->
                session.run(mapOf(inputName to input)).use { }
            }
            inputBuffer.rewind()
            Log.i(
                TAG,
                "engine=$engineLabel warmup=${(System.nanoTime() - startNs) / 1_000_000}ms"
            )
        } catch (e: Exception) {
            Log.w(TAG, "Warmup failed", e)
        }
    }

    override fun close() {
        session.close()
    }
}
