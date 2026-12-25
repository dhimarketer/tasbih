package expo.modules.tasbihdetector.camera

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin feature extractor producing the pose- & distance-invariant
 * 24-dim lip feature vector described in PLAN.md §4.1C.
 *
 * Input landmarks are expected as 478 entries of [x, y, z] normalized image
 * coordinates (MediaPipe FaceLandmarker order). Blendshapes are keyed by their
 * ARKit category names (e.g. "jawOpen").
 */
class LipLandmarkExtractor {
  data class LipFeatureFrame(
    val timestampNs: Long,
    val features: FloatArray, // 24
    val marInner: Float,
    val jawOpen: Float,
    val smile: Float,
    val lipMotionRms: Float,
    val blendshapes: Map<String, Float>,
    val instantMotionRms: Float = lipMotionRms,
    val articulationActivity: Float = lipMotionRms,
  )

  private data class TimedDelta(val timestampNs: Long, val deltas: FloatArray)

  private val rawHistory = ArrayDeque<FloatArray>(3)
  private val restingMean = FloatArray(18)
  private var hasRestingMean = false
  private var prevCentered = FloatArray(18)
  private var hasPrevCentered = false
  private val deltaHistory = ArrayDeque<TimedDelta>(8)

  fun reset() {
    rawHistory.clear()
    restingMean.fill(0f)
    hasRestingMean = false
    prevCentered = FloatArray(18)
    hasPrevCentered = false
    deltaHistory.clear()
  }

  /** Current slow exponential resting baseline for dims 0..17 (mainly for diagnostics/tests). */
  fun restingBaseline(): FloatArray = restingMean.copyOf()

  fun extract(
    landmarks: List<FloatArray>,
    blendshapes: Map<String, Float>,
    timestampNs: Long,
  ): LipFeatureFrame {
    require(landmarks.size > MAX_INDEX) {
      "Need at least ${MAX_INDEX + 1} face landmarks, got ${landmarks.size}"
    }

    fun p(i: Int): FloatArray = landmarks[i]

    val lEye = p(33)
    val rEye = p(263)
    val iod = hypot((rEye[0] - lEye[0]).toDouble(), (rEye[1] - lEye[1]).toDouble())
      .toFloat()
      .coerceAtLeast(1e-4f)

    val theta = atan2((rEye[1] - lEye[1]).toDouble(), (rEye[0] - lEye[0]).toDouble())

    // Mouth centroid = midpoint(78, 308); rotation is around this centroid.
    val cx = (p(78)[0] + p(308)[0]) * 0.5f
    val cy = (p(78)[1] + p(308)[1]) * 0.5f
    val cosT = cos(-theta).toFloat()
    val sinT = sin(-theta).toFloat()

    // Returns rotation-normalized, IOD-normalized coordinates.
    fun norm(i: Int): FloatArray {
      val x = (p(i)[0] - cx) / iod
      val y = (p(i)[1] - cy) / iod
      return floatArrayOf(x * cosT - y * sinT, x * sinT + y * cosT)
    }

    fun distNormalized(a: FloatArray, b: FloatArray): Float =
      hypot((a[0] - b[0]).toDouble(), (a[1] - b[1]).toDouble()).toFloat()

    val n13 = norm(13)
    val n14 = norm(14)
    val n0 = norm(0)
    val n17 = norm(17)
    val n78 = norm(78)
    val n308 = norm(308)
    val n61 = norm(61)
    val n291 = norm(291)
    val n82 = norm(82)
    val n87 = norm(87)
    val n312 = norm(312)
    val n317 = norm(317)
    val n1 = norm(1)
    val n152 = norm(152)

    val marInner = distNormalized(n13, n14)
    val marOuter = distNormalized(n0, n17)
    val mwrInner = max(distNormalized(n78, n308), 1e-4f)
    val mwrOuter = max(distNormalized(n61, n291), 1e-4f)
    val lar = marInner / max(mwrInner, 0.05f)
    val marLeft = distNormalized(n82, n87)
    val marRight = distNormalized(n312, n317)
    val jawDrop = distNormalized(n1, n152)

    val bs = { name: String -> blendshapes[name] ?: 0f }
    val jawOpen = bs("jawOpen")
    val mouthClose = bs("mouthClose")
    val mouthFunnel = bs("mouthFunnel")
    val mouthPucker = bs("mouthPucker")
    val mouthPress = 0.5f * (bs("mouthPressLeft") + bs("mouthPressRight"))
    val mouthStretch = 0.5f * (bs("mouthStretchLeft") + bs("mouthStretchRight"))
    val mouthRollUpper = bs("mouthRollUpper")
    val mouthRollLower = bs("mouthRollLower")
    val mouthLowerDown = 0.5f * (bs("mouthLowerDownLeft") + bs("mouthLowerDownRight"))
    val mouthUpperUp = 0.5f * (bs("mouthUpperUpLeft") + bs("mouthUpperUpRight"))
    val smile = 0.5f * (bs("mouthSmileLeft") + bs("mouthSmileRight"))

    val raw18 = floatArrayOf(
      marInner,
      marOuter,
      mwrInner,
      mwrOuter,
      lar,
      marLeft,
      marRight,
      jawDrop,
      jawOpen,
      mouthClose,
      mouthFunnel,
      mouthPucker,
      mouthPress,
      mouthStretch,
      mouthRollUpper,
      mouthRollLower,
      mouthLowerDown,
      mouthUpperUp,
    )

    // 3-frame smoothing [0.25, 0.50, 0.25] on dims 0..17.
    rawHistory.addLast(raw18.copyOf())
    while (rawHistory.size > 3) rawHistory.removeFirst()
    val smoothed = FloatArray(18)
    when (rawHistory.size) {
      1 -> rawHistory[0].copyInto(smoothed)
      2 -> {
        val a = rawHistory[0]
        val b = rawHistory[1]
        for (j in 0 until 18) smoothed[j] = 0.35f * a[j] + 0.65f * b[j]
      }
      else -> {
        val a = rawHistory[rawHistory.size - 3]
        val b = rawHistory[rawHistory.size - 2]
        val c = rawHistory[rawHistory.size - 1]
        for (j in 0 until 18) smoothed[j] = 0.25f * a[j] + 0.50f * b[j] + 0.25f * c[j]
      }
    }

    if (!hasRestingMean) {
      smoothed.copyInto(restingMean)
      hasRestingMean = true
    }

    val centered = FloatArray(18)
    for (j in 0 until 18) centered[j] = smoothed[j] - restingMean[j]

    val deltaIndices = intArrayOf(0, 2, 8, 10, 11, 12)
    val deltas = FloatArray(6)
    if (hasPrevCentered) {
      for (k in deltaIndices.indices) {
        deltas[k] = centered[deltaIndices[k]] - prevCentered[deltaIndices[k]]
      }
    }
    prevCentered = centered.copyOf()
    hasPrevCentered = true

    var instSq = 0f
    for (v in deltas) instSq += v * v
    val instantMotionRms = sqrt(instSq / deltas.size)

    // Displacement of primary speech articulators from resting baseline.
    val artIndices = intArrayOf(0, 1, 8, 10, 11, 12, 16, 17)
    var artSq = 0f
    for (idx in artIndices) {
      val v = centered[idx]
      artSq += v * v
    }
    val articulationDev = sqrt(artSq / artIndices.size)
    val articulationActivity = max(instantMotionRms, 0.45f * articulationDev)

    // Time-bounded (~300 ms) sliding window so lipMotionRms behaves consistently
    // across 10 FPS and 25 FPS Android devices.
    deltaHistory.addLast(TimedDelta(timestampNs, deltas.copyOf()))
    while (deltaHistory.size > 8) deltaHistory.removeFirst()
    while (deltaHistory.size > 2 && timestampNs - deltaHistory.first().timestampNs > 300_000_000L) {
      deltaHistory.removeFirst()
    }
    var sqSum = 0f
    var count = 0
    for (entry in deltaHistory) {
      for (v in entry.deltas) {
        sqSum += v * v
        count++
      }
    }
    val lipMotionRms = if (count > 0) sqrt(sqSum / count) else 0f

    // Update slow resting baseline only during low-motion idle frames.
    // Do NOT gate on articulationDev: if the first frame captured an
    // open/moving mouth, the baseline must still converge at rest, otherwise
    // centered features stay permanently offset and lip activity never returns
    // to the neutral threshold.
    if (lipMotionRms < 0.015f) {
      val alpha = 0.02f
      for (j in 0 until 18) {
        restingMean[j] += alpha * (smoothed[j] - restingMean[j])
      }
    }

    val features = FloatArray(24)
    for (j in 0 until 18) features[j] = centered[j]
    for (k in 0 until 6) features[18 + k] = deltas[k]

    return LipFeatureFrame(
      timestampNs = timestampNs,
      features = features,
      marInner = marInner,
      jawOpen = jawOpen,
      smile = smile,
      lipMotionRms = lipMotionRms,
      blendshapes = blendshapes,
      instantMotionRms = instantMotionRms,
      articulationActivity = articulationActivity,
    )
  }

  companion object {
    const val MAX_INDEX = 477
    const val FEATURE_DIM = 24
  }
}
