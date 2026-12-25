package expo.modules.tasbihdetector.camera

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.ImageProcessingOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import java.nio.ByteBuffer
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min

/** Shared bridge between FramingPreviewView and the camera controller. */
object CameraPreviewRegistry {
  @Volatile
  var previewView: PreviewView? = null

  @Volatile
  var onPreviewChanged: (() -> Unit)? = null

  fun attach(view: PreviewView) {
    previewView = view
    onPreviewChanged?.invoke()
  }

  fun detach(view: PreviewView) {
    if (previewView === view) {
      previewView = null
      onPreviewChanged?.invoke()
    }
  }
}

/**
 * Headless front-camera capture + MediaPipe FaceLandmarker LIVE_STREAM.
 *
 * During driving only ImageAnalysis is bound (zero preview surface). If a
 * FramingPreviewView is attached (enrollment / 5s alignment modal only), a
 * Preview use case is additionally bound to that view.
 */
class HeadlessCameraController(
  private val context: Context,
  private val listener: Listener,
) {
  interface Listener {
    fun onFaceFrame(
      timestampNs: Long,
      landmarks: List<FloatArray>,
      blendshapes: Map<String, Float>,
      luma: Float,
      yawDeg: Float,
      pitchDeg: Float,
    )

    fun onNoFace(timestampNs: Long, luma: Float)
    fun onCameraError(message: String)
  }

  private data class FrameMeta(
    val timestampNs: Long,
    val luma: Float,
  )

  private data class FaceRoi(
    val minX: Float,
    val minY: Float,
    val maxX: Float,
    val maxY: Float,
  )

  @Volatile
  private var faceLandmarker: FaceLandmarker? = null
  private var cameraProvider: ProcessCameraProvider? = null
  private var imageAnalysis: ImageAnalysis? = null
  private var lifecycleOwner: LifecycleOwner? = null
  private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
    Thread(r, "tasbih-camera-analysis")
  }
  private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

  /** Monotonic generation preventing stale async stop/rebind callbacks from clobbering newer starts. */
  private val generation = AtomicLong(0)

  @Volatile
  private var running = false
  @Volatile
  private var lastProcessedNs = 0L
  @Volatile
  private var lastFaceSeenNs = 0L
  @Volatile
  private var thermalThrottled = false
  @Volatile
  private var lastFaceRoi: FaceRoi? = null
  @Volatile
  private var lastComputedLuma = 0f
  private val pendingMeta = ConcurrentHashMap<Long, FrameMeta>()
  private val mpTimestamp = AtomicLong(0)
  private val processedTimestamps = ArrayDeque<Long>()
  private val frameLock = Any()

  // Reusable per-frame buffers (owned by cameraExecutor). Use a 3-slot Bitmap
  // ring so MediaPipe LIVE_STREAM never reads a Bitmap being overwritten.
  private var packedBuffer: ByteArray? = null
  private var rowBuffer: ByteArray? = null
  private val bitmapRing = arrayOfNulls<Bitmap>(3)
  private var bitmapSlot = 0

  val isRunning: Boolean
    get() = running

  val isThermalThrottled: Boolean
    get() = thermalThrottled

  fun currentFps(): Float {
    synchronized(frameLock) {
      val now = SystemClock.elapsedRealtimeNanos()
      while (processedTimestamps.isNotEmpty() && now - processedTimestamps.first() > 1_000_000_000L) {
        processedTimestamps.removeFirst()
      }
      return processedTimestamps.size.toFloat()
    }
  }

  fun start(owner: LifecycleOwner) {
    if (running) return
    val startGen = generation.incrementAndGet()
    lifecycleOwner = owner
    running = true
    lastFaceSeenNs = SystemClock.elapsedRealtimeNanos()
    lastProcessedNs = 0L
    thermalThrottled = false
    lastFaceRoi = null

    try {
      ensureFaceLandmarker()
    } catch (e: Throwable) {
      running = false
      listener.onCameraError("Failed to load face_landmarker.task: ${e.message}")
      return
    }

    CameraPreviewRegistry.onPreviewChanged = {
      mainHandler.post {
        if (generation.get() == startGen && running) {
          rebindCamera(startGen)
        }
      }
    }

    val providerFuture = ProcessCameraProvider.getInstance(context)
    providerFuture.addListener({
      if (generation.get() != startGen || !running) return@addListener
      try {
        val provider = providerFuture.get()
        cameraProvider = provider
        rebindCamera(startGen)
      } catch (e: Throwable) {
        listener.onCameraError("CameraX init failed: ${e.message}")
      }
    }, ContextCompat.getMainExecutor(context))
  }

  fun stop() {
    running = false
    val stopGen = generation.incrementAndGet()
    CameraPreviewRegistry.onPreviewChanged = null
    mainHandler.post {
      // Only unbind if no newer start() has taken ownership.
      if (generation.get() != stopGen) return@post
      runCatching { imageAnalysis?.clearAnalyzer() }
      runCatching { cameraProvider?.unbindAll() }
      cameraProvider = null
      imageAnalysis = null
    }
    // Serialize FaceLandmarker.close() with analyzeFrame() on cameraExecutor so
    // native MediaPipe is never closed while detectAsync() is in flight.
    val toClose = faceLandmarker
    faceLandmarker = null
    if (toClose != null) {
      runCatching {
        cameraExecutor.execute {
          runCatching { toClose.close() }
        }
      }
    }
    pendingMeta.clear()
    lastFaceRoi = null
    synchronized(frameLock) { processedTimestamps.clear() }
  }

  fun release() {
    stop()
    runCatching { cameraExecutor.shutdown() }
  }

  private fun ensureFaceLandmarker() {
    if (faceLandmarker != null) return
    val baseOptions = BaseOptions.builder()
      .setModelAssetPath("face_landmarker.task")
      .setDelegate(Delegate.CPU)
      .build()

    val options = FaceLandmarker.FaceLandmarkerOptions.builder()
      .setBaseOptions(baseOptions)
      .setRunningMode(RunningMode.LIVE_STREAM)
      .setNumFaces(1)
      .setMinFaceDetectionConfidence(0.45f)
      .setMinFacePresenceConfidence(0.35f)
      .setMinTrackingConfidence(0.35f)
      .setOutputFaceBlendshapes(true)
      .setOutputFacialTransformationMatrixes(true)
      .setResultListener { result, _ ->
        handleResult(result)
      }
      .setErrorListener { e ->
        listener.onCameraError("FaceLandmarker error: ${e.message}")
      }
      .build()

    faceLandmarker = FaceLandmarker.createFromOptions(context, options)
  }

  private fun buildImageAnalysis(): ImageAnalysis {
    val resolutionSelector = ResolutionSelector.Builder()
      .setResolutionStrategy(
        ResolutionStrategy(
          Size(640, 480),
          ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
        )
      )
      .build()

    val analysis = ImageAnalysis.Builder()
      .setResolutionSelector(resolutionSelector)
      .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
      .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
      .build()

    analysis.setAnalyzer(cameraExecutor) { imageProxy ->
      try {
        if (running) analyzeFrame(imageProxy)
      } catch (e: Throwable) {
        runCatching { listener.onCameraError("Frame analysis failed: ${e.message}") }
      } finally {
        imageProxy.close()
      }
    }
    return analysis
  }

  private fun rebindCamera(expectedGen: Long) {
    if (!running || generation.get() != expectedGen) return
    val provider = cameraProvider ?: return
    val owner = lifecycleOwner ?: return

    runCatching {
      val selector = when {
        provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) -> CameraSelector.DEFAULT_FRONT_CAMERA
        provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) -> CameraSelector.DEFAULT_BACK_CAMERA
        else -> error("No camera available on this device")
      }
      val analysis = imageAnalysis ?: buildImageAnalysis().also { imageAnalysis = it }
      val previewView = CameraPreviewRegistry.previewView
      val useCases = ArrayList<androidx.camera.core.UseCase>()
      if (previewView != null) {
        val preview = Preview.Builder().build()
        preview.setSurfaceProvider(previewView.surfaceProvider)
        useCases.add(preview)
      }
      useCases.add(analysis)
      provider.unbindAll()
      provider.bindToLifecycle(
        owner,
        selector,
        *useCases.toTypedArray(),
      )
    }.onFailure { e ->
      listener.onCameraError("Camera bind failed: ${e.message}")
    }
  }

  private fun analyzeFrame(imageProxy: ImageProxy) {
    val nowNs = SystemClock.elapsedRealtimeNanos()
    val intervalNs = minFrameIntervalNs(nowNs)
    if (lastProcessedNs != 0L && nowNs - lastProcessedNs < intervalNs) return
    lastProcessedNs = nowNs

    val landmarker = faceLandmarker ?: return
    val width = imageProxy.width
    val height = imageProxy.height
    if (width <= 0 || height <= 0) return

    val plane = imageProxy.planes.firstOrNull() ?: return
    val buffer = plane.buffer
    buffer.rewind()
    val rowStride = plane.rowStride
    val pixelStride = plane.pixelStride
    val neededBytes = width * height * 4
    val packed = packedBuffer?.takeIf { it.size == neededBytes }
      ?: ByteArray(neededBytes).also { packedBuffer = it }

    if (pixelStride == 4 && rowStride == width * 4) {
      buffer.get(packed, 0, minOf(packed.size, buffer.remaining()))
    } else {
      val rowLen = width * 4
      val row = rowBuffer?.takeIf { it.size == rowLen }
        ?: ByteArray(rowLen).also { rowBuffer = it }
      for (y in 0 until height) {
        val rowOffset = y * rowStride
        if (rowOffset >= buffer.limit()) break
        buffer.position(rowOffset)
        val toRead = minOf(width * pixelStride, buffer.remaining(), row.size)
        buffer.get(row, 0, toRead)
        if (pixelStride == 4) {
          System.arraycopy(row, 0, packed, y * width * 4, toRead)
        } else {
          for (x in 0 until width) {
            val src = x * pixelStride
            if (src + 3 < row.size) {
              packed[y * width * 4 + x * 4] = row[src]
              packed[y * width * 4 + x * 4 + 1] = row[src + 1]
              packed[y * width * 4 + x * 4 + 2] = row[src + 2]
              packed[y * width * 4 + x * 4 + 3] = row[src + 3]
            }
          }
        }
      }
    }

    val rotation = imageProxy.imageInfo.rotationDegrees
    val luma = estimateLuma(packed, width, height, lastFaceRoi, rotation)
    lastComputedLuma = luma
    val slot = bitmapSlot
    bitmapSlot = (bitmapSlot + 1) % bitmapRing.size
    val existing = bitmapRing[slot]
    val bitmap = if (existing != null && !existing.isRecycled && existing.width == width && existing.height == height) {
      existing
    } else {
      Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmapRing[slot] = it }
    }
    bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(packed))

    val tsMs = nextMpTimestamp()
    pendingMeta[tsMs] = FrameMeta(nowNs, luma)

    synchronized(frameLock) {
      processedTimestamps.addLast(nowNs)
      while (processedTimestamps.isNotEmpty() && nowNs - processedTimestamps.first() > 1_000_000_000L) {
        processedTimestamps.removeFirst()
      }
    }

    val mpImage = BitmapImageBuilder(bitmap).build()
    val processingOptions = ImageProcessingOptions.builder()
      .setRotationDegrees(rotation)
      .build()

    if (!running || faceLandmarker !== landmarker) {
      pendingMeta.remove(tsMs)
      return
    }
    landmarker.detectAsync(mpImage, processingOptions, tsMs)
  }

  private fun minFrameIntervalNs(nowNs: Long): Long {
    val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    val thermalSevere = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && powerManager != null) {
      powerManager.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
    } else false
    thermalThrottled = thermalSevere

    val noFaceForNs = nowNs - lastFaceSeenNs
    return when {
      thermalSevere -> 66_000_000L // ~15 FPS
      noFaceForNs > 3_000_000_000L -> 200_000_000L // 5 FPS
      else -> 40_000_000L // 25 FPS
    }
  }

  /**
   * 16x16 grid luminance inside the face bounding box when a face is present,
   * or the center 50% of the frame when no face has been detected yet.
   */
  private fun estimateLuma(
    packed: ByteArray,
    width: Int,
    height: Int,
    roi: FaceRoi?,
    rotationDegrees: Int,
  ): Float {
    val grid = 16
    val x0: Int
    val x1: Int
    val y0: Int
    val y1: Int
    if (roi != null) {
      // Map normalized upright landmark ROI back into unrotated sensor coordinates.
      val (sx0, sy0, sx1, sy1) = when ((rotationDegrees % 360 + 360) % 360) {
        90 -> floatArrayOf(roi.minY, 1f - roi.maxX, roi.maxY, 1f - roi.minX)
        180 -> floatArrayOf(1f - roi.maxX, 1f - roi.maxY, 1f - roi.minX, 1f - roi.minY)
        270 -> floatArrayOf(1f - roi.maxY, roi.minX, 1f - roi.minY, roi.maxX)
        else -> floatArrayOf(roi.minX, roi.minY, roi.maxX, roi.maxY)
      }
      x0 = (sx0 * width).toInt().coerceIn(0, width - 1)
      x1 = (sx1 * width).toInt().coerceIn(x0 + 1, width)
      y0 = (sy0 * height).toInt().coerceIn(0, height - 1)
      y1 = (sy1 * height).toInt().coerceIn(y0 + 1, height)
    } else {
      x0 = width / 4
      x1 = (width * 3) / 4
      y0 = height / 4
      y1 = (height * 3) / 4
    }
    var sum = 0.0
    var count = 0
    for (gy in 0 until grid) {
      val y = y0 + (y1 - y0) * gy / grid
      for (gx in 0 until grid) {
        val x = x0 + (x1 - x0) * gx / grid
        val idx = (y * width + x) * 4
        if (idx + 2 < packed.size) {
          val r = packed[idx].toInt() and 0xFF
          val g = packed[idx + 1].toInt() and 0xFF
          val b = packed[idx + 2].toInt() and 0xFF
          sum += 0.299 * r + 0.587 * g + 0.114 * b
          count++
        }
      }
    }
    return if (count > 0) (sum / count / 255.0).toFloat() else 0f
  }

  private fun nextMpTimestamp(): Long {
    val raw = SystemClock.elapsedRealtime()
    return mpTimestamp.updateAndGet { prev -> if (raw > prev) raw else prev + 1 }
  }

  private fun handleResult(result: com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult) {
    if (!running) return
    val tsMs = result.timestampMs()
    val meta = pendingMeta.remove(tsMs)
    val timestampNs = meta?.timestampNs ?: SystemClock.elapsedRealtimeNanos()
    // Never fall back to luma=0 when metadata is briefly missing; that would
    // zero-out visual quality and silently disable all lip detection frames.
    val luma = meta?.luma ?: lastComputedLuma

    val faces = result.faceLandmarks()
    if (faces.isNullOrEmpty()) {
      lastFaceRoi = null
      listener.onNoFace(timestampNs, luma)
      return
    }
    lastFaceSeenNs = SystemClock.elapsedRealtimeNanos()

    var minX = 1f
    var minY = 1f
    var maxX = 0f
    var maxY = 0f
    val landmarks = faces[0].map { lm ->
      val x = lm.x()
      val y = lm.y()
      if (x < minX) minX = x
      if (y < minY) minY = y
      if (x > maxX) maxX = x
      if (y > maxY) maxY = y
      floatArrayOf(x, y, lm.z())
    }
    if (maxX > minX && maxY > minY) {
      lastFaceRoi = FaceRoi(
        minX = max(0f, minX),
        minY = max(0f, minY),
        maxX = min(1f, maxX),
        maxY = min(1f, maxY),
      )
    }

    val blendshapes = HashMap<String, Float>(64)
    val bsOpt = result.faceBlendshapes()
    if (bsOpt.isPresent && bsOpt.get().isNotEmpty()) {
      for (category in bsOpt.get()[0]) {
        blendshapes[category.categoryName()] = category.score()
      }
    }

    var yaw = 0f
    var pitch = 0f
    val matrixOpt = result.facialTransformationMatrixes()
    if (matrixOpt.isPresent && matrixOpt.get().isNotEmpty()) {
      val matrix = matrixOpt.get()[0]
      val pose = PoseEstimator.fromColumnMajorMatrix(matrix)
      yaw = pose.yawDeg
      pitch = pose.pitchDeg
    }

    listener.onFaceFrame(timestampNs, landmarks, blendshapes, luma, yaw, pitch)
  }
}
